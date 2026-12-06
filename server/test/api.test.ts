import { describe, expect, it } from 'vitest';
import {
  decryptItem,
  encryptItem,
  exportRawPublicKey,
  fromBase64,
  generateVaultKey,
  generateX25519KeyPair,
  newSnapshotId,
  recoveryVerifier,
  snapshotAad,
  unwrapVaultKey,
  wrapVaultKey
} from '@qloud/shared';
import type { FastifyInstance } from 'fastify';
import { buildApp } from '../src/app.js';
import { loadConfig } from '../src/config.js';
import { MemoryStorage } from '../src/storage/memory.js';
import { SseHub } from '../src/sse.js';

const testUuid = '1234567890abcdef1234567890abcdef';

async function createTestApp(overrides: Partial<ReturnType<typeof loadConfig>> = {}) {
  const storage = new MemoryStorage();
  const config = { ...loadConfig({ TOKEN_SECRET: 'test-secret-that-is-over-32-chars-long!!' }), ...overrides };
  const app = await buildApp({
    config,
    storage,
    enableRateLimit: false,
    mojangVerifier: async (username) => ({ id: testUuid, name: username })
  });
  return { app, storage, config };
}

const bearer = (token: string) => ({ authorization: `Bearer ${token}` });

async function newDeviceKeys() {
  const kp = await generateX25519KeyPair();
  const raw = await exportRawPublicKey(kp.publicKey);
  return { kp, raw, b64: Buffer.from(raw).toString('base64') };
}

async function verifyDevice(app: FastifyInstance, deviceName: string, pubB64: string, recoveryVerifierB64?: string) {
  const { nonce } = (await app.inject({ method: 'POST', url: '/v1/auth/challenge', payload: {} })).json<{ nonce: string }>();
  return app.inject({
    method: 'POST',
    url: '/v1/auth/verify',
    payload: { uuid: testUuid, username: 'Q7Sa', nonce, deviceName, x25519PubB64: pubB64, recoveryVerifierB64 }
  });
}

type VerifyResult = { deviceId: string; deviceToken: string; refreshToken: string; trust: string; accountIsNew: boolean };

async function firstDevice(app: FastifyInstance) {
  const keys = await newDeviceKeys();
  const vaultKey = generateVaultKey();
  const res = await verifyDevice(app, 'Main PC', keys.b64, await recoveryVerifier(vaultKey));
  expect(res.statusCode).toBe(200);
  return { ...res.json<VerifyResult>(), vaultKey, keys };
}

async function putSnapshot(
  app: FastifyInstance,
  token: string,
  vaultKey: Uint8Array,
  profileId: string,
  baseSnapshotId: string | null,
  plaintext: string,
  snapshotId = newSnapshotId()
) {
  const dataVersion = 4850;
  const aad = snapshotAad({ profileId, snapshotId, baseSnapshotId, dataVersion });
  const enc = await encryptItem(vaultKey, `profile:${profileId}`, aad, new TextEncoder().encode(plaintext));
  const res = await app.inject({
    method: 'PUT',
    url: `/v1/profiles/${profileId}/snapshots`,
    headers: bearer(token),
    payload: {
      snapshotId,
      baseSnapshotId,
      kind: 'full',
      dataVersion,
      nonceB64: enc.nonceB64,
      ciphertextB64: enc.ciphertextB64,
      profileName: 'PvP'
    }
  });
  return { res, snapshotId };
}

async function pullAndDecrypt(app: FastifyInstance, token: string, vaultKey: Uint8Array, profileId: string, snapshotId: string) {
  const res = await app.inject({ method: 'GET', url: `/v1/profiles/${profileId}/snapshots/${snapshotId}`, headers: bearer(token) });
  expect(res.statusCode).toBe(200);
  const s = res.json<{ baseSnapshotId: string | null; dataVersion: number; nonceB64: string; ciphertextB64: string }>();
  const aad = snapshotAad({ profileId, snapshotId, baseSnapshotId: s.baseSnapshotId, dataVersion: s.dataVersion });
  const plain = await decryptItem(vaultKey, `profile:${profileId}`, aad, { nonceB64: s.nonceB64, ciphertextB64: s.ciphertextB64 });
  return new TextDecoder().decode(plain);
}

describe('auth and device trust', () => {
  it('requires a recovery verifier for the first device and makes it trusted', async () => {
    const { app } = await createTestApp();
    const keys = await newDeviceKeys();
    const noVerifier = await verifyDevice(app, 'Main PC', keys.b64);
    expect(noVerifier.statusCode).toBe(400);
    expect(noVerifier.json<{ error: string }>().error).toBe('recovery_verifier_required');

    const first = await firstDevice(app);
    expect(first.trust).toBe('trusted');
    expect(first.accountIsNew).toBe(true);
  });

  it('challenge nonces are single-use', async () => {
    const { app } = await createTestApp();
    const keys = await newDeviceKeys();
    const { nonce } = (await app.inject({ method: 'POST', url: '/v1/auth/challenge', payload: {} })).json<{ nonce: string }>();
    const payload = {
      uuid: testUuid,
      username: 'Q7Sa',
      nonce,
      deviceName: 'PC',
      x25519PubB64: keys.b64,
      recoveryVerifierB64: await recoveryVerifier(generateVaultKey())
    };
    expect((await app.inject({ method: 'POST', url: '/v1/auth/verify', payload })).statusCode).toBe(200);
    expect((await app.inject({ method: 'POST', url: '/v1/auth/verify', payload })).statusCode).toBe(401);
  });

  it('a second Minecraft login is pending until a trusted device approves it', async () => {
    const { app } = await createTestApp();
    const first = await firstDevice(app);

    const laptopKeys = await newDeviceKeys();
    const laptop = (await verifyDevice(app, 'Laptop', laptopKeys.b64)).json<VerifyResult>();
    expect(laptop.trust).toBe('pending');
    expect(laptop.accountIsNew).toBe(false);

    // Pending device can't touch data, devices, or the account.
    for (const [method, url] of [
      ['GET', '/v1/profiles'],
      ['GET', '/v1/devices'],
      ['GET', '/v1/export'],
      ['DELETE', '/v1/account'],
      ['DELETE', `/v1/devices/${first.deviceId}`]
    ] as const) {
      const res = await app.inject({ method, url, headers: bearer(laptop.deviceToken) });
      expect(res.statusCode, `${method} ${url}`).toBe(403);
      expect(res.json<{ error: string }>().error).toBe('device_pending');
    }
    const blockedPut = await putSnapshot(app, laptop.deviceToken, generateVaultKey(), 'pvp', null, 'fov:0.1');
    expect(blockedPut.res.statusCode).toBe(403);

    // Trusted device sees it as pending and approves it with a wrapped vault key.
    const list = (await app.inject({ method: 'GET', url: '/v1/devices', headers: bearer(first.deviceToken) })).json<{
      devices: { id: string; trust: string; x25519PubB64: string }[];
    }>();
    const pending = list.devices.find((d) => d.id === laptop.deviceId)!;
    expect(pending.trust).toBe('pending');
    const wrapped = await wrapVaultKey(first.vaultKey, fromBase64(pending.x25519PubB64));
    const approve = await app.inject({
      method: 'POST',
      url: `/v1/devices/${laptop.deviceId}/approve`,
      headers: bearer(first.deviceToken),
      payload: { wrappedVaultKey: wrapped }
    });
    expect(approve.statusCode).toBe(200);

    const self = (await app.inject({ method: 'GET', url: '/v1/devices/self', headers: bearer(laptop.deviceToken) })).json<{
      trust: string;
      wrappedVaultKey: typeof wrapped;
    }>();
    expect(self.trust).toBe('trusted');
    expect(await unwrapVaultKey(self.wrappedVaultKey, laptopKeys.kp.privateKey)).toEqual(first.vaultKey);
    expect((await app.inject({ method: 'GET', url: '/v1/profiles', headers: bearer(laptop.deviceToken) })).statusCode).toBe(200);

    // Approving again (no longer pending) fails.
    const again = await app.inject({
      method: 'POST',
      url: `/v1/devices/${laptop.deviceId}/approve`,
      headers: bearer(first.deviceToken),
      payload: { wrappedVaultKey: wrapped }
    });
    expect(again.statusCode).toBe(404);
  });

  it('tells the account devices when a new PC is waiting for approval (device.pending)', async () => {
    const events: { account: string; event: any }[] = [];
    class RecordingHub extends SseHub {
      override broadcast(account: string, event: unknown): void {
        events.push({ account, event });
      }
    }
    const hub = new RecordingHub(60_000);
    const app = await buildApp({
      config: loadConfig({ TOKEN_SECRET: 'test-secret-that-is-over-32-chars-long!!' }),
      storage: new MemoryStorage(),
      enableRateLimit: false,
      sseHub: hub,
      mojangVerifier: async (u) => ({ id: testUuid, name: u })
    });
    await firstDevice(app);
    expect(events.filter((e) => e.event.type === 'device.pending')).toHaveLength(0);
    const keys = await newDeviceKeys();
    const laptop = (await verifyDevice(app, 'Laptop', keys.b64)).json<VerifyResult>();
    const pending = events.filter((e) => e.event.type === 'device.pending');
    expect(pending).toHaveLength(1);
    expect(pending[0].account).toBe(testUuid);
    expect(pending[0].event).toMatchObject({ deviceId: laptop.deviceId, deviceName: 'Laptop', x25519PubB64: keys.b64 });
    hub.close();
  });

  it('a pending device can promote itself with the recovery key, rate-limited', async () => {
    const storage = new MemoryStorage();
    const config = loadConfig({ TOKEN_SECRET: 'test-secret-that-is-over-32-chars-long!!' });
    const app = await buildApp({
      config,
      storage,
      enableRateLimit: false,
      recoverAttemptsPerHour: 3,
      mojangVerifier: async (u) => ({ id: testUuid, name: u })
    });
    const first = await firstDevice(app);
    const newPc = (await verifyDevice(app, 'New PC', (await newDeviceKeys()).b64)).json<VerifyResult>();

    const wrong = await app.inject({
      method: 'POST',
      url: '/v1/auth/recover',
      headers: bearer(newPc.deviceToken),
      payload: { recoveryVerifierB64: await recoveryVerifier(generateVaultKey()) }
    });
    expect(wrong.statusCode).toBe(403);

    const right = await app.inject({
      method: 'POST',
      url: '/v1/auth/recover',
      headers: bearer(newPc.deviceToken),
      payload: { recoveryVerifierB64: await recoveryVerifier(first.vaultKey) }
    });
    expect(right.statusCode).toBe(200);
    expect(right.json<{ trust: string }>().trust).toBe('trusted');

    // Rate limit: a fresh pending device gets 3 attempts per hour per account (2 used above).
    const other = (await verifyDevice(app, 'Other', (await newDeviceKeys()).b64)).json<VerifyResult>();
    const bad = { recoveryVerifierB64: await recoveryVerifier(generateVaultKey()) };
    expect((await app.inject({ method: 'POST', url: '/v1/auth/recover', headers: bearer(other.deviceToken), payload: bad })).statusCode).toBe(403);
    expect((await app.inject({ method: 'POST', url: '/v1/auth/recover', headers: bearer(other.deviceToken), payload: bad })).statusCode).toBe(429);
  });

  it('refresh tokens rotate and the old one stops working', async () => {
    const { app } = await createTestApp();
    const first = await firstDevice(app);
    const r1 = await app.inject({ method: 'POST', url: '/v1/auth/refresh', payload: { refreshToken: first.refreshToken } });
    expect(r1.statusCode).toBe(200);
    const { refreshToken: second } = r1.json<{ refreshToken: string }>();
    expect(second).not.toBe(first.refreshToken);
    expect((await app.inject({ method: 'POST', url: '/v1/auth/refresh', payload: { refreshToken: first.refreshToken } })).statusCode).toBe(401);
    expect((await app.inject({ method: 'POST', url: '/v1/auth/refresh', payload: { refreshToken: second } })).statusCode).toBe(200);
  });
});

describe('browser linking', () => {
  it('needs the poll secret, issues the device once, then returns 410', async () => {
    const { app } = await createTestApp();
    const game = await firstDevice(app);
    const browser = await newDeviceKeys();

    const link = (
      await app.inject({ method: 'POST', url: '/v1/link/request', payload: { deviceName: 'Firefox', x25519PubB64: browser.b64 } })
    ).json<{ linkId: string; code: string; pollSecret: string }>();

    const poll = (secret?: string) =>
      app.inject({ method: 'GET', url: `/v1/link/${link.linkId}`, headers: secret ? { 'x-link-secret': secret } : {} });

    expect((await poll()).statusCode).toBe(401);
    expect((await poll('wrong-secret-wrong-secret-wrong')).statusCode).toBe(404);
    expect((await poll(link.pollSecret)).json<{ status: string }>().status).toBe('pending');

    const pendingInfo = await app.inject({ method: 'GET', url: `/v1/link/pending/${link.code}`, headers: bearer(game.deviceToken) });
    expect(pendingInfo.statusCode).toBe(200);
    const wrapped = await wrapVaultKey(game.vaultKey, browser.raw);
    expect(
      (
        await app.inject({
          method: 'POST',
          url: '/v1/link/approve',
          headers: bearer(game.deviceToken),
          payload: { code: link.code, wrappedVaultKey: wrapped }
        })
      ).statusCode
    ).toBe(200);

    const claim = await poll(link.pollSecret);
    expect(claim.statusCode).toBe(200);
    const body = claim.json<{ status: string; deviceToken: string; wrappedVaultKey: typeof wrapped }>();
    expect(body.status).toBe('approved');
    expect(await unwrapVaultKey(body.wrappedVaultKey, browser.kp.privateKey)).toEqual(game.vaultKey);
    expect((await app.inject({ method: 'GET', url: '/v1/profiles', headers: bearer(body.deviceToken) })).statusCode).toBe(200);

    const replay = await poll(link.pollSecret);
    expect(replay.statusCode).toBe(410);
    const devices = (await app.inject({ method: 'GET', url: '/v1/devices', headers: bearer(game.deviceToken) })).json<{ devices: unknown[] }>();
    expect(devices.devices.length).toBe(2);
  });

  it('pending devices cannot approve link codes', async () => {
    const { app } = await createTestApp();
    await firstDevice(app);
    const pending = (await verifyDevice(app, 'Laptop', (await newDeviceKeys()).b64)).json<VerifyResult>();
    const browser = await newDeviceKeys();
    const link = (
      await app.inject({ method: 'POST', url: '/v1/link/request', payload: { deviceName: 'Edge', x25519PubB64: browser.b64 } })
    ).json<{ code: string }>();
    const res = await app.inject({
      method: 'POST',
      url: '/v1/link/approve',
      headers: bearer(pending.deviceToken),
      payload: { code: link.code, wrappedVaultKey: await wrapVaultKey(generateVaultKey(), browser.raw) }
    });
    expect(res.statusCode).toBe(403);
  });
});

describe('snapshots', () => {
  it('round-trips ciphertext with the contract AAD, including identical plaintext saved twice', async () => {
    const { app } = await createTestApp();
    const dev = await firstDevice(app);

    const a = await putSnapshot(app, dev.deviceToken, dev.vaultKey, 'pvp', null, 'fov:0.5\n');
    expect(a.res.statusCode).toBe(200);
    const b = await putSnapshot(app, dev.deviceToken, dev.vaultKey, 'pvp', a.snapshotId, 'fov:0.9\n');
    expect(b.res.statusCode).toBe(200);
    // Revert to the same content as `a` (this broke with the old plaintext-hash dedup).
    const c = await putSnapshot(app, dev.deviceToken, dev.vaultKey, 'pvp', b.snapshotId, 'fov:0.5\n');
    expect(c.res.statusCode).toBe(200);
    // Same content in another profile.
    const d = await putSnapshot(app, dev.deviceToken, dev.vaultKey, 'building', null, 'fov:0.5\n');
    expect(d.res.statusCode).toBe(200);

    expect(await pullAndDecrypt(app, dev.deviceToken, dev.vaultKey, 'pvp', a.snapshotId)).toBe('fov:0.5\n');
    expect(await pullAndDecrypt(app, dev.deviceToken, dev.vaultKey, 'pvp', c.snapshotId)).toBe('fov:0.5\n');
    expect(await pullAndDecrypt(app, dev.deviceToken, dev.vaultKey, 'building', d.snapshotId)).toBe('fov:0.5\n');
  });

  it('rejects stale bases, duplicate ids and bad ids; supports ETag 304', async () => {
    const { app } = await createTestApp();
    const dev = await firstDevice(app);
    const a = await putSnapshot(app, dev.deviceToken, dev.vaultKey, 'pvp', null, 'x');

    const stale = await putSnapshot(app, dev.deviceToken, dev.vaultKey, 'pvp', null, 'y');
    expect(stale.res.statusCode).toBe(409);
    expect(stale.res.json<{ error: string; currentHeadSnapshotId: string }>()).toMatchObject({
      error: 'conflict',
      currentHeadSnapshotId: a.snapshotId
    });

    const dup = await putSnapshot(app, dev.deviceToken, dev.vaultKey, 'pvp', a.snapshotId, 'z', a.snapshotId);
    expect(dup.res.statusCode).toBe(409);
    expect(dup.res.json<{ error: string }>().error).toBe('duplicate_snapshot');

    const badProfile = await app.inject({ method: 'PUT', url: '/v1/profiles/Bad!Id/snapshots', headers: bearer(dev.deviceToken), payload: {} });
    expect(badProfile.statusCode).toBe(400);

    const p1 = await app.inject({ method: 'GET', url: '/v1/profiles', headers: bearer(dev.deviceToken) });
    const p2 = await app.inject({
      method: 'GET',
      url: '/v1/profiles',
      headers: { ...bearer(dev.deviceToken), 'if-none-match': p1.headers.etag as string }
    });
    expect(p2.statusCode).toBe(304);
  });

  it('keeps 50 snapshots per profile and really frees the pruned bytes', async () => {
    const { app, storage } = await createTestApp({ maxSnapshotsPerProfile: 50 });
    const dev = await firstDevice(app);
    let head: string | null = null;
    for (let i = 0; i < 53; i++) {
      const r = await putSnapshot(app, dev.deviceToken, dev.vaultKey, 'pvp', head, `fov:0.${i}\n`);
      expect(r.res.statusCode).toBe(200);
      head = r.snapshotId;
    }
    const list = (await app.inject({ method: 'GET', url: '/v1/profiles/pvp/snapshots', headers: bearer(dev.deviceToken) })).json<{
      snapshots: { byteSize: number }[];
    }>();
    expect(list.snapshots.length).toBe(50);
    const listed = list.snapshots.reduce((n, s) => n + s.byteSize, 0);
    const accountUuid = testUuid;
    expect(await storage.getAccountUsageBytes(accountUuid)).toBe(listed);
  });

  it('enforces the account quota inside the write, even across profiles', async () => {
    const rnd = () => Buffer.from(crypto.getRandomValues(new Uint8Array(96))).toString('hex');
    // Measure one snapshot's ciphertext size, then allow room for exactly two.
    const probe = await encryptItem(generateVaultKey(), 'profile:p', 'aad', new TextEncoder().encode(rnd()));
    const size = Buffer.from(probe.ciphertextB64, 'base64').length;
    const { app } = await createTestApp({ quotaMaxAccountBytes: Math.floor(size * 2.5) });
    const dev = await firstDevice(app);
    expect((await putSnapshot(app, dev.deviceToken, dev.vaultKey, 'one', null, rnd())).res.statusCode).toBe(200);
    const [b, c] = await Promise.all([
      putSnapshot(app, dev.deviceToken, dev.vaultKey, 'two', null, rnd()),
      putSnapshot(app, dev.deviceToken, dev.vaultKey, 'three', null, rnd())
    ]);
    expect([b.res.statusCode, c.res.statusCode].sort()).toEqual([200, 413]);
  });

  it('enforces the per-snapshot size limit', async () => {
    const { app } = await createTestApp({ quotaMaxBlobBytes: 1024 });
    const dev = await firstDevice(app);
    const res = await app.inject({
      method: 'PUT',
      url: '/v1/profiles/big/snapshots',
      headers: bearer(dev.deviceToken),
      payload: {
        snapshotId: newSnapshotId(),
        baseSnapshotId: null,
        kind: 'full',
        dataVersion: 4850,
        nonceB64: 'AAAAAAAAAAAAAAAA',
        ciphertextB64: Buffer.alloc(2048).toString('base64')
      }
    });
    expect(res.statusCode).toBe(413);
  });
});

describe('shares, export and deletion', () => {
  it('public shares only take global keys and do not reveal the owner', async () => {
    const { app } = await createTestApp();
    const dev = await firstDevice(app);
    const bad = await app.inject({
      method: 'POST',
      url: '/v1/shares',
      headers: bearer(dev.deviceToken),
      payload: { name: 'Bad', dataVersion: 4850, settings: { renderDistance: '16' } }
    });
    expect(bad.statusCode).toBe(400);
    const good = await app.inject({
      method: 'POST',
      url: '/v1/shares',
      headers: bearer(dev.deviceToken),
      payload: { name: 'PvP', dataVersion: 4850, settings: { fov: '0.3', autoJump: 'false' } }
    });
    expect(good.statusCode).toBe(200);
    const share = await app.inject({ method: 'GET', url: `/v1/shares/${good.json<{ shareId: string }>().shareId}` });
    expect(share.statusCode).toBe(200);
    expect(share.json()).not.toHaveProperty('accountUuid');
  });

  it('export includes ciphertext but no token hashes; deleting the account removes everything', async () => {
    const { app, storage } = await createTestApp();
    const dev = await firstDevice(app);
    await putSnapshot(app, dev.deviceToken, dev.vaultKey, 'pvp', null, 'fov:0.5\n');

    const exp = await app.inject({ method: 'GET', url: '/v1/export', headers: bearer(dev.deviceToken) });
    expect(exp.statusCode).toBe(200);
    const text = exp.body;
    expect(text).not.toContain('refreshTokenHash');
    expect(text).not.toContain('recoveryVerifierHash');
    expect(exp.json<{ snapshots: { ciphertextB64: string }[] }>().snapshots[0].ciphertextB64.length).toBeGreaterThan(0);

    expect((await app.inject({ method: 'DELETE', url: '/v1/account', headers: bearer(dev.deviceToken) })).statusCode).toBe(200);
    expect(await storage.getAccount(testUuid)).toBeNull();
    expect(await storage.getAccountUsageBytes(testUuid)).toBe(0);
    expect((await app.inject({ method: 'GET', url: '/v1/profiles', headers: bearer(dev.deviceToken) })).statusCode).toBe(401);
  });
});
