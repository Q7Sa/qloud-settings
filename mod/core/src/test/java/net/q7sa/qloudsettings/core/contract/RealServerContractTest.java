package net.q7sa.qloudsettings.core.contract;

import net.q7sa.qloudsettings.core.crypto.VaultCrypto;
import net.q7sa.qloudsettings.core.sync.QloudApiClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs the mod's real API client against the real server (server/test/contract-harness.ts).
 * Skipped unless QLOUD_REAL_API is set, e.g. QLOUD_REAL_API=http://127.0.0.1:3999.
 */
@EnabledIfSystemProperty(named = "qloud.realApi", matches = "https?://.+")
class RealServerContractTest {
    @Test
    void firstDevicePushAndPullRoundTripAgainstRealServer() throws Exception {
        QloudApiClient api = new QloudApiClient(QloudApiClient.createDefaultHttpClient(), System.getProperty("qloud.realApi"));
        byte[] vaultKey = VaultCrypto.generateVaultKey();
        KeyPair device = VaultCrypto.generateX25519KeyPair();
        String pub = Base64.getEncoder().encodeToString(VaultCrypto.exportRawPublicKey(device.getPublic()));

        String nonce = api.requestChallenge();
        QloudApiClient.AuthTokens auth = api.verifyChallenge(
                "0123456789abcdef0123456789abcdef", "ContractTest", nonce, "Contract PC", pub,
                VaultCrypto.recoveryVerifier(vaultKey));
        assertEquals("trusted", auth.trust());
        assertTrue(auth.accountIsNew());

        String profileId = "pvp";
        int dataVersion = 4903;
        String rootId = VaultCrypto.newSnapshotId();
        byte[] rootPlain = "{\"settings\":{\"fov\":\"0.5\"}}".getBytes(StandardCharsets.UTF_8);
        VaultCrypto.EncryptedPayload rootEnc = VaultCrypto.encryptItem(vaultKey, "profile:" + profileId,
                VaultCrypto.snapshotAad(profileId, rootId, null, dataVersion), rootPlain);
        QloudApiClient.PutSnapshotResult r1 = api.putSnapshot(auth.deviceToken(), profileId, rootId, null, "full",
                dataVersion, rootEnc.nonceB64(), rootEnc.ciphertextB64(), "PvP");
        assertFalse(r1.conflict());

        String childId = VaultCrypto.newSnapshotId();
        byte[] childPlain = "{\"settings\":{\"fov\":\"0.9\"}}".getBytes(StandardCharsets.UTF_8);
        VaultCrypto.EncryptedPayload childEnc = VaultCrypto.encryptItem(vaultKey, "profile:" + profileId,
                VaultCrypto.snapshotAad(profileId, childId, rootId, dataVersion), childPlain);
        assertFalse(api.putSnapshot(auth.deviceToken(), profileId, childId, rootId, "full",
                dataVersion, childEnc.nonceB64(), childEnc.ciphertextB64(), "PvP").conflict());

        // Stale base -> conflict with the real head reported back.
        QloudApiClient.PutSnapshotResult stale = api.putSnapshot(auth.deviceToken(), profileId, VaultCrypto.newSnapshotId(),
                rootId, "full", dataVersion, childEnc.nonceB64(), childEnc.ciphertextB64(), "PvP");
        assertTrue(stale.conflict());
        assertEquals(childId, stale.currentHeadSnapshotId());

        QloudApiClient.SnapshotPayload pulled = api.getSnapshot(auth.deviceToken(), profileId, childId);
        byte[] decrypted = VaultCrypto.decryptItem(vaultKey, "profile:" + profileId,
                VaultCrypto.snapshotAad(profileId, childId, pulled.meta().baseSnapshotId(), pulled.meta().dataVersion()),
                new VaultCrypto.EncryptedPayload(pulled.nonceB64(), pulled.ciphertextB64()));
        assertArrayEquals(childPlain, decrypted);

        QloudApiClient.RefreshTokens rotated = api.refreshTokens(auth.refreshToken());
        assertFalse(rotated.refreshToken().equals(auth.refreshToken()));
    }
}
