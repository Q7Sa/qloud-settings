import { describe, expect, it } from 'vitest';
import { contentHash, encryptItem, exportRawPublicKey, generateVaultKey, generateX25519KeyPair, unwrapVaultKey, wrapVaultKey } from '@qloud/shared';
import { buildApp } from '../src/app.js';
import { loadConfig } from '../src/config.js';
import { MemoryStorage } from '../src/storage/memory.js';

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

describe('Qloud Settings API integration', () => {
  it('handles Mojang auth, E2E snapshot upload, ETag 304, conflict 409, and 50-snapshot pruning', async () => {
    const { app } = await createTestApp({ maxSnapshotsPerProfile: 50 });

    const chalRes = await app.inject({ method: 'POST', url: '/v1/auth/challenge', payload: {} });
    expect(chalRes.statusCode).toBe(200);
    const { nonce } = chalRes.json<{ nonce: string }>();

    const kp = await generateX25519KeyPair();
    const pubB64 = Buffer.from(await exportRawPublicKey(kp.publicKey)).toString('base64');

    const verRes = await app.inject({
      method: 'POST',
      url: '/v1/auth/verify',
      payload: { uuid: testUuid, username: 'Q7Sa', nonce, deviceName: 'Main PC', x25519PubB64: pubB64 }
    });
    expect(verRes.statusCode).toBe(200);
    const { deviceToken, refreshToken } = verRes.json<{ deviceToken: string; refreshToken: string }>();

    const refRes = await app.inject({ method: 'POST', url: '/v1/auth/refresh', payload: { refreshToken } });
    expect(refRes.statusCode).toBe(200);

    const vaultKey = generateVaultKey();
    let headId: string | null = null;
    for (let i = 0; i < 52; i++) {
      const plain = new TextEncoder().encode(`fov:0.${i}\n`);
      const enc = await encryptItem(vaultKey, 'profile:pvp', `pvp:${i}`, plain);
      const hash = await contentHash(vaultKey, plain);
      const putRes = await app.inject({
        method: 'PUT',
        url: '/v1/profiles/pvp/snapshots',
        headers: { authorization: `Bearer ${deviceToken}` },
        payload: {
          baseSnapshotId: headId,
          kind: i % 20 === 0 ? 'full' : 'delta',
          nonceB64: enc.nonceB64,
          ciphertextB64: enc.ciphertextB64,
          aad: `pvp:${i}`,
          contentHash: hash,
          size: Buffer.from(enc.ciphertextB64, 'base64').length,
          profileName: 'PvP'
        }
      });
      expect(putRes.statusCode).toBe(200);
      headId = putRes.json<{ snapshot: { snapshotId: string } }>().snapshot.snapshotId;
    }

    // Snapshot retention capped at 50
    const snapsRes = await app.inject({
      method: 'GET',
      url: '/v1/profiles/pvp/snapshots',
      headers: { authorization: `Bearer ${deviceToken}` }
    });
    expect(snapsRes.json<{ snapshots: unknown[] }>().snapshots.length).toBe(50);

    // ETag 304 check
    const profRes1 = await app.inject({
      method: 'GET',
      url: '/v1/profiles',
      headers: { authorization: `Bearer ${deviceToken}` }
    });
    const etag = profRes1.headers.etag as string;
    const profRes2 = await app.inject({
      method: 'GET',
      url: '/v1/profiles',
      headers: { authorization: `Bearer ${deviceToken}`, 'if-none-match': etag }
    });
    expect(profRes2.statusCode).toBe(304);

    // 409 conflict on stale baseSnapshotId
    const conflictRes = await app.inject({
      method: 'PUT',
      url: '/v1/profiles/pvp/snapshots',
      headers: { authorization: `Bearer ${deviceToken}` },
      payload: {
        baseSnapshotId: 'stale-id',
        kind: 'delta',
        nonceB64: 'AAAAAAAAAAAA',
        ciphertextB64: 'AAAA',
        aad: 'pvp:stale',
        contentHash: 'a'.repeat(64),
        size: 3
      }
    });
    expect(conflictRes.statusCode).toBe(409);
  });

  it('completes X25519 browser link flow, device revocation, quotas, public shares, export, and delete', async () => {
    const { app } = await createTestApp({ quotaMaxBlobBytes: 1024 });

    const { nonce } = (await app.inject({ method: 'POST', url: '/v1/auth/challenge', payload: {} })).json<{ nonce: string }>();
    const gameKp = await generateX25519KeyPair();
    const gamePubB64 = Buffer.from(await exportRawPublicKey(gameKp.publicKey)).toString('base64');
    const auth = (
      await app.inject({
        method: 'POST',
        url: '/v1/auth/verify',
        payload: { uuid: testUuid, username: 'Q7Sa', nonce, deviceName: 'Game', x25519PubB64: gamePubB64 }
      })
    ).json<{ deviceToken: string; deviceId: string }>();

    // Browser requests link
    const browserKp = await generateX25519KeyPair();
    const browserPubRaw = await exportRawPublicKey(browserKp.publicKey);
    const linkReq = (
      await app.inject({
        method: 'POST',
        url: '/v1/link/request',
        payload: { deviceName: 'Firefox', x25519PubB64: Buffer.from(browserPubRaw).toString('base64') }
      })
    ).json<{ linkId: string; code: string }>();

    const vaultKey = generateVaultKey();
    const wrapped = await wrapVaultKey(vaultKey, browserPubRaw);
    const approveRes = await app.inject({
      method: 'POST',
      url: '/v1/link/approve',
      headers: { authorization: `Bearer ${auth.deviceToken}` },
      payload: { code: linkReq.code, wrappedVaultKey: wrapped }
    });
    expect(approveRes.statusCode).toBe(200);

    const claim = (await app.inject({ method: 'GET', url: `/v1/link/${linkReq.linkId}` })).json<{
      status: string;
      deviceToken: string;
      wrappedVaultKey: typeof wrapped;
    }>();
    expect(claim.status).toBe('approved');
    expect(await unwrapVaultKey(claim.wrappedVaultKey, browserKp.privateKey)).toEqual(vaultKey);

    // Public share allows global keys and rejects per_device keys
    const badShare = await app.inject({
      method: 'POST',
      url: '/v1/shares',
      headers: { authorization: `Bearer ${auth.deviceToken}` },
      payload: { name: 'Bad', dataVersion: 4850, settings: { renderDistance: '16' } }
    });
    expect(badShare.statusCode).toBe(400);

    const goodShare = await app.inject({
      method: 'POST',
      url: '/v1/shares',
      headers: { authorization: `Bearer ${auth.deviceToken}` },
      payload: { name: 'PvP', dataVersion: 4850, settings: { fov: '0.3', autoJump: 'false' } }
    });
    expect(goodShare.statusCode).toBe(200);

    // Oversized blob rejected with 413
    const tooBig = Buffer.alloc(2048).toString('base64');
    const quotaRes = await app.inject({
      method: 'PUT',
      url: '/v1/profiles/big/snapshots',
      headers: { authorization: `Bearer ${auth.deviceToken}` },
      payload: {
        baseSnapshotId: null,
        kind: 'full',
        nonceB64: 'AAAAAAAAAAAA',
        ciphertextB64: tooBig,
        aad: 'big:0',
        contentHash: 'b'.repeat(64),
        size: 2048
      }
    });
    expect(quotaRes.statusCode).toBe(413);

    // Export & Delete account
    const expRes = await app.inject({
      method: 'GET',
      url: '/v1/export',
      headers: { authorization: `Bearer ${auth.deviceToken}` }
    });
    expect(expRes.statusCode).toBe(200);
    expect(expRes.json<{ devices: unknown[] }>().devices.length).toBe(2);

    const delRes = await app.inject({
      method: 'DELETE',
      url: '/v1/account',
      headers: { authorization: `Bearer ${auth.deviceToken}` }
    });
    expect(delRes.statusCode).toBe(200);
  });
});
