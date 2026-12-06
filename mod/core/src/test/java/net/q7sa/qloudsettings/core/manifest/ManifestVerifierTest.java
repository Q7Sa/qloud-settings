package net.q7sa.qloudsettings.core.manifest;

import net.q7sa.qloudsettings.core.crypto.VaultCrypto;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.time.Instant;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ManifestVerifierTest {
    @Test
    void defaultVerifierFailsClosedWhenNoRealKeysAreConfigured() {
        assertFalse(ManifestVerifier.hasConfiguredKeys());
        assertThrows(IllegalStateException.class, ManifestVerifier::defaultVerifier);
    }

    @Test
    void verifiesValidManifestAndRejectsTamperingRollbackAndExpiry() {
        KeyPair primary = VaultCrypto.generateEd25519KeyPair();
        KeyPair backup = VaultCrypto.generateEd25519KeyPair();
        ManifestVerifier verifier = new ManifestVerifier(List.of(primary.getPublic(), backup.getPublic()));

        String json = """
                {
                  "schema": 1,
                  "serial": 42,
                  "issued": "2026-12-06T00:00:00Z",
                  "expires": "2027-03-06T00:00:00Z",
                  "api": ["https://qloud-api.q7sa.net"],
                  "web": "https://qloud.q7sa.net",
                  "status": "ok"
                }
                """;
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        String sigB64 = Base64.getEncoder().encodeToString(VaultCrypto.signEd25519(backup.getPrivate(), bytes));

        Instant now = Instant.parse("2026-12-10T00:00:00Z");
        ManifestVerifier.VerifiedManifest verified = verifier.verify(bytes, sigB64, 41L, now);
        assertEquals(42L, verified.manifest().serial());
        assertEquals("https://qloud-api.q7sa.net", verified.manifest().api().get(0));

        // Rollback rejected
        assertThrows(SecurityException.class, () -> verifier.verify(bytes, sigB64, 43L, now));

        // Expired rejected
        Instant afterExpiry = Instant.parse("2027-04-01T00:00:00Z");
        assertThrows(SecurityException.class, () -> verifier.verify(bytes, sigB64, 42L, afterExpiry));

        // Tampered payload rejected
        byte[] tampered = json.replace("qloud-api.q7sa.net", "evil.example.com").getBytes(StandardCharsets.UTF_8);
        assertThrows(SecurityException.class, () -> verifier.verify(tampered, sigB64, 42L, now));
    }

    @Test
    void parseEd25519PublicKeyAcceptsRaw32AndSpki44AndRejectsMalformedKeys() {
        KeyPair kp = VaultCrypto.generateEd25519KeyPair();
        byte[] spki = kp.getPublic().getEncoded();
        assertEquals(44, spki.length);
        byte[] raw = java.util.Arrays.copyOfRange(spki, 12, 44);

        assertEquals(kp.getPublic(), ManifestVerifier.parseEd25519PublicKey(Base64.getEncoder().encodeToString(spki)));
        assertEquals(kp.getPublic(), ManifestVerifier.parseEd25519PublicKey(Base64.getEncoder().encodeToString(raw)));

        // Truncated (31 bytes)
        assertThrows(IllegalArgumentException.class, () ->
                ManifestVerifier.parseEd25519PublicKey(Base64.getEncoder().encodeToString(new byte[31])));
        // Wrong length (48 bytes)
        assertThrows(IllegalArgumentException.class, () ->
                ManifestVerifier.parseEd25519PublicKey(Base64.getEncoder().encodeToString(new byte[48])));
        // Wrong SPKI OID (e.g. X25519 2b 6e instead of Ed25519 2b 65)
        byte[] x25519Like = spki.clone();
        x25519Like[7] = 0x6e;
        assertThrows(IllegalArgumentException.class, () ->
                ManifestVerifier.parseEd25519PublicKey(Base64.getEncoder().encodeToString(x25519Like)));
    }
}
