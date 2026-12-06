import cors from '@fastify/cors';
import rateLimit from '@fastify/rate-limit';
import {
  AuthRefreshRequestSchema,
  AuthVerifyRequestSchema,
  CreatePublicShareSchema,
  DeviceRenameSchema,
  KeyRegistry,
  LinkApproveSchema,
  LinkRequestSchema,
  PutSnapshotRequestSchema,
  type OptionsKeysRegistryJson
} from '@qloud/shared';
import Fastify, { type FastifyInstance, type FastifyReply, type FastifyRequest } from 'fastify';
import { randomBytes, randomUUID } from 'node:crypto';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  defaultMojangVerifier,
  generateRefreshToken,
  hashToken,
  issueAccessToken,
  verifyAccessToken,
  type MojangVerifier
} from './auth.js';
import type { ServerConfig } from './config.js';
import { SseHub } from './sse.js';
import type { StorageBackend } from './storage/types.js';

declare module 'fastify' {
  interface FastifyRequest {
    auth?: { accountUuid: string; deviceId: string };
  }
}

export interface BuildAppOptions {
  config: ServerConfig;
  storage: StorageBackend;
  mojangVerifier?: MojangVerifier;
  enableRateLimit?: boolean;
}

const here = path.dirname(fileURLToPath(import.meta.url));
const defaultKeyRegistryPath = path.resolve(here, '../../registry/options-keys.json');

function loadShareKeyRegistry(): KeyRegistry {
  const data = JSON.parse(readFileSync(defaultKeyRegistryPath, 'utf8')) as OptionsKeysRegistryJson;
  return new KeyRegistry(data);
}

export async function buildApp(options: BuildAppOptions): Promise<FastifyInstance> {
  const { config, storage, mojangVerifier = defaultMojangVerifier, enableRateLimit = true } = options;
  const app = Fastify({ logger: false, trustProxy: config.trustProxy, bodyLimit: 1024 * 1024 });
  const sseHub = new SseHub(30_000);
  const nonces = new Map<string, number>();
  const shareRegistry = loadShareKeyRegistry();

  await app.register(cors, {
    origin: config.corsOrigins,
    methods: ['GET', 'POST', 'PUT', 'PATCH', 'DELETE', 'OPTIONS']
  });

  if (enableRateLimit) {
    await app.register(rateLimit, {
      max: 180,
      timeWindow: '1 minute'
    });
  }

  app.addHook('onClose', async () => {
    sseHub.close();
  });

  async function requireAuth(req: FastifyRequest, reply: FastifyReply) {
    const header = req.headers.authorization;
    if (!header || !header.startsWith('Bearer ')) {
      return reply.code(401).send({ error: 'Missing bearer token' });
    }
    const claims = verifyAccessToken(config.tokenSecret, header.slice('Bearer '.length).trim());
    if (!claims) {
      return reply.code(401).send({ error: 'Invalid or expired token' });
    }
    const device = await storage.getDevice(claims.dev);
    if (!device || device.revoked || device.accountUuid !== claims.sub) {
      return reply.code(401).send({ error: 'Device revoked or unknown' });
    }
    await storage.touchDevice(device.id);
    req.auth = { accountUuid: claims.sub, deviceId: claims.dev };
  }

  app.get('/healthz', async () => ({ ok: true }));

  app.get('/readyz', async (_req, reply) => {
    try {
      await storage.ping();
      return { ok: true };
    } catch {
      return reply.code(503).send({ ok: false });
    }
  });

  app.post('/v1/auth/challenge', async () => {
    const nonce = randomBytes(16).toString('hex');
    nonces.set(nonce, Date.now() + 5 * 60_000);
    return { nonce };
  });

  app.post('/v1/auth/verify', async (req, reply) => {
    const parsed = AuthVerifyRequestSchema.safeParse(req.body);
    if (!parsed.success) return reply.code(400).send({ error: parsed.error.flatten() });

    const { uuid, username, nonce, deviceName, x25519PubB64 } = parsed.data;
    const expiresAt = nonces.get(nonce);
    if (!expiresAt || expiresAt < Date.now()) {
      return reply.code(401).send({ error: 'Expired or unknown challenge nonce' });
    }
    nonces.delete(nonce);

    const verified = await mojangVerifier(username, nonce);
    const cleanUuid = uuid.replace(/-/g, '').toLowerCase();
    if (!verified || verified.id.toLowerCase() !== cleanUuid) {
      return reply.code(401).send({ error: 'Mojang hasJoined verification failed' });
    }

    await storage.upsertAccount(cleanUuid, verified.name);
    const deviceId = `dev_${randomUUID().replace(/-/g, '')}`;
    const refreshToken = generateRefreshToken();
    await storage.createDevice({
      id: deviceId,
      accountUuid: cleanUuid,
      deviceName,
      x25519PubB64,
      refreshTokenHash: hashToken(refreshToken),
      revoked: false,
      createdAt: new Date().toISOString(),
      lastSeenAt: new Date().toISOString()
    });

    const deviceToken = issueAccessToken(config.tokenSecret, cleanUuid, deviceId);
    return {
      deviceId,
      deviceToken,
      refreshToken,
      uuid: cleanUuid,
      username: verified.name
    };
  });

  app.post('/v1/auth/refresh', async (req, reply) => {
    const parsed = AuthRefreshRequestSchema.safeParse(req.body);
    if (!parsed.success) return reply.code(400).send({ error: parsed.error.flatten() });

    const device = await storage.findDeviceByRefreshHash(hashToken(parsed.data.refreshToken));
    if (!device) return reply.code(401).send({ error: 'Invalid refresh token' });

    const deviceToken = issueAccessToken(config.tokenSecret, device.accountUuid, device.id);
    return { deviceToken };
  });

  app.post('/v1/link/request', async (req, reply) => {
    const parsed = LinkRequestSchema.safeParse(req.body);
    if (!parsed.success) return reply.code(400).send({ error: parsed.error.flatten() });

    const linkId = `lnk_${randomUUID().replace(/-/g, '')}`;
    const raw = randomBytes(4).toString('hex').toUpperCase();
    const code = `${raw.slice(0, 4)}-${raw.slice(4, 8)}`;
    const expiresAt = new Date(Date.now() + 10 * 60_000).toISOString();

    await storage.createLinkRequest({
      linkId,
      code,
      deviceName: parsed.data.deviceName,
      x25519PubB64: parsed.data.x25519PubB64,
      status: 'pending',
      accountUuid: null,
      wrappedVaultKey: null,
      expiresAt
    });

    return { linkId, code, expiresAt };
  });

  app.get('/v1/link/pending/:code', { preHandler: requireAuth }, async (req, reply) => {
    const { code } = req.params as { code: string };
    const link = await storage.getLinkByCode(code.trim().toUpperCase());
    if (!link || new Date(link.expiresAt).getTime() < Date.now()) {
      return reply.code(404).send({ error: 'Link code not found or expired' });
    }
    return {
      code: link.code,
      deviceName: link.deviceName,
      x25519PubB64: link.x25519PubB64,
      expiresAt: link.expiresAt
    };
  });

  app.post('/v1/link/approve', { preHandler: requireAuth }, async (req, reply) => {
    const parsed = LinkApproveSchema.safeParse(req.body);
    if (!parsed.success) return reply.code(400).send({ error: parsed.error.flatten() });

    const code = parsed.data.code.trim().toUpperCase();
    const ok = await storage.approveLink(code, req.auth!.accountUuid, parsed.data.wrappedVaultKey);
    if (!ok) return reply.code(404).send({ error: 'Link code not found or expired' });
    return { ok: true };
  });

  app.get('/v1/link/:linkId', async (req, reply) => {
    const { linkId } = req.params as { linkId: string };
    const link = await storage.getLinkById(linkId);
    if (!link) return reply.code(404).send({ error: 'Link not found' });
    if (link.status !== 'approved' || !link.accountUuid || !link.wrappedVaultKey) {
      return { status: 'pending' };
    }

    const deviceId = `dev_${randomUUID().replace(/-/g, '')}`;
    const refreshToken = generateRefreshToken();
    await storage.createDevice({
      id: deviceId,
      accountUuid: link.accountUuid,
      deviceName: link.deviceName,
      x25519PubB64: link.x25519PubB64,
      refreshTokenHash: hashToken(refreshToken),
      revoked: false,
      createdAt: new Date().toISOString(),
      lastSeenAt: new Date().toISOString()
    });
    const deviceToken = issueAccessToken(config.tokenSecret, link.accountUuid, deviceId);

    return {
      status: 'approved',
      deviceId,
      deviceToken,
      refreshToken,
      wrappedVaultKey: link.wrappedVaultKey
    };
  });

  app.get('/v1/devices', { preHandler: requireAuth }, async (req) => {
    const devices = await storage.listDevices(req.auth!.accountUuid);
    return {
      devices: devices.map((d) => ({
        id: d.id,
        deviceName: d.deviceName,
        x25519PubB64: d.x25519PubB64,
        createdAt: d.createdAt,
        lastSeenAt: d.lastSeenAt
      }))
    };
  });

  app.patch('/v1/devices/:id', { preHandler: requireAuth }, async (req, reply) => {
    const { id } = req.params as { id: string };
    const parsed = DeviceRenameSchema.safeParse(req.body);
    if (!parsed.success) return reply.code(400).send({ error: parsed.error.flatten() });
    const ok = await storage.renameDevice(req.auth!.accountUuid, id, parsed.data.deviceName);
    if (!ok) return reply.code(404).send({ error: 'Device not found' });
    return { ok: true };
  });

  app.delete('/v1/devices/:id', { preHandler: requireAuth }, async (req, reply) => {
    const { id } = req.params as { id: string };
    const ok = await storage.revokeDevice(req.auth!.accountUuid, id);
    if (!ok) return reply.code(404).send({ error: 'Device not found' });
    return { ok: true };
  });

  app.get('/v1/profiles', { preHandler: requireAuth }, async (req, reply) => {
    const profiles = await storage.listProfiles(req.auth!.accountUuid);
    const etag = `"${profiles.map((p) => `${p.profileId}:${p.headSnapshotId ?? '0'}`).join('|')}"`;
    if (req.headers['if-none-match'] === etag) {
      return reply.code(304).send();
    }
    reply.header('ETag', etag);
    return { profiles };
  });

  app.put('/v1/profiles/:id/snapshots', { preHandler: requireAuth }, async (req, reply) => {
    const { id } = req.params as { id: string };
    const parsed = PutSnapshotRequestSchema.safeParse(req.body);
    if (!parsed.success) return reply.code(400).send({ error: parsed.error.flatten() });

    const ciphertextBytes = Buffer.from(parsed.data.ciphertextB64, 'base64');
    if (ciphertextBytes.length > config.quotaMaxBlobBytes) {
      return reply.code(413).send({ error: 'Blob exceeds 512 KB limit' });
    }
    const used = await storage.getAccountUsageBytes(req.auth!.accountUuid);
    if (used + ciphertextBytes.length > config.quotaMaxAccountBytes) {
      return reply.code(413).send({ error: 'Account storage quota (5 MB) exceeded' });
    }

    const result = await storage.putSnapshot({
      accountUuid: req.auth!.accountUuid,
      profileId: id,
      profileName: parsed.data.profileName ?? id,
      baseSnapshotId: parsed.data.baseSnapshotId ?? null,
      kind: parsed.data.kind,
      nonceB64: parsed.data.nonceB64,
      aad: parsed.data.aad,
      contentHash: parsed.data.contentHash,
      ciphertextBytes,
      maxSnapshotsPerProfile: config.maxSnapshotsPerProfile
    });

    if (result.conflict) {
      return reply.code(409).send({
        error: 'Snapshot base conflict',
        currentHeadSnapshotId: result.profile?.headSnapshotId ?? null
      });
    }

    sseHub.broadcast(req.auth!.accountUuid, {
      type: 'profile.updated',
      profileId: id,
      snapshotId: result.snapshot!.snapshotId,
      sourceDeviceId: req.auth!.deviceId
    });

    return {
      snapshot: result.snapshot,
      profile: result.profile
    };
  });

  app.get('/v1/profiles/:id/snapshots', { preHandler: requireAuth }, async (req) => {
    const { id } = req.params as { id: string };
    const snapshots = await storage.listSnapshots(req.auth!.accountUuid, id);
    return { snapshots };
  });

  app.get('/v1/blobs/:hash', { preHandler: requireAuth }, async (req, reply) => {
    const { hash } = req.params as { hash: string };
    const buf = await storage.getBlob(hash);
    if (!buf) return reply.code(404).send({ error: 'Blob not found' });
    return {
      contentHash: hash,
      ciphertextB64: buf.toString('base64')
    };
  });

  app.get('/v1/events', { preHandler: requireAuth }, async (req, reply) => {
    reply.hijack();
    reply.raw.writeHead(200, {
      'Content-Type': 'text/event-stream; charset=utf-8',
      'Cache-Control': 'no-cache, no-transform',
      Connection: 'keep-alive',
      'X-Accel-Buffering': 'no'
    });
    reply.raw.write(': connected\n\n');
    const unsubscribe = sseHub.subscribe(req.auth!.accountUuid, reply.raw);
    req.raw.on('close', unsubscribe);
  });

  app.post('/v1/shares', { preHandler: requireAuth }, async (req, reply) => {
    const parsed = CreatePublicShareSchema.safeParse(req.body);
    if (!parsed.success) return reply.code(400).send({ error: parsed.error.flatten() });

    // Security guarantee: public shares accept ONLY portable global vanilla keys
    const portable: Record<string, string> = {};
    for (const [key, val] of Object.entries(parsed.data.settings)) {
      if (shareRegistry.effectiveScope(key) !== 'global') {
        return reply.code(400).send({ error: `Non-portable key disallowed in public shares: ${key}` });
      }
      const check = shareRegistry.validate(key, val);
      if (!check.valid) {
        return reply.code(400).send({ error: `Invalid value for ${key}: ${check.reason}` });
      }
      portable[key] = val;
    }

    const shareId = randomBytes(6).toString('base64url');
    await storage.createPublicShare({
      shareId,
      accountUuid: req.auth!.accountUuid,
      name: parsed.data.name,
      dataVersion: parsed.data.dataVersion,
      settings: portable,
      createdAt: new Date().toISOString()
    });
    return {
      shareId,
      url: `${config.publicBaseUrl}/v1/shares/${shareId}`
    };
  });

  app.get('/v1/shares/:shareId', async (req, reply) => {
    const { shareId } = req.params as { shareId: string };
    const share = await storage.getPublicShare(shareId);
    if (!share) return reply.code(404).send({ error: 'Share not found' });
    return share;
  });

  app.get('/v1/export', { preHandler: requireAuth }, async (req) => {
    return storage.exportAccountData(req.auth!.accountUuid);
  });

  app.delete('/v1/account', { preHandler: requireAuth }, async (req) => {
    await storage.deleteAccount(req.auth!.accountUuid);
    return { ok: true };
  });

  return app;
}
