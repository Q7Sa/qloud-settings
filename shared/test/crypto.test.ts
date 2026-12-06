import { describe, expect, it } from 'vitest';
import {
  contentHash,
  decodeRecoveryKey,
  decryptItem,
  encodeRecoveryKey,
  encryptItem,
  exportRawPublicKey,
  generateVaultKey,
  generateX25519KeyPair,
  importRawEd25519PublicKey,
  importVaultKey,
  keyFingerprint,
  ServiceManifestSchema,
  unwrapVaultKey,
  verifyEd25519,
  wrapVaultKey
} from '../src/index.js';

describe('WebCrypto vault and manifest primitives', () => {
  it('encrypts/decrypts with deflate-raw + AAD binding', async () => {
    const vaultKey = generateVaultKey();
    const plaintext = new TextEncoder().encode('fov:0.25\nautoJump:false\n'.repeat(12));
    const payload = await encryptItem(vaultKey, 'profile:pvp', 'pvp:snap-1:4850', plaintext);
    const decrypted = await decryptItem(vaultKey, 'profile:pvp', 'pvp:snap-1:4850', payload);
    expect(decrypted).toEqual(plaintext);

    await expect(decryptItem(vaultKey, 'profile:pvp', 'pvp:snap-2:4850', payload)).rejects.toThrow();
  });

  it('imports non-extractable HKDF CryptoKey interoperable with raw bytes', async () => {
    const rawKey = generateVaultKey();
    const nonExtractable = await importVaultKey(rawKey);
    expect(nonExtractable.extractable).toBe(false);
    await expect(globalThis.crypto.subtle.exportKey('raw', nonExtractable)).rejects.toThrow();

    const plaintext = new TextEncoder().encode('fov:0.35\ntoggleSprint:true\n'.repeat(8));
    const fromCryptoKey = await encryptItem(nonExtractable, 'profile:pvp', 'qloud:v1:pvp:snap_1:root:4850', plaintext);
    expect(await decryptItem(rawKey, 'profile:pvp', 'qloud:v1:pvp:snap_1:root:4850', fromCryptoKey)).toEqual(plaintext);
    expect(await decryptItem(nonExtractable, 'profile:pvp', 'qloud:v1:pvp:snap_1:root:4850', fromCryptoKey)).toEqual(
      plaintext
    );
  });

  it('wraps and unwraps vault keys over X25519', async () => {
    const vaultKey = generateVaultKey();
    const browserKp = await generateX25519KeyPair();
    const pubRaw = await exportRawPublicKey(browserKp.publicKey);
    const fp = await keyFingerprint(pubRaw);
    expect(fp.split(':').length).toBe(4);

    const wrapped = await wrapVaultKey(vaultKey, pubRaw);
    const unwrapped = await unwrapVaultKey(wrapped, browserKp.privateKey);
    expect(unwrapped).toEqual(vaultKey);
  });

  it('encodes/decodes recovery keys with checksum detection and keyed hashes', async () => {
    // Fixed key: the checksum is only 8 bits, so a random key + random typo collides 1 time in 256.
    const vaultKey = Uint8Array.from({ length: 32 }, (_, i) => i);
    const rec = await encodeRecoveryKey(vaultKey);
    expect(await decodeRecoveryKey(rec)).toEqual(vaultKey);
    expect(await decodeRecoveryKey(await encodeRecoveryKey(generateVaultKey()))).toHaveLength(32);

    const bad = (rec[0] === 'A' ? 'B' : 'A') + rec.slice(1);
    await expect(decodeRecoveryKey(bad)).rejects.toThrow();

    const data = new TextEncoder().encode('fov:0.0\n');
    const h1 = await contentHash(vaultKey, data);
    expect(h1).toHaveLength(64);
    expect(await contentHash(vaultKey, data)).toBe(h1);
  });

  it('verifies Ed25519 signatures and ServiceManifest schema', async () => {
    const kp = (await globalThis.crypto.subtle.generateKey({ name: 'Ed25519' }, true, ['sign', 'verify'])) as CryptoKeyPair;
    const rawPub = await exportRawPublicKey(kp.publicKey);
    const imported = await importRawEd25519PublicKey(rawPub);
    const msg = new TextEncoder().encode('{"serial":1}');
    const sig = new Uint8Array(await globalThis.crypto.subtle.sign({ name: 'Ed25519' }, kp.privateKey, msg));

    expect(await verifyEd25519(imported, msg, sig)).toBe(true);
    expect(await verifyEd25519(imported, new TextEncoder().encode('{"serial":2}'), sig)).toBe(false);

    const parsed = ServiceManifestSchema.parse({
      schema: 1,
      serial: 1,
      issued: '2026-12-06T00:00:00Z',
      expires: '2027-03-06T00:00:00Z',
      api: ['https://qloud-api.q7sa.net'],
      web: 'https://qloud.q7sa.net',
      status: 'ok'
    });
    expect(parsed.api[0]).toBe('https://qloud-api.q7sa.net');
  });
});
