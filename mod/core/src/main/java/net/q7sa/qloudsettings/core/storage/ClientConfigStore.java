package net.q7sa.qloudsettings.core.storage;

import net.q7sa.qloudsettings.core.json.MiniJson;
import net.q7sa.qloudsettings.core.registry.SettingScope;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Loads and atomically saves non-sensitive {@link ClientConfig} to {@code config/qloudsettings/client.json},
 * and migrates any legacy inline secrets out to {@link SecretStore}.
 */
public final class ClientConfigStore {
    private final Path configFile;

    public ClientConfigStore(Path configFile) {
        this.configFile = Objects.requireNonNull(configFile, "configFile");
    }

    public static ClientConfigStore forGameDir(Path gameDir) {
        return new ClientConfigStore(gameDir.resolve("config").resolve("qloudsettings").resolve("client.json"));
    }

    public ClientConfig load() throws IOException {
        return loadAndMigrateSecrets(null);
    }

    public ClientConfig loadAndMigrateSecrets(SecretStore secretStore) throws IOException {
        if (!Files.isRegularFile(configFile)) {
            return ClientConfig.defaults();
        }
        Map<String, Object> root = MiniJson.parseObject(Files.readString(configFile, StandardCharsets.UTF_8));
        boolean firstLaunch = Boolean.TRUE.equals(root.get("firstLaunchCompleted"));
        String activeProfileId = asString(root.get("activeProfileId"));
        boolean cloudLinked = Boolean.TRUE.equals(root.get("cloudLinked"));
        String deviceTrust = asString(root.get("deviceTrust"));
        if (deviceTrust == null && cloudLinked) {
            deviceTrust = "trusted";
        }
        String customServerUrl = root.get("customServerUrl") instanceof String s ? s : "";
        boolean modConfigSyncEnabled = Boolean.TRUE.equals(root.get("modConfigSyncEnabled"));

        Set<String> enabledMods = new LinkedHashSet<>();
        if (root.get("enabledModIds") instanceof List<?> list) {
            for (Object o : list) {
                enabledMods.add(String.valueOf(o));
            }
        }

        Map<String, SettingScope> overrides = new LinkedHashMap<>();
        if (root.get("scopeOverrides") instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> e : map.entrySet()) {
                overrides.put(String.valueOf(e.getKey()), SettingScope.fromWire(String.valueOf(e.getValue())));
            }
        }

        Map<String, String> remoteHeads = readStringMap(root.get("remoteHeads"));
        boolean autoApplyRemote = !root.containsKey("autoApplyRemote") || Boolean.TRUE.equals(root.get("autoApplyRemote"));
        Map<String, String> lastSyncedGlobal = readStringMap(root.get("lastSyncedGlobalSettings"));
        Map<String, String> queuedLaunch = readStringMap(root.get("queuedLaunchSettings"));
        Instant lastLocalEdit = parseInstantOrNull(asString(root.get("lastLocalOptionsEditAt")));
        boolean autoSync = !root.containsKey("autoSyncEnabled") || Boolean.TRUE.equals(root.get("autoSyncEnabled"));

        long lastSerial = root.get("lastManifestSerial") instanceof Number n ? n.longValue() : 0L;
        ClientConfig config = new ClientConfig(
                firstLaunch,
                activeProfileId,
                cloudLinked,
                deviceTrust,
                customServerUrl,
                modConfigSyncEnabled,
                enabledMods,
                overrides,
                lastSerial,
                asString(root.get("cachedManifestJson")),
                asString(root.get("deviceId")),
                root.get("deviceName") instanceof String dn ? dn : System.getProperty("os.name", "PC"),
                asString(root.get("linkedAccountUuid")),
                asString(root.get("linkedAccountName")),
                remoteHeads,
                autoApplyRemote,
                lastSyncedGlobal,
                queuedLaunch,
                lastLocalEdit,
                autoSync
        );

        // One-time migration: strip any legacy inline secrets from config/ into SecretStore.
        if (secretStore != null && hasLegacySecrets(root)) {
            DeviceSecrets migrated = new DeviceSecrets(
                    asString(root.get("vaultKeyBase64")),
                    asString(root.get("deviceX25519PrivateBase64")),
                    asString(root.get("deviceX25519PublicBase64")),
                    asString(root.get("deviceToken")),
                    asString(root.get("refreshToken"))
            );
            if (!migrated.isEmpty()) {
                secretStore.updateLocked(existing -> existing.isEmpty() ? migrated : existing);
            }
            save(config);
        }

        return config;
    }

    public void save(ClientConfig config) throws IOException {
        Objects.requireNonNull(config, "config");
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("firstLaunchCompleted", config.firstLaunchCompleted());
        root.put("activeProfileId", config.activeProfileId());
        root.put("cloudLinked", config.cloudLinked());
        root.put("deviceTrust", config.deviceTrust());
        root.put("customServerUrl", config.customServerUrl());
        root.put("modConfigSyncEnabled", config.modConfigSyncEnabled());
        root.put("enabledModIds", List.copyOf(config.enabledModIds()));

        Map<String, String> overrides = new LinkedHashMap<>();
        for (Map.Entry<String, SettingScope> e : config.scopeOverrides().entrySet()) {
            overrides.put(e.getKey(), e.getValue().wireName());
        }
        root.put("scopeOverrides", overrides);
        root.put("lastManifestSerial", config.lastManifestSerial());
        root.put("cachedManifestJson", config.cachedManifestJson());
        root.put("deviceId", config.deviceId());
        root.put("deviceName", config.deviceName());
        root.put("linkedAccountUuid", config.linkedAccountUuid());
        root.put("linkedAccountName", config.linkedAccountName());
        root.put("remoteHeads", config.remoteHeads());
        root.put("autoApplyRemote", config.autoApplyRemote());
        root.put("lastSyncedGlobalSettings", config.lastSyncedGlobalSettings());
        root.put("queuedLaunchSettings", config.queuedLaunchSettings());
        root.put("autoSyncEnabled", config.autoSyncEnabled());
        if (config.lastLocalOptionsEditAt() != null) {
            root.put("lastLocalOptionsEditAt", config.lastLocalOptionsEditAt().toString());
        }

        AtomicFileWriter.writeString(configFile, MiniJson.stringify(root));
    }

    private static Map<String, String> readStringMap(Object raw) {
        Map<String, String> out = new LinkedHashMap<>();
        if (raw instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> e : map.entrySet()) {
                out.put(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
            }
        }
        return out;
    }

    private static boolean hasLegacySecrets(Map<String, Object> root) {
        return root.containsKey("vaultKeyBase64")
                || root.containsKey("deviceX25519PrivateBase64")
                || root.containsKey("deviceX25519PublicBase64")
                || root.containsKey("deviceToken")
                || root.containsKey("refreshToken");
    }

    private static String asString(Object raw) {
        return raw instanceof String s ? s : null;
    }

    private static Instant parseInstantOrNull(String iso) {
        if (iso == null || iso.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(iso);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
