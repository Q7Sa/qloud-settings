package net.q7sa.qloudsettings.core.crypto;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.NamedParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.Locale;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * Pure JDK-17 end-to-end vault cryptography:
 * X25519 key agreement, Ed25519 signatures, HKDF-SHA256 key derivation,
 * raw DEFLATE compression before AES-256-GCM encryption, and Base32 recovery keys.
 */
public final class VaultCrypto {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int KEY_BYTES = 32;

    // 12-byte ASN.1 SubjectPublicKeyInfo prefixes for raw 32-byte keys (interoperable with WebCrypto raw export)
    private static final byte[] X25519_SPKI_PREFIX = {
            0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x6e, 0x03, 0x21, 0x00
    };
    private static final byte[] ED25519_SPKI_PREFIX = {
            0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00
    };
    private static final char[] BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".toCharArray();

    private VaultCrypto() {
    }

    public record EncryptedPayload(String nonceB64, String ciphertextB64) {
    }

    public record WrappedVaultKey(String ephemeralPubB64, String nonceB64, String ciphertextB64) {
    }

    public static byte[] generateVaultKey() {
        byte[] key = new byte[KEY_BYTES];
        RANDOM.nextBytes(key);
        return key;
    }

    public static KeyPair generateX25519KeyPair() {
        try {
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("XDH");
            kpg.initialize(NamedParameterSpec.X25519, RANDOM);
            return kpg.generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("X25519 unavailable in JDK", e);
        }
    }

    public static KeyPair generateEd25519KeyPair() {
        try {
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("Ed25519");
            kpg.initialize(NamedParameterSpec.ED25519, RANDOM);
            return kpg.generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Ed25519 unavailable in JDK", e);
        }
    }

    public static byte[] exportRawPublicKey(PublicKey key) {
        byte[] encoded = key.getEncoded();
        if (encoded.length < KEY_BYTES) {
            throw new IllegalArgumentException("Unexpected public key length: " + encoded.length);
        }
        return Arrays.copyOfRange(encoded, encoded.length - KEY_BYTES, encoded.length);
    }

    public static PublicKey importRawX25519PublicKey(byte[] raw32) {
        if (raw32.length != KEY_BYTES) {
            throw new IllegalArgumentException("Expected 32-byte X25519 public key");
        }
        try {
            byte[] spki = new byte[X25519_SPKI_PREFIX.length + KEY_BYTES];
            System.arraycopy(X25519_SPKI_PREFIX, 0, spki, 0, X25519_SPKI_PREFIX.length);
            System.arraycopy(raw32, 0, spki, X25519_SPKI_PREFIX.length, KEY_BYTES);
            return KeyFactory.getInstance("XDH").generatePublic(new X509EncodedKeySpec(spki));
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("Invalid X25519 public key", e);
        }
    }

    public static PrivateKey importPkcs8X25519PrivateKey(byte[] pkcs8) {
        try {
            return KeyFactory.getInstance("XDH").generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("Invalid X25519 private key", e);
        }
    }

    public static PublicKey importRawEd25519PublicKey(byte[] raw32) {
        if (raw32.length != KEY_BYTES) {
            throw new IllegalArgumentException("Expected 32-byte Ed25519 public key");
        }
        try {
            byte[] spki = new byte[ED25519_SPKI_PREFIX.length + KEY_BYTES];
            System.arraycopy(ED25519_SPKI_PREFIX, 0, spki, 0, ED25519_SPKI_PREFIX.length);
            System.arraycopy(raw32, 0, spki, ED25519_SPKI_PREFIX.length, KEY_BYTES);
            return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(spki));
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("Invalid Ed25519 public key", e);
        }
    }

    public static PrivateKey importPkcs8Ed25519PrivateKey(byte[] pkcs8) {
        try {
            return KeyFactory.getInstance("Ed25519").generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("Invalid Ed25519 private key", e);
        }
    }

    public static byte[] signEd25519(PrivateKey privateKey, byte[] message) {
        try {
            Signature sig = Signature.getInstance("Ed25519");
            sig.initSign(privateKey, RANDOM);
            sig.update(message);
            return sig.sign();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Ed25519 signing failed", e);
        }
    }

    public static boolean verifyEd25519(PublicKey publicKey, byte[] message, byte[] signature) {
        try {
            Signature sig = Signature.getInstance("Ed25519");
            sig.initVerify(publicKey);
            sig.update(message);
            return sig.verify(signature);
        } catch (GeneralSecurityException e) {
            return false;
        }
    }

    public static WrappedVaultKey wrapVaultKey(byte[] vaultKey, byte[] recipientRawX25519Pub) {
        KeyPair ephemeral = generateX25519KeyPair();
        PublicKey recipient = importRawX25519PublicKey(recipientRawX25519Pub);
        byte[] shared = ecdh(ephemeral.getPrivate(), recipient);
        byte[] wrapKey = HkdfSha256.deriveKey(
                shared,
                null,
                "qloud:wrap:v1".getBytes(StandardCharsets.UTF_8),
                KEY_BYTES
        );
        byte[] ephemeralRawPub = exportRawPublicKey(ephemeral.getPublic());
        EncryptedPayload sealed = aesGcmEncrypt(wrapKey, vaultKey, ephemeralRawPub);
        Arrays.fill(shared, (byte) 0);
        Arrays.fill(wrapKey, (byte) 0);
        return new WrappedVaultKey(
                Base64.getEncoder().encodeToString(ephemeralRawPub),
                sealed.nonceB64(),
                sealed.ciphertextB64()
        );
    }

    public static byte[] unwrapVaultKey(WrappedVaultKey wrapped, PrivateKey recipientPriv) {
        byte[] ephemeralRawPub = Base64.getDecoder().decode(wrapped.ephemeralPubB64());
        PublicKey ephemeralPub = importRawX25519PublicKey(ephemeralRawPub);
        byte[] shared = ecdh(recipientPriv, ephemeralPub);
        byte[] wrapKey = HkdfSha256.deriveKey(
                shared,
                null,
                "qloud:wrap:v1".getBytes(StandardCharsets.UTF_8),
                KEY_BYTES
        );
        byte[] result = aesGcmDecrypt(
                wrapKey,
                wrapped.nonceB64(),
                wrapped.ciphertextB64(),
                ephemeralRawPub
        );
        Arrays.fill(shared, (byte) 0);
        Arrays.fill(wrapKey, (byte) 0);
        return result;
    }

    public static EncryptedPayload encryptItem(byte[] vaultKey, String context, String aad, byte[] plaintext) {
        byte[] compressed = deflateRaw(plaintext);
        byte[] itemKey = HkdfSha256.deriveKey(
                vaultKey,
                null,
                ("qloud:item:" + context).getBytes(StandardCharsets.UTF_8),
                KEY_BYTES
        );
        byte[] aadBytes = aad == null ? new byte[0] : aad.getBytes(StandardCharsets.UTF_8);
        EncryptedPayload encrypted = aesGcmEncrypt(itemKey, compressed, aadBytes);
        Arrays.fill(itemKey, (byte) 0);
        return encrypted;
    }

    public static byte[] decryptItem(byte[] vaultKey, String context, String aad, EncryptedPayload payload) {
        byte[] itemKey = HkdfSha256.deriveKey(
                vaultKey,
                null,
                ("qloud:item:" + context).getBytes(StandardCharsets.UTF_8),
                KEY_BYTES
        );
        byte[] aadBytes = aad == null ? new byte[0] : aad.getBytes(StandardCharsets.UTF_8);
        byte[] compressed = aesGcmDecrypt(itemKey, payload.nonceB64(), payload.ciphertextB64(), aadBytes);
        Arrays.fill(itemKey, (byte) 0);
        return inflateRaw(compressed);
    }

    public static String contentHash(byte[] vaultKey, byte[] plaintext) {
        byte[] hashKey = HkdfSha256.deriveKey(
                vaultKey,
                null,
                "qloud:hash:v1".getBytes(StandardCharsets.UTF_8),
                KEY_BYTES
        );
        byte[] mac = HkdfSha256.hmac(hashKey, plaintext);
        Arrays.fill(hashKey, (byte) 0);
        return toHex(mac);
    }

    /**
     * Recovery verifier (API contract §4): Base64(HKDF-SHA256(vaultKey, none, "qloud:recovery-verifier:v1", 32)).
     */
    public static String recoveryVerifier(byte[] vaultKey) {
        if (vaultKey == null || vaultKey.length != KEY_BYTES) {
            throw new IllegalArgumentException("Expected 32-byte vault key");
        }
        byte[] verifier = HkdfSha256.deriveKey(
                vaultKey,
                null,
                "qloud:recovery-verifier:v1".getBytes(StandardCharsets.UTF_8),
                KEY_BYTES
        );
        return Base64.getEncoder().encodeToString(verifier);
    }

    /**
     * Client-generated snapshot id (API contract §3): {@code snap_} + 32 random lowercase hex chars.
     */
    public static String newSnapshotId() {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        return "snap_" + toHex(bytes);
    }

    /**
     * Canonical snapshot AAD (API contract §3):
     * {@code qloud:v1:<profileId>:<snapshotId>:<baseSnapshotId or "root">:<dataVersion>}.
     */
    public static String snapshotAad(String profileId, String snapshotId, String baseSnapshotId, int dataVersion) {
        return "qloud:v1:"
                + profileId
                + ":" + snapshotId
                + ":" + (baseSnapshotId == null || baseSnapshotId.isBlank() ? "root" : baseSnapshotId)
                + ":" + dataVersion;
    }

    public static String keyFingerprint(byte[] rawPublicKey) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(rawPublicKey);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8; i++) {
                if (i > 0 && i % 2 == 0) {
                    sb.append(':');
                }
                sb.append(String.format("%02X", digest[i]));
            }
            return sb.toString();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /**
     * Encodes a 32-byte vault key plus a 1-byte SHA-256 checksum into grouped Base32 (e.g. ABCD-EFGH-...).
     */
    public static String encodeRecoveryKey(byte[] vaultKey) {
        if (vaultKey.length != KEY_BYTES) {
            throw new IllegalArgumentException("Expected 32-byte vault key");
        }
        byte[] withCheck = new byte[KEY_BYTES + 1];
        System.arraycopy(vaultKey, 0, withCheck, 0, KEY_BYTES);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(vaultKey);
            withCheck[KEY_BYTES] = digest[0];
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
        String raw = base32Encode(withCheck);
        StringBuilder grouped = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            if (i > 0 && i % 4 == 0) {
                grouped.append('-');
            }
            grouped.append(raw.charAt(i));
        }
        return grouped.toString();
    }

    public static byte[] decodeRecoveryKey(String formatted) {
        String clean = formatted.replace("-", "").replace(" ", "").toUpperCase(Locale.ROOT);
        byte[] decoded = base32Decode(clean);
        if (decoded.length != KEY_BYTES + 1) {
            throw new IllegalArgumentException("Invalid recovery key length");
        }
        byte[] key = Arrays.copyOfRange(decoded, 0, KEY_BYTES);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(key);
            if (digest[0] != decoded[KEY_BYTES]) {
                throw new IllegalArgumentException("Recovery key checksum mismatch");
            }
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
        return key;
    }

    private static byte[] ecdh(PrivateKey priv, PublicKey pub) {
        try {
            KeyAgreement ka = KeyAgreement.getInstance("XDH");
            ka.init(priv);
            ka.doPhase(pub, true);
            return ka.generateSecret();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("X25519 key agreement failed", e);
        }
    }

    private static EncryptedPayload aesGcmEncrypt(byte[] key, byte[] plaintext, byte[] aad) {
        byte[] nonce = new byte[NONCE_BYTES];
        RANDOM.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BITS, nonce));
            if (aad != null && aad.length > 0) {
                cipher.updateAAD(aad);
            }
            byte[] ct = cipher.doFinal(plaintext);
            return new EncryptedPayload(
                    Base64.getEncoder().encodeToString(nonce),
                    Base64.getEncoder().encodeToString(ct)
            );
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("AES-GCM encryption failed", e);
        }
    }

    private static byte[] aesGcmDecrypt(byte[] key, String nonceB64, String ciphertextB64, byte[] aad) {
        byte[] nonce = Base64.getDecoder().decode(nonceB64);
        byte[] ct = Base64.getDecoder().decode(ciphertextB64);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BITS, nonce));
            if (aad != null && aad.length > 0) {
                cipher.updateAAD(aad);
            }
            return cipher.doFinal(ct);
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("Decryption or authentication failed", e);
        }
    }

    private static byte[] deflateRaw(byte[] data) {
        Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
        deflater.setInput(data);
        deflater.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream(data.length);
        byte[] buf = new byte[4096];
        while (!deflater.finished()) {
            int n = deflater.deflate(buf);
            out.write(buf, 0, n);
        }
        deflater.end();
        return out.toByteArray();
    }

    private static byte[] inflateRaw(byte[] compressed) {
        Inflater inflater = new Inflater(true);
        inflater.setInput(compressed);
        ByteArrayOutputStream out = new ByteArrayOutputStream(compressed.length * 2);
        byte[] buf = new byte[4096];
        try {
            while (!inflater.finished()) {
                int n = inflater.inflate(buf);
                if (n == 0 && inflater.needsInput()) {
                    break;
                }
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } catch (DataFormatException e) {
            throw new IllegalArgumentException("Corrupt compressed payload", e);
        } finally {
            inflater.end();
        }
    }

    private static String base32Encode(byte[] bytes) {
        StringBuilder sb = new StringBuilder((bytes.length * 8 + 4) / 5);
        int buffer = 0;
        int bitsLeft = 0;
        for (byte b : bytes) {
            buffer = (buffer << 8) | (b & 0xFF);
            bitsLeft += 8;
            while (bitsLeft >= 5) {
                sb.append(BASE32_ALPHABET[(buffer >> (bitsLeft - 5)) & 0x1F]);
                bitsLeft -= 5;
            }
        }
        if (bitsLeft > 0) {
            sb.append(BASE32_ALPHABET[(buffer << (5 - bitsLeft)) & 0x1F]);
        }
        return sb.toString();
    }

    private static byte[] base32Decode(String s) {
        ByteArrayOutputStream out = new ByteArrayOutputStream((s.length() * 5) / 8);
        int buffer = 0;
        int bitsLeft = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int val;
            if (c >= 'A' && c <= 'Z') {
                val = c - 'A';
            } else if (c >= '2' && c <= '7') {
                val = 26 + (c - '2');
            } else {
                throw new IllegalArgumentException("Invalid Base32 character: '" + c + "'");
            }
            buffer = (buffer << 5) | val;
            bitsLeft += 5;
            if (bitsLeft >= 8) {
                out.write((buffer >> (bitsLeft - 8)) & 0xFF);
                bitsLeft -= 8;
            }
        }
        return out.toByteArray();
    }

    public static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }
}
