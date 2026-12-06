package net.q7sa.qloudsettings.core.storage;

import net.q7sa.qloudsettings.core.json.MiniJson;
import net.q7sa.qloudsettings.core.registry.SettingScope;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Loads and atomically saves {@link ClientConfig} to {@code config/qloudsettings/client.json}.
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
        if (!Files.isRegularFile(configFile)) {
            return ClientConfig.defaults();
        }
        Map<String, Object> root = MiniJson.parseObject(Files.readString(configFile, StandardCharsets.UTF_8));
        boolean firstLaunch = Boolean.TRUE.equals(root.get("firstLaunchCompleted"));
        String activeProfileId = (String) root.get("activeProfileId");
        boolean cloudLinked = Boolean.TRUE.equals(root.get("cloudLinked"));
        String customServerUrl = (String) root.getOrDefault("customServerUrl", "");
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

        long lastSerial = root.get("lastManifestSerial") instanceof Number n ? n.longValue() : 0L;
        return new ClientConfig(
                firstLaunch,
                activeProfileId,
                cloudLinked,
                customServerUrl,
                modConfigSyncEnabled,
                enabledMods,
                overrides,
                lastSerial,
                (String) root.get("cachedManifestJson"),
                (String) root.get("deviceId"),
                (String) root.getOrDefault("deviceName", System.getProperty("os.name", "PC")),
                (String) root.get("linkedAccountUuid"),
                (String) root.get("linkedAccountName"),
                (String) root.get("deviceToken"),
                (String) root.get("refreshToken"),
                (String) root.get("vaultKeyBase64"),
                (String) root.get("deviceX25519PrivateBase64"),
                (String) root.get("deviceX25519PublicBase64")
        );
    }

    public void save(ClientConfig config) throws IOException {
        Objects.requireNonNull(config, "config");
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("firstLaunchCompleted", config.firstLaunchCompleted());
        root.put("activeProfileId", config.activeProfileId());
        root.put("cloudLinked", config.cloudLinked());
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
        root.put("deviceToken", config.deviceToken());
        root.put("refreshToken", config.refreshToken());
        root.put("vaultKeyBase64", config.vaultKeyBase64());
        root.put("deviceX25519PrivateBase64", config.deviceX25519PrivateBase64());
        root.put("deviceX25519PublicBase64", config.deviceX25519PublicBase64());

        AtomicFileWriter.writeString(configFile, MiniJson.stringify(root));
    }
}
