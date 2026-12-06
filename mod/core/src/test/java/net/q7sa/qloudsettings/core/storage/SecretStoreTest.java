package net.q7sa.qloudsettings.core.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SecretStoreTest {
    @TempDir
    Path tempDir;

    @Test
    void forGameDirResolvesOutsideGameAndConfigDirsAndSeparatesInstances() {
        Path gameA = tempDir.resolve("instances/26.2-A/.minecraft");
        Path gameB = tempDir.resolve("instances/26.2-B/.minecraft");

        SecretStore storeA = SecretStore.forGameDir(gameA);
        SecretStore storeB = SecretStore.forGameDir(gameB);

        assertFalse(storeA.secretFile().toAbsolutePath().startsWith(gameA.toAbsolutePath()));
        assertFalse(storeA.secretFile().toString().replace('\\', '/').contains("/config/"));
        assertNotEquals(storeA.secretFile(), storeB.secretFile());
    }

    @Test
    void savesLoadsWithRestrictedPermissionsAndMigratesLegacyClientJson() throws IOException {
        Path secretFile = tempDir.resolve("private/secrets.json");
        SecretStore store = new SecretStore(secretFile);

        DeviceSecrets initial = new DeviceSecrets("vault-b64", "priv-b64", "pub-b64", "tok-1", "ref-1");
        store.save(initial);
        assertEquals(initial, store.load());

        PosixFileAttributeView posix = Files.getFileAttributeView(secretFile, PosixFileAttributeView.class);
        if (posix != null) {
            assertEquals(
                    Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
                    posix.readAttributes().permissions()
            );
        } else {
            AclFileAttributeView acl = Files.getFileAttributeView(secretFile, AclFileAttributeView.class);
            assertNotNull(acl);
            assertEquals(1, acl.getAcl().size());
            assertEquals(acl.getOwner(), acl.getAcl().get(0).principal());
        }

        // Legacy client.json migration test
        Path gameDir = tempDir.resolve("legacy-game");
        Path legacyConfig = gameDir.resolve("config/qloudsettings/client.json");
        Files.createDirectories(legacyConfig.getParent());
        Files.writeString(legacyConfig, """
                {
                  "firstLaunchCompleted": true,
                  "cloudLinked": true,
                  "deviceId": "dev_1",
                  "vaultKeyBase64": "legacy-vault",
                  "deviceX25519PrivateBase64": "legacy-priv",
                  "deviceX25519PublicBase64": "legacy-pub",
                  "deviceToken": "legacy-tok",
                  "refreshToken": "legacy-ref"
                }
                """);

        SecretStore migratedStore = new SecretStore(tempDir.resolve("private/migrated.json"));
        ClientConfig loaded = ClientConfigStore.forGameDir(gameDir).loadAndMigrateSecrets(migratedStore);
        assertTrue(loaded.isTrusted());
        assertEquals("legacy-vault", migratedStore.load().vaultKeyBase64());
        assertEquals("legacy-ref", migratedStore.load().refreshToken());

        String rewritten = Files.readString(legacyConfig);
        assertFalse(rewritten.contains("legacy-vault"));
        assertFalse(rewritten.contains("legacy-priv"));
        assertFalse(rewritten.contains("legacy-ref"));
        assertFalse(rewritten.contains("vaultKeyBase64"));
    }
}
