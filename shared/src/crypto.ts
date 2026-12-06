const BASE32_ALPHABET = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567';
const encoder = new TextEncoder();

export interface EncryptedPayload {
  nonceB64: string;
  ciphertextB64: string;
}

export type VaultKeyInput = Uint8Array | CryptoKey;

export async function importVaultKey(rawKey: Uint8Array): Promise<CryptoKey> {
  if (rawKey.length !== 32) {
    throw new Error('Expected 32-byte vault key');
  }
  return getSubtle().importKey('raw', toArrayBuffer(rawKey), 'HKDF', false, ['deriveKey']);
}

export interface WrappedVaultKey {
  ephemeralPubB64: string;
  nonceB64: string;
  ciphertextB64: string;
}

function getSubtle(): SubtleCrypto {
  const subtle = globalThis.crypto?.subtle;
  if (!subtle) {
    throw new Error('WebCrypto subtle API is unavailable in this environment');
  }
  return subtle;
}

function toArrayBuffer(bytes: Uint8Array): ArrayBuffer {
  const copy = new Uint8Array(bytes.byteLength);
  copy.set(bytes);
  return copy.buffer;
}

export function toBase64(bytes: Uint8Array): string {
  let binary = '';
  for (let i = 0; i < bytes.length; i++) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary);
}

export function fromBase64(b64: string): Uint8Array {
  const binary = atob(b64.trim());
  const out = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) {
    out[i] = binary.charCodeAt(i);
  }
  return out;
}

export function randomBytes(length: number): Uint8Array {
  const out = new Uint8Array(length);
  globalThis.crypto.getRandomValues(out);
  return out;
}

export function generateVaultKey(): Uint8Array {
  return randomBytes(32);
}

export async function generateX25519KeyPair(): Promise<CryptoKeyPair> {
  return (await getSubtle().generateKey({ name: 'X25519' }, true, ['deriveBits'])) as CryptoKeyPair;
}

export async function exportRawPublicKey(key: CryptoKey): Promise<Uint8Array> {
  return new Uint8Array(await getSubtle().exportKey('raw', key));
}

export async function importRawX25519PublicKey(raw32: Uint8Array): Promise<CryptoKey> {
  return getSubtle().importKey('raw', toArrayBuffer(raw32), { name: 'X25519' }, true, []);
}

export async function importRawEd25519PublicKey(rawOrSpki: Uint8Array): Promise<CryptoKey> {
  const raw32 = rawOrSpki.length === 32 ? rawOrSpki : rawOrSpki.slice(rawOrSpki.length - 32);
  return getSubtle().importKey('raw', toArrayBuffer(raw32), { name: 'Ed25519' }, true, ['verify']);
}

export async function verifyEd25519(publicKey: CryptoKey, message: Uint8Array, signature: Uint8Array): Promise<boolean> {
  return getSubtle().verify({ name: 'Ed25519' }, publicKey, toArrayBuffer(signature), toArrayBuffer(message));
}

export async function hkdfSha256(ikm: Uint8Array, info: string, lengthBytes = 32): Promise<Uint8Array> {
  const subtle = getSubtle();
  const baseKey = await subtle.importKey('raw', toArrayBuffer(ikm), 'HKDF', false, ['deriveBits']);
  const bits = await subtle.deriveBits(
    {
      name: 'HKDF',
      hash: 'SHA-256',
      salt: new ArrayBuffer(32),
      info: toArrayBuffer(encoder.encode(info))
    },
    baseKey,
    lengthBytes * 8
  );
  return new Uint8Array(bits);
}

export async function wrapVaultKey(vaultKey: Uint8Array, recipientRawX25519Pub: Uint8Array): Promise<WrappedVaultKey> {
  const subtle = getSubtle();
  const ephemeral = await generateX25519KeyPair();
  const recipient = await importRawX25519PublicKey(recipientRawX25519Pub);
  const shared = new Uint8Array(
    await subtle.deriveBits({ name: 'X25519', public: recipient }, ephemeral.privateKey, 256)
  );
  const wrapKey = await hkdfSha256(shared, 'qloud:wrap:v1', 32);
  const ephemeralPubRaw = await exportRawPublicKey(ephemeral.publicKey);
  const sealed = await aesGcmEncrypt(wrapKey, vaultKey, ephemeralPubRaw);
  return {
    ephemeralPubB64: toBase64(ephemeralPubRaw),
    nonceB64: sealed.nonceB64,
    ciphertextB64: sealed.ciphertextB64
  };
}

export async function unwrapVaultKey(wrapped: WrappedVaultKey, recipientPriv: CryptoKey): Promise<Uint8Array> {
  const subtle = getSubtle();
  const ephemeralRaw = fromBase64(wrapped.ephemeralPubB64);
  const ephemeralPub = await importRawX25519PublicKey(ephemeralRaw);
  const shared = new Uint8Array(
    await subtle.deriveBits({ name: 'X25519', public: ephemeralPub }, recipientPriv, 256)
  );
  const wrapKey = await hkdfSha256(shared, 'qloud:wrap:v1', 32);
  return aesGcmDecrypt(wrapKey, wrapped.nonceB64, wrapped.ciphertextB64, ephemeralRaw);
}

async function deriveItemAesKey(
  vaultKey: VaultKeyInput,
  context: string,
  usages: KeyUsage[]
): Promise<CryptoKey> {
  const subtle = getSubtle();
  const baseKey =
    vaultKey instanceof Uint8Array
      ? await subtle.importKey('raw', toArrayBuffer(vaultKey), 'HKDF', false, ['deriveKey'])
      : vaultKey;
  return subtle.deriveKey(
    {
      name: 'HKDF',
      hash: 'SHA-256',
      salt: new ArrayBuffer(32),
      info: toArrayBuffer(encoder.encode(`qloud:item:${context}`))
    },
    baseKey,
    { name: 'AES-GCM', length: 256 },
    false,
    usages
  );
}

export async function encryptItem(
  vaultKey: VaultKeyInput,
  context: string,
  aad: string,
  plaintext: Uint8Array
): Promise<EncryptedPayload> {
  const compressed = await deflateRaw(plaintext);
  const itemKey = await deriveItemAesKey(vaultKey, context, ['encrypt']);
  return aesGcmEncryptWithKey(itemKey, compressed, encoder.encode(aad));
}

export async function decryptItem(
  vaultKey: VaultKeyInput,
  context: string,
  aad: string,
  payload: EncryptedPayload
): Promise<Uint8Array> {
  const itemKey = await deriveItemAesKey(vaultKey, context, ['decrypt']);
  const compressed = await aesGcmDecryptWithKey(itemKey, payload.nonceB64, payload.ciphertextB64, encoder.encode(aad));
  return inflateRaw(compressed);
}

export async function contentHash(vaultKey: Uint8Array, plaintext: Uint8Array): Promise<string> {
  const subtle = getSubtle();
  const hashKeyBytes = await hkdfSha256(vaultKey, 'qloud:hash:v1', 32);
  const hmacKey = await subtle.importKey(
    'raw',
    toArrayBuffer(hashKeyBytes),
    { name: 'HMAC', hash: 'SHA-256' },
    false,
    ['sign']
  );
  const sig = new Uint8Array(await subtle.sign('HMAC', hmacKey, toArrayBuffer(plaintext)));
  return Array.from(sig, (b) => b.toString(16).padStart(2, '0')).join('');
}

/**
 * Recovery verifier (contract §4): proves knowledge of the vault key to the server without revealing it.
 * Java twin: VaultCrypto.recoveryVerifier (HKDF info "qloud:recovery-verifier:v1", 32 bytes).
 */
export async function recoveryVerifier(vaultKey: Uint8Array): Promise<string> {
  return toBase64(await hkdfSha256(vaultKey, 'qloud:recovery-verifier:v1', 32));
}

/** Client-generated snapshot id (contract §3): "snap_" + 32 random lowercase hex chars. */
export function newSnapshotId(): string {
  return 'snap_' + Array.from(randomBytes(16), (b) => b.toString(16).padStart(2, '0')).join('');
}

export async function keyFingerprint(rawPublicKey: Uint8Array): Promise<string> {
  const digest = new Uint8Array(await getSubtle().digest('SHA-256', toArrayBuffer(rawPublicKey)));
  const parts: string[] = [];
  for (let i = 0; i < 8; i += 2) {
    parts.push(
      digest[i].toString(16).padStart(2, '0').toUpperCase() +
        digest[i + 1].toString(16).padStart(2, '0').toUpperCase()
    );
  }
  return parts.join(':');
}

export async function encodeRecoveryKey(vaultKey: Uint8Array): Promise<string> {
  if (vaultKey.length !== 32) throw new Error('Expected 32-byte vault key');
  const digest = new Uint8Array(await getSubtle().digest('SHA-256', toArrayBuffer(vaultKey)));
  const withCheck = new Uint8Array(33);
  withCheck.set(vaultKey, 0);
  withCheck[32] = digest[0];
  const raw = base32Encode(withCheck);
  const groups: string[] = [];
  for (let i = 0; i < raw.length; i += 4) {
    groups.push(raw.slice(i, i + 4));
  }
  return groups.join('-');
}

export async function decodeRecoveryKey(formatted: string): Promise<Uint8Array> {
  const clean = formatted.replace(/[-\s]/g, '').toUpperCase();
  const decoded = base32Decode(clean);
  if (decoded.length !== 33) throw new Error('Invalid recovery key length');
  const key = decoded.slice(0, 32);
  const digest = new Uint8Array(await getSubtle().digest('SHA-256', toArrayBuffer(key)));
  if (digest[0] !== decoded[32]) throw new Error('Recovery key checksum mismatch');
  return key;
}

async function aesGcmEncryptWithKey(key: CryptoKey, plaintext: Uint8Array, aad: Uint8Array): Promise<EncryptedPayload> {
  const nonce = randomBytes(12);
  const ct = new Uint8Array(
    await getSubtle().encrypt(
      { name: 'AES-GCM', iv: toArrayBuffer(nonce), additionalData: toArrayBuffer(aad) },
      key,
      toArrayBuffer(plaintext)
    )
  );
  return { nonceB64: toBase64(nonce), ciphertextB64: toBase64(ct) };
}

async function aesGcmEncrypt(keyBytes: Uint8Array, plaintext: Uint8Array, aad: Uint8Array): Promise<EncryptedPayload> {
  const key = await getSubtle().importKey('raw', toArrayBuffer(keyBytes), { name: 'AES-GCM' }, false, ['encrypt']);
  return aesGcmEncryptWithKey(key, plaintext, aad);
}

async function aesGcmDecryptWithKey(
  key: CryptoKey,
  nonceB64: string,
  ciphertextB64: string,
  aad: Uint8Array
): Promise<Uint8Array> {
  const nonce = fromBase64(nonceB64);
  const ct = fromBase64(ciphertextB64);
  const plain = await getSubtle().decrypt(
    { name: 'AES-GCM', iv: toArrayBuffer(nonce), additionalData: toArrayBuffer(aad) },
    key,
    toArrayBuffer(ct)
  );
  return new Uint8Array(plain);
}

async function aesGcmDecrypt(
  keyBytes: Uint8Array,
  nonceB64: string,
  ciphertextB64: string,
  aad: Uint8Array
): Promise<Uint8Array> {
  const key = await getSubtle().importKey('raw', toArrayBuffer(keyBytes), { name: 'AES-GCM' }, false, ['decrypt']);
  return aesGcmDecryptWithKey(key, nonceB64, ciphertextB64, aad);
}

async function deflateRaw(input: Uint8Array): Promise<Uint8Array> {
  const cs = new CompressionStream('deflate-raw');
  const writer = cs.writable.getWriter();
  await writer.write(toArrayBuffer(input));
  await writer.close();
  return new Uint8Array(await new Response(cs.readable).arrayBuffer());
}

async function inflateRaw(input: Uint8Array): Promise<Uint8Array> {
  const ds = new DecompressionStream('deflate-raw');
  const writer = ds.writable.getWriter();
  await writer.write(toArrayBuffer(input));
  await writer.close();
  return new Uint8Array(await new Response(ds.readable).arrayBuffer());
}

function base32Encode(bytes: Uint8Array): string {
  let out = '';
  let buffer = 0;
  let bitsLeft = 0;
  for (const b of bytes) {
    buffer = (buffer << 8) | b;
    bitsLeft += 8;
    while (bitsLeft >= 5) {
      out += BASE32_ALPHABET[(buffer >> (bitsLeft - 5)) & 0x1f];
      bitsLeft -= 5;
    }
  }
  if (bitsLeft > 0) {
    out += BASE32_ALPHABET[(buffer << (5 - bitsLeft)) & 0x1f];
  }
  return out;
}

function base32Decode(s: string): Uint8Array {
  const out: number[] = [];
  let buffer = 0;
  let bitsLeft = 0;
  for (let i = 0; i < s.length; i++) {
    const idx = BASE32_ALPHABET.indexOf(s[i]);
    if (idx < 0) throw new Error(`Invalid Base32 char: ${s[i]}`);
    buffer = (buffer << 5) | idx;
    bitsLeft += 5;
    if (bitsLeft >= 8) {
      out.push((buffer >> (bitsLeft - 8)) & 0xff);
      bitsLeft -= 8;
    }
  }
  return new Uint8Array(out);
}
