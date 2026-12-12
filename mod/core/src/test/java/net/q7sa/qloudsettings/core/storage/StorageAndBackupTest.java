package net.q7sa.qloudsettings.core.storage;

import net.q7sa.qloudsettings.core.registry.SettingScope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class StorageAndBackupTest {
    @TempDir
    Path tempDir;

    @Test
    void atomicWriteReplacesTargetWithoutLeavingTempFiles() throws IOException {
        Path target = tempDir.resolve("nested/options.txt");
        AtomicFileWriter.writeString(target, "fov:0.0\n");
        AtomicFileWriter.writeString(target, "fov:0.5\n");

        assertEquals("fov:0.5\n", Files.readString(target));
        try (var stream = Files.list(target.getParent())) {
            List<Path> files = stream.toList();
            assertEquals(1, files.size());
            assertEquals("options.txt", files.get(0).getFileName().toString());
        }
    }

    @Test
    void pathSafetyRejectsTraversalExecutablesAndOversizedFiles() throws IOException {
        assertThrows(IllegalArgumentException.class, () -> PathSafety.resolveSafeRelative(tempDir, "../evil.txt"));
        assertThrows(IllegalArgumentException.class, () -> PathSafety.resolveSafeRelative(tempDir, "config/../../etc/passwd"));
        assertThrows(IllegalArgumentException.class, () -> PathSafety.resolveSafeRelative(tempDir, "/abs/path.json"));
        assertThrows(IllegalArgumentException.class, () -> PathSafety.resolveSafeRelative(tempDir, "kubejs/client_scripts/a.js"));
        assertThrows(IllegalArgumentException.class, () -> PathSafety.resolveSafeRelative(tempDir, "config/plugin.jar"));
        assertThrows(IllegalArgumentException.class, () -> PathSafety.validatePayloadSize(new byte[PathSafety.MAX_SYNCED_FILE_BYTES + 1]));

        Path ok = PathSafety.resolveSafeRelative(tempDir, "config/sodium-options.json");
        assertTrue(ok.startsWith(tempDir.toRealPath()));
    }

    @Test
    void backupStoreRotatesAtTenAndProfileStorePersistsSnapshots() throws IOException, InterruptedException {
        LocalBackupStore backups = LocalBackupStore.forGameDir(tempDir);
        for (int i = 0; i < 13; i++) {
            backups.createBackup("save-" + i, "fov:0." + i + "\n", Map.of());
            Thread.sleep(2);
        }
        List<LocalBackupStore.BackupEntry> list = backups.listBackups();
        assertEquals(LocalBackupStore.MAX_BACKUPS, list.size());
        assertEquals("save-12", list.get(0).reason());

        LocalProfileStore profiles = LocalProfileStore.forGameDir(tempDir);
        LocalProfile saved = profiles.saveSnapshot(
                null,
                "PvP Arena",
                "Low particles & high FOV",
                4850,
                Map.of("fov", "0.35", "autoJump", "false"),
                Map.of("guiScale", SettingScope.PER_DEVICE),
                Map.of("config/sodium-options.json", "{}"),
                Map.of("sodium", "0.6.0"),
                "Initial capture"
        );
        LocalProfile reloaded = profiles.getProfile(saved.id()).orElseThrow();
        assertEquals("PvP Arena", reloaded.name());
        assertEquals("0.35", reloaded.settings().get("fov"));
        assertEquals(SettingScope.PER_DEVICE, reloaded.scopeOverrides().get("guiScale"));
        assertEquals(1, reloaded.history().size());
    }

    @Test
    void sanitizesCapsAndMigratesLegacyProfileIdsToServerPattern() throws IOException {
        assertEquals("pvp-pack-v1-2", LocalProfileStore.sanitizeId("PvP.Pack.v1.2"));
        assertEquals("profile", LocalProfileStore.sanitizeId(".."));

        String longSlug = LocalProfileStore.slugify("A".repeat(90) + " Super Long Modpack Profile Name");
        assertTrue(longSlug.matches("^[a-z0-9_-]{1,64}$"));
        assertEquals(64, longSlug.length());

        LocalProfileStore store = LocalProfileStore.forGameDir(tempDir);
        Path dir = tempDir.resolve("config/qloudsettings/profiles");
        String legacyJson = """
                {
                  "id": "My.Legacy.Pack",
                  "name": "My Legacy Pack",
                  "description": "Old format",
                  "createdAt": "2026-12-06T10:00:00Z",
                  "updatedAt": "2026-12-06T10:00:00Z",
                  "dataVersion": 4850,
                  "settings": { "fov": "0.2" },
                  "scopeOverrides": {},
                  "modConfigs": {},
                  "modVersions": {},
                  "history": []
                }
                """;
        Path legacyFile = dir.resolve("My.Legacy.Pack.json");
        AtomicFileWriter.writeString(legacyFile, legacyJson);

        List<LocalProfile> listed = store.listProfiles();
        assertEquals(1, listed.size());
        assertEquals("my-legacy-pack", listed.get(0).id());
        assertTrue(listed.get(0).id().matches("^[a-z0-9_-]{1,64}$"));
        assertFalse(Files.exists(legacyFile));
        assertTrue(Files.exists(dir.resolve("my-legacy-pack.json")));
        assertEquals("0.2", store.getProfile("My.Legacy.Pack").orElseThrow().settings().get("fov"));
    }

    @Test
    void clientConfigPersistsAndClearsLastLocalOptionsEditAt() throws IOException {
        ClientConfigStore cfgStore = ClientConfigStore.forGameDir(tempDir);
        java.time.Instant editTs = java.time.Instant.parse("2026-12-12T00:45:12.123Z");
        ClientConfig saved = ClientConfig.defaults()
                .withLastSyncedGlobalSettings(Map.of("fov", "0.35"))
                .withLastLocalOptionsEditAt(editTs);
        cfgStore.save(saved);

        ClientConfig loaded = cfgStore.load();
        assertEquals(editTs, loaded.lastLocalOptionsEditAt());
        assertEquals(Map.of("fov", "0.35"), loaded.lastSyncedGlobalSettings());

        cfgStore.save(loaded.withLastLocalOptionsEditAt(null));
        assertNull(cfgStore.load().lastLocalOptionsEditAt());
    }

    @Test
    void autoSyncDefaultsOnPersistsOffAndSurvivesOtherUpdates() throws IOException {
        ClientConfigStore cfgStore = ClientConfigStore.forGameDir(tempDir);
        assertTrue(ClientConfig.defaults().autoSyncEnabled(), "Auto sync is on by default");

        cfgStore.save(ClientConfig.defaults().withAutoSyncEnabled(false));
        ClientConfig loaded = cfgStore.load();
        assertFalse(loaded.autoSyncEnabled());
        // Other setters must carry the flag through, not reset it to the default.
        assertFalse(loaded.withLastLocalOptionsEditAt(java.time.Instant.now()).withActiveProfileId("default")
                .withLastSyncedGlobalSettings(Map.of("fov", "0.5")).autoSyncEnabled());

        // client.json written before 0.3.0 has no autoSyncEnabled key -> on.
        java.nio.file.Path file = tempDir.resolve("config").resolve("qloudsettings").resolve("client.json");
        String json = java.nio.file.Files.readString(file).replaceAll("\"autoSyncEnabled\"\\s*:\\s*false", "\"legacy\":0");
        assertFalse(json.contains("autoSyncEnabled"), "fixture must look like a pre-0.3.0 file");
        java.nio.file.Files.writeString(file, json);
        assertTrue(cfgStore.load().autoSyncEnabled());
    }
}
