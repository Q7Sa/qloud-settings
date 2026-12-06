import cors from '@fastify/cors';
import rateLimit from '@fastify/rate-limit';
import {
  AuthRefreshRequestSchema,
  AuthVerifyRequestSchema,
  CreatePublicShareSchema,
  DeviceApproveSchema,
  DeviceRenameSchema,
  KeyRegistry,
  LinkApproveSchema,
  LinkRequestSchema,
  PROFILE_ID_PATTERN,
  PutSnapshotRequestSchema,
  RecoverRequestSchema,
  SNAPSHOT_ID_PATTERN,
  type OptionsKeysRegistryJson
} from '@qloud/shared';
import Fastify, { type FastifyInstance, type FastifyReply, type FastifyRequest } from 'fastify';
import { createHash, randomBytes, randomUUID, timingSafeEqual } from 'node:crypto';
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
import type { DeviceRecord, DeviceTrust, SnapshotWithCiphertext, StorageBackend } from './storage/types.js';

declare module 'fastify' {
  interface FastifyRequest {
    auth?: { accountUuid: string; deviceId: string; trust: DeviceTrust };
  }
}

export interface BuildAppOptions {
  config: ServerConfig;
  storage: StorageBackend;
  mojangVerifier?: MojangVerifier;
  enableRateLimit?: boolean;
  /** Max recovery attempts per account per hour (contract §1). */
  recoverAttemptsPerHour?: number;
  /** Injectable for tests. */
  sseHub?: SseHub;
}

const here = path.dirname(fileURLToPath(import.meta.url));
const defaultKeyRegistryPath = path.resolve(here, '../../registry/options-keys.json');

function loadShareKeyRegistry(): KeyRegistry {
  const data = JSON.parse(readFileSync(defaultKeyRegistryPath, 'utf8')) as OptionsKeysRegistryJson;
  return new KeyRegistry(data);
}

function sha256Hex(value: string): string {
  return createHash('sha256').update(value).digest('hex');
}

function safeEqualHex(a: string, b: string): boolean {
  const ba = Buffer.from(a, 'hex');
  const bb = Buffer.from(b, 'hex');
  return ba.length === bb.length && ba.length > 0 && timingSafeEqual(ba, bb);
}

function fail(reply: FastifyReply, status: number, error: string, message?: string, extra: Record<string, unknown> = {}) {
  return reply.code(status).send({ error, ...(message ? { message } : {}), ...extra });
}

function publicDevice(d: DeviceRecord) {
  return {
    id: d.id,
    deviceName: d.deviceName,
    x25519PubB64: d.x25519PubB64,
    trust: d.trust,
    createdAt: d.createdAt,
    lastSeenAt: d.lastSeenAt
  };
}

function snapshotJson(s: SnapshotWithCiphertext, includeCiphertext: boolean) {
  const base = {
    snapshotId: s.snapshotId,
    profileId: s.profileId,
    baseSnapshotId: s.baseSnapshotId,
    kind: s.kind,
    dataVersion: s.dataVersion,
    byteSize: s.byteSize,
    sourceDeviceId: s.sourceDeviceId,
    createdAt: s.createdAt
  };
  return includeCiphertext ? { ...base, nonceB64: s.nonceB64, ciphertextB64: s.ciphertext.toString('base64') } : base;
}

export async function buildApp(options: BuildAppOptions): Promise<FastifyInstance> {
  const {
    config,
    storage,
    mojangVerifier = defaultMojangVerifier,
    enableRateLimit = true,
    recoverAttemptsPerHour = 5
  } = options;
  const app = Fastify({ logger: false, trustProxy: config.trustProxy, bodyLimit: 1024 * 1024 });
  const sseHub = options.sseHub ?? new SseHub(30_000);
  const shareRegistry = loadShareKeyRegistry();
  // Per-account recovery attempt timestamps. In-memory: per replica, which only makes the limit looser
  // by the replica count; acceptable for now.
  const recoverAttempts = new Map<string, number[]>();

  await app.register(cors, {
    origin: config.corsOrigins,
    methods: ['GET', 'POST', 'PUT', 'PATCH', 'DELETE', 'OPTIONS'],
    allowedHeaders: ['authorization', 'content-type', 'if-none-match', 'x-link-secret']
  });

  /** Client IP for rate limiting. Behind a Cloudflare tunnel every request comes from cloudflared, and
   * X-Forwarded-For can be forged by clients, so use CF-Connecting-IP (Cloudflare overwrites it). */
  const clientIp = (req: FastifyRequest): string => {
    if (config.trustCloudflare) {
      const cf = req.headers['cf-connecting-ip'];
      if (typeof cf === 'string' && cf.length > 0 && cf.length <= 64) return cf;
    }
    return req.ip;
  };

  if (enableRateLimit) {
    await app.register(rateLimit, { max: 180, timeWindow: '1 minute', keyGenerator: clientIp });
  }
  const strictLimit = (max: number) => ({ config: { rateLimit: { max, timeWindow: '1 minute' } } });

  app.addHook('onClose', async () => {
    sseHub.close();
  });

  async function authenticate(req: FastifyRequest, reply: FastifyReply, allowPending: boolean) {
    const header = req.headers.authorization;
    if (!header || !header.startsWith('Bearer ')) {
      return fail(reply, 401, 'unauthorized', 'Missing bearer token');
    }
    const claims = verifyAccessToken(config.tokenSecret, header.slice('Bearer '.length).trim());
    if (!claims) {
      return fail(reply, 401, 'unauthorized', 'Invalid or expired token');
    }
    const device = await storage.getDevice(claims.dev);
    if (!device || device.revoked || device.accountUuid !== claims.sub) {
      return fail(reply, 401, 'unauthorized', 'Device revoked or unknown');
    }
    if (device.trust !== 'trusted' && !allowPending) {
      return fail(reply, 403, 'device_pending', 'This device is waiting for approval from a linked device');
    }
    await storage.touchDevice(device.id);
    req.auth = { accountUuid: claims.sub, deviceId: claims.dev, trust: device.trust };
  }
  const requireTrusted = (req: FastifyRequest, reply: FastifyReply) => authenticate(req, reply, false);
  const requireAnyDevice = (req: FastifyRequest, reply: FastifyReply) => authenticate(req, reply, true);

  async function issueDevice(params: {
    accountUuid: string;
    deviceName: string;
    x25519PubB64: string;
    trust: DeviceTrust;
    wrappedVaultKey: DeviceRecord['wrappedVaultKey'];
  }) {
    const deviceId = `dev_${randomUUID().replace(/-/g, '')}`;
    const refreshToken = generateRefreshToken();
    const now = new Date().toISOString();
    await storage.createDevice({
      id: deviceId,
      accountUuid: params.accountUuid,
      deviceName: params.deviceName,
      x25519PubB64: params.x25519PubB64,
      refreshTokenHash: hashToken(refreshToken),
      trust: params.trust,
      wrappedVaultKey: params.wrappedVaultKey,
      revoked: false,
      createdAt: now,
      lastSeenAt: now
    });
    return { deviceId, refreshToken, deviceToken: issueAccessToken(config.tokenSecret, params.accountUuid, deviceId) };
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

  // ---- Auth -------------------------------------------------------------------------------------

  app.post('/v1/auth/challenge', strictLimit(20), async () => {
    const nonce = randomBytes(16).toString('hex');
    await storage.putNonce(nonce, new Date(Date.now() + 5 * 60_000));
    return { nonce };
  });

  app.post('/v1/auth/verify', strictLimit(20), async (req, reply) => {
    const parsed = AuthVerifyRequestSchema.safeParse(req.body);
    if (!parsed.success) return fail(reply, 400, 'invalid_request', undefined, { details: parsed.error.flatten() });
    const { uuid, username, nonce, deviceName, x25519PubB64, recoveryVerifierB64 } = parsed.data;

    if (!(await storage.consumeNonce(nonce))) {
      return fail(reply, 401, 'unauthorized', 'Expired or unknown challenge nonce');
    }
    const verified = await mojangVerifier(username, nonce);
    const cleanUuid = uuid.replace(/-/g, '').toLowerCase();
    if (!verified || verified.id.toLowerCase() !== cleanUuid) {
      return fail(reply, 401, 'unauthorized', 'Mojang hasJoined verification failed');
    }

    const verifierHash = recoveryVerifierB64 ? sha256Hex(recoveryVerifierB64) : null;
    if (!verifierHash && !(await storage.getAccount(cleanUuid))) {
      return fail(reply, 400, 'recovery_verifier_required', 'First device of a new account must send recoveryVerifierB64');
    }
    const { created } = await storage.createAccountIfAbsent(cleanUuid, verified.name, verifierHash);
    if (created && !verifierHash) {
      // Lost a race with an account deletion; never leave an account without a verifier.
      await storage.deleteAccount(cleanUuid);
      return fail(reply, 400, 'recovery_verifier_required', 'First device of a new account must send recoveryVerifierB64');
    }

    const trust: DeviceTrust = created ? 'trusted' : 'pending';
    const issued = await issueDevice({ accountUuid: cleanUuid, deviceName, x25519PubB64, trust, wrappedVaultKey: null });
    if (trust === 'pending') {
      // Lets the player's running, trusted instances pop up "New PC wants to join" (passive-sync §4).
      sseHub.broadcast(cleanUuid, {
        type: 'device.pending',
        deviceId: issued.deviceId,
        deviceName,
        x25519PubB64,
        createdAt: new Date().toISOString()
      });
    }
    return { ...issued, uuid: cleanUuid, username: verified.name, trust, accountIsNew: created };
  });

  app.post('/v1/auth/refresh', strictLimit(30), async (req, reply) => {
    const parsed = AuthRefreshRequestSchema.safeParse(req.body);
    if (!parsed.success) return fail(reply, 400, 'invalid_request', undefined, { details: parsed.error.flatten() });

    const oldHash = hashToken(parsed.data.refreshToken);
    const device = await storage.findDeviceByRefreshHash(oldHash);
    if (!device) return fail(reply, 401, 'unauthorized', 'Invalid refresh token');

    const refreshToken = generateRefreshToken();
    if (!(await storage.rotateRefreshToken(device.id, oldHash, hashToken(refreshToken)))) {
      return fail(reply, 401, 'unauthorized', 'Refresh token already used');
    }
    return { deviceToken: issueAccessToken(config.tokenSecret, device.accountUuid, device.id), refreshToken };
  });

  app.post('/v1/auth/recover', { preHandler: requireAnyDevice, ...strictLimit(10) }, async (req, reply) => {
    const parsed = RecoverRequestSchema.safeParse(req.body);
    if (!parsed.success) return fail(reply, 400, 'invalid_request', undefined, { details: parsed.error.flatten() });
    const { accountUuid, deviceId, trust } = req.auth!;
    if (trust === 'trusted') return { trust: 'trusted' };

    const now = Date.now();
    const attempts = (recoverAttempts.get(accountUuid) ?? []).filter((t) => now - t < 3_600_000);
    if (attempts.length >= recoverAttemptsPerHour) {
      return fail(reply, 429, 'rate_limited', 'Too many recovery attempts; try again later');
    }
    attempts.push(now);
    recoverAttempts.set(accountUuid, attempts);

    const account = await storage.getAccount(accountUuid);
    if (!account?.recoveryVerifierHash || !safeEqualHex(sha256Hex(parsed.data.recoveryVerifierB64), account.recoveryVerifierHash)) {
      return fail(reply, 403, 'forbidden', 'Recovery key does not match this account');
    }
    await storage.trustDevice(accountUuid, deviceId, null);
    sseHub.broadcast(accountUuid, { type: 'device.approved', deviceId });
    return { trust: 'trusted' };
  });

  // ---- Devices ----------------------------------------------------------------------------------

  app.get('/v1/devices/self', { preHandler: requireAnyDevice }, async (req, reply) => {
    const d = await storage.getDevice(req.auth!.deviceId);
    if (!d) return fail(reply, 404, 'not_found');
    return { id: d.id, deviceName: d.deviceName, trust: d.trust, wrappedVaultKey: d.wrappedVaultKey };
  });

  app.get('/v1/devices', { preHandler: requireTrusted }, async (req) => {
    const devices = await storage.listDevices(req.auth!.accountUuid);
    return { devices: devices.map(publicDevice) };
  });

  app.post('/v1/devices/:id/approve', { preHandler: requireTrusted }, async (req, reply) => {
    const { id } = req.params as { id: string };
    const parsed = DeviceApproveSchema.safeParse(req.body);
    if (!parsed.success) return fail(reply, 400, 'invalid_request', undefined, { details: parsed.error.flatten() });
    if (!(await storage.trustDevice(req.auth!.accountUuid, id, parsed.data.wrappedVaultKey))) {
      return fail(reply, 404, 'not_found', 'No pending device with that id');
    }
    sseHub.broadcast(req.auth!.accountUuid, { type: 'device.approved', deviceId: id });
    return { ok: true };
  });

  app.patch('/v1/devices/:id', { preHandler: requireTrusted }, async (req, reply) => {
    const { id } = req.params as { id: string };
    const parsed = DeviceRenameSchema.safeParse(req.body);
    if (!parsed.success) return fail(reply, 400, 'invalid_request', undefined, { details: parsed.error.flatten() });
    if (!(await storage.renameDevice(req.auth!.accountUuid, id, parsed.data.deviceName))) return fail(reply, 404, 'not_found');
    return { ok: true };
  });

  app.delete('/v1/devices/:id', { preHandler: requireTrusted }, async (req, reply) => {
    const { id } = req.params as { id: string };
    if (!(await storage.revokeDevice(req.auth!.accountUuid, id))) return fail(reply, 404, 'not_found');
    return { ok: true };
  });

  // ---- Linking without a Minecraft login (browsers) ------------------------------------------

  app.post('/v1/link/request', strictLimit(10), async (req, reply) => {
    const parsed = LinkRequestSchema.safeParse(req.body);
    if (!parsed.success) return fail(reply, 400, 'invalid_request', undefined, { details: parsed.error.flatten() });

    const linkId = `lnk_${randomUUID().replace(/-/g, '')}`;
    const raw = randomBytes(4).toString('hex').toUpperCase();
    const code = `${raw.slice(0, 4)}-${raw.slice(4, 8)}`;
    const pollSecret = randomBytes(32).toString('base64url');
    const expiresAt = new Date(Date.now() + 10 * 60_000).toISOString();

    await storage.createLinkRequest({
      linkId,
      code,
      deviceName: parsed.data.deviceName,
      x25519PubB64: parsed.data.x25519PubB64,
      pollSecretHash: sha256Hex(pollSecret),
      status: 'pending',
      accountUuid: null,
      wrappedVaultKey: null,
      expiresAt
    });
    return { linkId, code, pollSecret, expiresAt };
  });

  app.get('/v1/link/pending/:code', { preHandler: requireTrusted }, async (req, reply) => {
    const { code } = req.params as { code: string };
    const link = await storage.getLinkByCode(code.trim().toUpperCase());
    if (!link || link.status !== 'pending' || new Date(link.expiresAt).getTime() < Date.now()) {
      return fail(reply, 404, 'not_found', 'Link code not found or expired');
    }
    return { code: link.code, deviceName: link.deviceName, x25519PubB64: link.x25519PubB64, expiresAt: link.expiresAt };
  });

  app.post('/v1/link/approve', { preHandler: requireTrusted }, async (req, reply) => {
    const parsed = LinkApproveSchema.safeParse(req.body);
    if (!parsed.success) return fail(reply, 400, 'invalid_request', undefined, { details: parsed.error.flatten() });
    const ok = await storage.approveLink(parsed.data.code.trim().toUpperCase(), req.auth!.accountUuid, parsed.data.wrappedVaultKey);
    if (!ok) return fail(reply, 404, 'not_found', 'Link code not found or expired');
    return { ok: true };
  });

  app.get('/v1/link/:linkId', strictLimit(60), async (req, reply) => {
    const { linkId } = req.params as { linkId: string };
    const secret = req.headers['x-link-secret'];
    if (typeof secret !== 'string' || secret.length < 16) return fail(reply, 401, 'unauthorized', 'Missing X-Link-Secret');

    const result = await storage.consumeLink(linkId, sha256Hex(secret));
    if (result === null) return fail(reply, 404, 'not_found', 'Link not found or expired');
    if (result === 'consumed') return fail(reply, 410, 'link_consumed', 'This link was already used');
    if (result === 'pending' || !result.accountUuid || !result.wrappedVaultKey) return { status: 'pending' };

    const issued = await issueDevice({
      accountUuid: result.accountUuid,
      deviceName: result.deviceName,
      x25519PubB64: result.x25519PubB64,
      trust: 'trusted',
      wrappedVaultKey: result.wrappedVaultKey
    });
    return { status: 'approved', ...issued, wrappedVaultKey: result.wrappedVaultKey };
  });

  // ---- Profiles & snapshots -------------------------------------------------------------------

  app.get('/v1/profiles', { preHandler: requireTrusted }, async (req, reply) => {
    const profiles = await storage.listProfiles(req.auth!.accountUuid);
    const etag = `"${createHash('sha256')
      .update(profiles.map((p) => `${p.profileId}:${p.headSnapshotId ?? '0'}:${p.profileName}`).join('|'))
      .digest('base64url')}"`;
    if (req.headers['if-none-match'] === etag) return reply.code(304).send();
    reply.header('ETag', etag);
    return {
      profiles: profiles.map((p) => ({
        profileId: p.profileId,
        profileName: p.profileName,
        headSnapshotId: p.headSnapshotId,
        updatedAt: p.updatedAt
      }))
    };
  });

  app.put('/v1/profiles/:profileId/snapshots', { preHandler: requireTrusted }, async (req, reply) => {
    const { profileId } = req.params as { profileId: string };
    if (!PROFILE_ID_PATTERN.test(profileId)) return fail(reply, 400, 'invalid_request', 'Invalid profileId');
    const parsed = PutSnapshotRequestSchema.safeParse(req.body);
    if (!parsed.success) return fail(reply, 400, 'invalid_request', undefined, { details: parsed.error.flatten() });
    const body = parsed.data;

    const ciphertext = Buffer.from(body.ciphertextB64, 'base64');
    if (ciphertext.length > config.quotaMaxBlobBytes) {
      return fail(reply, 413, 'too_large', `Snapshot exceeds ${config.quotaMaxBlobBytes} bytes`);
    }
    const used = await storage.getAccountUsageBytes(req.auth!.accountUuid);
    if (used + ciphertext.length > config.quotaMaxAccountBytes) {
      return fail(reply, 413, 'quota_exceeded', 'Account storage quota exceeded');
    }

    const result = await storage.putSnapshot({
      accountUuid: req.auth!.accountUuid,
      profileId,
      profileName: body.profileName ?? profileId,
      snapshotId: body.snapshotId,
      baseSnapshotId: body.baseSnapshotId,
      kind: body.kind,
      dataVersion: body.dataVersion,
      nonceB64: body.nonceB64,
      ciphertext,
      sourceDeviceId: req.auth!.deviceId,
      maxSnapshotsPerProfile: config.maxSnapshotsPerProfile,
      maxAccountBytes: config.quotaMaxAccountBytes
    });

    if (result.status === 'quota_exceeded') return fail(reply, 413, 'quota_exceeded', 'Account storage quota exceeded');
    if (result.status === 'duplicate') return fail(reply, 409, 'duplicate_snapshot', 'snapshotId already exists');
    if (result.status === 'conflict') {
      return fail(reply, 409, 'conflict', 'Base snapshot is not the current head', {
        currentHeadSnapshotId: result.currentHeadSnapshotId
      });
    }

    sseHub.broadcast(req.auth!.accountUuid, {
      type: 'profile.updated',
      profileId,
      snapshotId: result.snapshot.snapshotId,
      sourceDeviceId: req.auth!.deviceId
    });
    const { accountUuid: _a, ...snapshot } = result.snapshot;
    return {
      snapshot,
      profile: {
        profileId: result.profile.profileId,
        profileName: result.profile.profileName,
        headSnapshotId: result.profile.headSnapshotId,
        updatedAt: result.profile.updatedAt
      }
    };
  });

  app.get('/v1/profiles/:profileId/snapshots', { preHandler: requireTrusted }, async (req) => {
    const { profileId } = req.params as { profileId: string };
    const snapshots = await storage.listSnapshots(req.auth!.accountUuid, profileId);
    return { snapshots: snapshots.map(({ accountUuid: _a, ...s }) => s) };
  });

  app.get('/v1/profiles/:profileId/snapshots/:snapshotId', { preHandler: requireTrusted }, async (req, reply) => {
    const { profileId, snapshotId } = req.params as { profileId: string; snapshotId: string };
    if (!SNAPSHOT_ID_PATTERN.test(snapshotId)) return fail(reply, 400, 'invalid_request', 'Invalid snapshotId');
    const snap = await storage.getSnapshot(req.auth!.accountUuid, profileId, snapshotId);
    if (!snap) return fail(reply, 404, 'not_found');
    return snapshotJson(snap, true);
  });

  app.get('/v1/events', { preHandler: requireTrusted }, async (req, reply) => {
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

  // ---- Public shares ----------------------------------------------------------------------------

  app.post('/v1/shares', { preHandler: requireTrusted }, async (req, reply) => {
    const parsed = CreatePublicShareSchema.safeParse(req.body);
    if (!parsed.success) return fail(reply, 400, 'invalid_request', undefined, { details: parsed.error.flatten() });

    // Public shares accept ONLY portable global vanilla keys.
    const portable: Record<string, string> = {};
    for (const [key, val] of Object.entries(parsed.data.settings)) {
      if (shareRegistry.effectiveScope(key) !== 'global') {
        return fail(reply, 400, 'invalid_request', `Non-portable key disallowed in public shares: ${key}`);
      }
      const check = shareRegistry.validate(key, val);
      if (!check.valid) return fail(reply, 400, 'invalid_request', `Invalid value for ${key}: ${check.reason}`);
      portable[key] = val;
    }

    const shareId = randomBytes(9).toString('base64url');
    await storage.createPublicShare({
      shareId,
      accountUuid: req.auth!.accountUuid,
      name: parsed.data.name,
      dataVersion: parsed.data.dataVersion,
      settings: portable,
      createdAt: new Date().toISOString()
    });
    return { shareId, url: `${config.publicBaseUrl}/v1/shares/${shareId}` };
  });

  app.get('/v1/shares/:shareId', async (req, reply) => {
    const { shareId } = req.params as { shareId: string };
    const share = await storage.getPublicShare(shareId);
    if (!share) return fail(reply, 404, 'not_found');
    const { accountUuid: _a, ...publicShare } = share;
    return publicShare;
  });

  // ---- Account ----------------------------------------------------------------------------------

  app.get('/v1/export', { preHandler: requireTrusted }, async (req) => {
    const data = await storage.exportAccountData(req.auth!.accountUuid);
    return {
      account: data.account ? { uuid: data.account.uuid, username: data.account.username, createdAt: data.account.createdAt } : null,
      devices: data.devices.map(publicDevice),
      profiles: data.profiles.map((p) => ({
        profileId: p.profileId,
        profileName: p.profileName,
        headSnapshotId: p.headSnapshotId,
        updatedAt: p.updatedAt
      })),
      snapshots: data.snapshots.map((s) => snapshotJson(s, true))
    };
  });

  app.delete('/v1/account', { preHandler: requireTrusted }, async (req) => {
    await storage.deleteAccount(req.auth!.accountUuid);
    return { ok: true };
  });

  return app;
}
