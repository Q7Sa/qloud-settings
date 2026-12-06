package net.q7sa.qloudsettings.core.crypto;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;

import static org.junit.jupiter.api.Assertions.*;

class VaultCryptoTest {
    @Test
    void encryptsAndDecryptsItemWithCompressionAndAadBinding() {
        byte[] vaultKey = VaultCrypto.generateVaultKey();
        byte[] plaintext = ("fov:0.25\nautoJump:false\n".repeat(20)).getBytes(StandardCharsets.UTF_8);

        VaultCrypto.EncryptedPayload sealed = VaultCrypto.encryptItem(vaultKey, "profile:pvp", "pvp:snap-1:4850", plaintext);
        byte[] decrypted = VaultCrypto.decryptItem(vaultKey, "profile:pvp", "pvp:snap-1:4850", sealed);
        assertArrayEquals(plaintext, decrypted);

        assertThrows(IllegalArgumentException.class, () ->
                VaultCrypto.decryptItem(vaultKey, "profile:pvp", "pvp:snap-2:4850", sealed));
        assertThrows(IllegalArgumentException.class, () ->
                VaultCrypto.decryptItem(vaultKey, "profile:other", "pvp:snap-1:4850", sealed));
    }

    @Test
    void wrapsAndUnwrapsVaultKeyUsingX25519() {
        byte[] vaultKey = VaultCrypto.generateVaultKey();
        KeyPair newDevice = VaultCrypto.generateX25519KeyPair();
        byte[] rawPub = VaultCrypto.exportRawPublicKey(newDevice.getPublic());

        VaultCrypto.WrappedVaultKey wrapped = VaultCrypto.wrapVaultKey(vaultKey, rawPub);
        byte[] unwrapped = VaultCrypto.unwrapVaultKey(wrapped, newDevice.getPrivate());
        assertArrayEquals(vaultKey, unwrapped);

        KeyPair wrongDevice = VaultCrypto.generateX25519KeyPair();
        assertThrows(IllegalArgumentException.class, () ->
                VaultCrypto.unwrapVaultKey(wrapped, wrongDevice.getPrivate()));
    }

    @Test
    void recoveryKeyRoundTripsAndDetectsTypos() {
        // Fixed key: the checksum is only 8 bits, so a random key + typo would collide 1 time in 256.
        byte[] vaultKey = new byte[32];
        for (int i = 0; i < 32; i++) {
            vaultKey[i] = (byte) i;
        }
        String formatted = VaultCrypto.encodeRecoveryKey(vaultKey);
        assertTrue(formatted.contains("-"));
        assertArrayEquals(vaultKey, VaultCrypto.decodeRecoveryKey(formatted));

        char replacement = formatted.charAt(0) == 'A' ? 'B' : 'A';
        String corrupted = replacement + formatted.substring(1);
        assertThrows(IllegalArgumentException.class, () -> VaultCrypto.decodeRecoveryKey(corrupted));
    }

    @Test
    void keyedContentHashIsDeterministicAndKeyed() {
        byte[] k1 = VaultCrypto.generateVaultKey();
        byte[] k2 = VaultCrypto.generateVaultKey();
        byte[] data = "fov:0.0\n".getBytes(StandardCharsets.UTF_8);

        String h1 = VaultCrypto.contentHash(k1, data);
        assertEquals(h1, VaultCrypto.contentHash(k1, data));
        assertNotEquals(h1, VaultCrypto.contentHash(k2, data));
        assertEquals(64, h1.length());
    }

    @Test
    void recoveryVerifierSnapshotIdAndAadMatchContract() {
        byte[] k = VaultCrypto.generateVaultKey();
        String v1 = VaultCrypto.recoveryVerifier(k);
        assertEquals(v1, VaultCrypto.recoveryVerifier(k));
        assertEquals(44, v1.length());
        assertTrue(v1.endsWith("="));

        String snapId = VaultCrypto.newSnapshotId();
        assertTrue(snapId.matches("^snap_[0-9a-f]{32}$"));

        assertEquals(
                "qloud:v1:pvp:" + snapId + ":root:4820",
                VaultCrypto.snapshotAad("pvp", snapId, null, 4820)
        );
        assertEquals(
                "qloud:v1:pvp:" + snapId + ":snap_0000:4820",
                VaultCrypto.snapshotAad("pvp", snapId, "snap_0000", 4820)
        );
    }
}
