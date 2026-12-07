package net.q7sa.qloudsettings.core.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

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

    @Test
    void sharesUuidIdentityAcrossInstancesMigratesLegacyAndLocksConcurrentRefresh() throws Exception {
        String uuidA = "01234567-89ab-cdef-0123-456789abcdef";
        String uuidB = "fedcba98-7654-3210-fedc-ba9876543210";

        SecretStore storeA1 = SecretStore.forAccount(uuidA);
        SecretStore storeA2 = SecretStore.forAccount("0123456789abcdef0123456789abcdef");
        SecretStore storeB = SecretStore.forAccount(uuidB);
        assertEquals(storeA1.secretFile(), storeA2.secretFile());
        assertNotEquals(storeA1.secretFile(), storeB.secretFile());

        // Migrate legacy path-hash secrets into account-keyed file
        Path legacyFile = tempDir.resolve("private/secrets-0123456789abcdef.json");
        Path accountFile = tempDir.resolve("private/secrets-0123456789abcdef0123456789abcdef.json");
        SecretStore legacyStore = new SecretStore(legacyFile);
        SecretStore accountStore = new SecretStore(accountFile);
        legacyStore.save(new DeviceSecrets("vk", "priv", "pub", "tok-0", "ref-0")
                .withIdentity("dev_1", "Desktop", "0123456789abcdef0123456789abcdef", "Steve", "trusted"));

        assertTrue(accountStore.migrateFromLegacyStore(legacyStore));
        assertFalse(Files.exists(legacyFile));
        DeviceSecrets loaded = accountStore.load();
        assertTrue(loaded.isTrusted());
        assertEquals("dev_1", loaded.deviceId());

        // Concurrent refresh with stale access token "tok-0": refresher must execute only ONCE!
        AtomicInteger refreshCalls = new AtomicInteger();
        var pool = Executors.newFixedThreadPool(4);
        try {
            List<Callable<DeviceSecrets>> tasks = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                tasks.add(() -> accountStore.refreshTokensLocked("tok-0", oldRef -> {
                    int n = refreshCalls.incrementAndGet();
                    return new SecretStore.TokenPair("tok-" + n, "ref-" + n);
                }));
            }
            List<Future<DeviceSecrets>> futures = pool.invokeAll(tasks);
            for (Future<DeviceSecrets> f : futures) {
                assertEquals("tok-1", f.get().deviceToken());
                assertEquals("ref-1", f.get().refreshToken());
            }
            assertEquals(1, refreshCalls.get());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void updateLockedPreservesConcurrentlyRotatedTokens() throws Exception {
        Path secretFile = tempDir.resolve("private/secrets-concurrent.json");
        SecretStore store = new SecretStore(secretFile);
        store.save(new DeviceSecrets(null, "priv", "pub", "tok-old", "ref-old")
                .withIdentity("dev_1", "PC-A", "uuid1", "Steve", "pending"));

        CountDownLatch refreshStarted = new CountDownLatch(1);
        CountDownLatch allowRefreshFinish = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            Future<DeviceSecrets> refreshFuture = pool.submit(() -> store.refreshTokensLocked("tok-old", oldRef -> {
                refreshStarted.countDown();
                assertTrue(allowRefreshFinish.await(5, TimeUnit.SECONDS));
                return new SecretStore.TokenPair("tok-rotated", "ref-rotated");
            }));

            assertTrue(refreshStarted.await(5, TimeUnit.SECONDS));

            // Concurrent caller trying to set vaultKey + trusted status while refresh is in flight
            Future<DeviceSecrets> updateFuture = pool.submit(() -> store.updateLocked(latest ->
                    latest.withVaultKey("vault-new")
                            .withIdentity(latest.deviceId(), latest.deviceName(), latest.accountUuid(), latest.accountName(), "trusted")));

            allowRefreshFinish.countDown();
            DeviceSecrets afterRefresh = refreshFuture.get(5, TimeUnit.SECONDS);
            DeviceSecrets afterUpdate = updateFuture.get(5, TimeUnit.SECONDS);

            assertEquals("tok-rotated", afterRefresh.deviceToken());
            DeviceSecrets persisted = store.load();
            assertEquals("vault-new", persisted.vaultKeyBase64());
            assertEquals("trusted", persisted.deviceTrust());
            assertEquals("tok-rotated", persisted.deviceToken());
            assertEquals("ref-rotated", persisted.refreshToken());
            assertEquals(persisted, afterUpdate);
        } finally {
            pool.shutdownNow();
        }
    }
}
