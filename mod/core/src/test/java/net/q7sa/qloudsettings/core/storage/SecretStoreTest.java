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
            AclFileAttributeView dirAcl = Files.getFileAttributeView(secretFile.getParent(), AclFileAttributeView.class);
            assertNotNull(dirAcl);
            assertEquals(1, dirAcl.getAcl().size());
            assertEquals(dirAcl.getOwner(), dirAcl.getAcl().get(0).principal());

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

    @Test
    void listsAndCleansStaleSiblingSecretFilesWithoutTouchingActiveFile() throws IOException {
        Path activeFile = tempDir.resolve("private/secrets-active11111111.json");
        Path stale1 = tempDir.resolve("private/secrets-deadbeef00000001.json");
        Path stale2 = tempDir.resolve("private/secrets-deadbeef00000002.json");
        Path unrelated = tempDir.resolve("private/notes.txt");

        SecretStore active = new SecretStore(activeFile);
        active.save(new DeviceSecrets("vk", "priv", "pub", "tok", "ref"));
        new SecretStore(stale1).save(new DeviceSecrets("vk1", "priv1", "pub1", "tok1", "ref1"));
        new SecretStore(stale2).save(new DeviceSecrets("vk2", "priv2", "pub2", "tok2", "ref2"));
        Files.writeString(unrelated, "keep me");

        assertEquals(2, active.listOtherSecretFiles().size());
        assertEquals(2, active.cleanOtherSecretFiles());
        assertEquals(0, active.listOtherSecretFiles().size());
        assertTrue(Files.exists(activeFile));
        assertTrue(Files.exists(unrelated));
        assertFalse(Files.exists(stale1));
        assertFalse(Files.exists(stale2));
    }
}
