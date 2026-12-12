package net.q7sa.qloudsettings.core.storage;

import net.q7sa.qloudsettings.core.registry.SettingScope;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Non-sensitive local client configuration stored under {@code config/qloudsettings/client.json}.
 * Secrets (vault key, device X25519 private key, tokens) live in {@link SecretStore}.
 * Networking remains completely inactive unless {@link #cloudLinked()} is true.
 */
public record ClientConfig(
        boolean firstLaunchCompleted,
        String activeProfileId,
        boolean cloudLinked,
        String deviceTrust,
        String customServerUrl,
        boolean modConfigSyncEnabled,
        Set<String> enabledModIds,
        Map<String, SettingScope> scopeOverrides,
        long lastManifestSerial,
        String cachedManifestJson,
        String deviceId,
        String deviceName,
        String linkedAccountUuid,
        String linkedAccountName,
        Map<String, String> remoteHeads,
        boolean autoApplyRemote,
        Map<String, String> lastSyncedGlobalSettings,
        Map<String, String> queuedLaunchSettings,
        Instant lastLocalOptionsEditAt,
        boolean autoSyncEnabled
) {
    public ClientConfig {
        enabledModIds = enabledModIds == null ? Set.of() : Set.copyOf(enabledModIds);
        scopeOverrides = scopeOverrides == null ? Map.of() : Map.copyOf(scopeOverrides);
        remoteHeads = remoteHeads == null ? Map.of() : Map.copyOf(remoteHeads);
        lastSyncedGlobalSettings = lastSyncedGlobalSettings == null ? Map.of() : Map.copyOf(lastSyncedGlobalSettings);
        queuedLaunchSettings = queuedLaunchSettings == null ? Map.of() : Map.copyOf(queuedLaunchSettings);
    }

    /** Pre-0.3.0 shape: auto sync defaults to on. */
    public ClientConfig(
            boolean firstLaunchCompleted,
            String activeProfileId,
            boolean cloudLinked,
            String deviceTrust,
            String customServerUrl,
            boolean modConfigSyncEnabled,
            Set<String> enabledModIds,
            Map<String, SettingScope> scopeOverrides,
            long lastManifestSerial,
            String cachedManifestJson,
            String deviceId,
            String deviceName,
            String linkedAccountUuid,
            String linkedAccountName,
            Map<String, String> remoteHeads,
            boolean autoApplyRemote,
            Map<String, String> lastSyncedGlobalSettings,
            Map<String, String> queuedLaunchSettings,
            Instant lastLocalOptionsEditAt
    ) {
        this(
                firstLaunchCompleted, activeProfileId, cloudLinked, deviceTrust, customServerUrl, modConfigSyncEnabled,
                enabledModIds, scopeOverrides, lastManifestSerial, cachedManifestJson,
                deviceId, deviceName, linkedAccountUuid, linkedAccountName, remoteHeads,
                autoApplyRemote, lastSyncedGlobalSettings, queuedLaunchSettings, lastLocalOptionsEditAt, true
        );
    }

    public ClientConfig(
            boolean firstLaunchCompleted,
            String activeProfileId,
            boolean cloudLinked,
            String deviceTrust,
            String customServerUrl,
            boolean modConfigSyncEnabled,
            Set<String> enabledModIds,
            Map<String, SettingScope> scopeOverrides,
            long lastManifestSerial,
            String cachedManifestJson,
            String deviceId,
            String deviceName,
            String linkedAccountUuid,
            String linkedAccountName,
            Map<String, String> remoteHeads,
            boolean autoApplyRemote,
            Map<String, String> lastSyncedGlobalSettings,
            Map<String, String> queuedLaunchSettings
    ) {
        this(
                firstLaunchCompleted, activeProfileId, cloudLinked, deviceTrust, customServerUrl, modConfigSyncEnabled,
                enabledModIds, scopeOverrides, lastManifestSerial, cachedManifestJson,
                deviceId, deviceName, linkedAccountUuid, linkedAccountName, remoteHeads,
                autoApplyRemote, lastSyncedGlobalSettings, queuedLaunchSettings, null
        );
    }

    public ClientConfig(
            boolean firstLaunchCompleted,
            String activeProfileId,
            boolean cloudLinked,
            String deviceTrust,
            String customServerUrl,
            boolean modConfigSyncEnabled,
            Set<String> enabledModIds,
            Map<String, SettingScope> scopeOverrides,
            long lastManifestSerial,
            String cachedManifestJson,
            String deviceId,
            String deviceName,
            String linkedAccountUuid,
            String linkedAccountName,
            Map<String, String> remoteHeads
    ) {
        this(
                firstLaunchCompleted, activeProfileId, cloudLinked, deviceTrust, customServerUrl, modConfigSyncEnabled,
                enabledModIds, scopeOverrides, lastManifestSerial, cachedManifestJson,
                deviceId, deviceName, linkedAccountUuid, linkedAccountName, remoteHeads,
                true, Map.of(), Map.of(), null
        );
    }

    public static ClientConfig defaults() {
        return new ClientConfig(
                false,
                null,
                false,
                null,
                "",
                false,
                Set.of(),
                Map.of(),
                0L,
                null,
                null,
                System.getProperty("os.name", "PC"),
                null,
                null,
                Map.of(),
                true,
                Map.of(),
                Map.of(),
                null
        );
    }

    public boolean isTrusted() {
        return cloudLinked && "trusted".equals(deviceTrust);
    }

    public boolean isPendingApproval() {
        return cloudLinked && "pending".equals(deviceTrust);
    }

    public ClientConfig withFirstLaunchCompleted(boolean completed) {
        return new ClientConfig(
                completed, activeProfileId, cloudLinked, deviceTrust, customServerUrl, modConfigSyncEnabled,
                enabledModIds, scopeOverrides, lastManifestSerial, cachedManifestJson,
                deviceId, deviceName, linkedAccountUuid, linkedAccountName, remoteHeads,
                autoApplyRemote, lastSyncedGlobalSettings, queuedLaunchSettings, lastLocalOptionsEditAt, autoSyncEnabled
        );
    }

    public ClientConfig withActiveProfileId(String newActiveProfileId) {
        return new ClientConfig(
                firstLaunchCompleted, newActiveProfileId, cloudLinked, deviceTrust, customServerUrl, modConfigSyncEnabled,
                enabledModIds, scopeOverrides, lastManifestSerial, cachedManifestJson,
                deviceId, deviceName, linkedAccountUuid, linkedAccountName, remoteHeads,
                autoApplyRemote, lastSyncedGlobalSettings, queuedLaunchSettings, lastLocalOptionsEditAt, autoSyncEnabled
        );
    }

    public ClientConfig withModConfigSyncEnabled(boolean enabled) {
        return new ClientConfig(
                firstLaunchCompleted, activeProfileId, cloudLinked, deviceTrust, customServerUrl, enabled,
                enabledModIds, scopeOverrides, lastManifestSerial, cachedManifestJson,
                deviceId, deviceName, linkedAccountUuid, linkedAccountName, remoteHeads,
                autoApplyRemote, lastSyncedGlobalSettings, queuedLaunchSettings, lastLocalOptionsEditAt, autoSyncEnabled
        );
    }

    public ClientConfig withEnabledModIds(Set<String> newEnabledModIds) {
        return new ClientConfig(
                firstLaunchCompleted, activeProfileId, cloudLinked, deviceTrust, customServerUrl, modConfigSyncEnabled,
                newEnabledModIds, scopeOverrides, lastManifestSerial, cachedManifestJson,
                deviceId, deviceName, linkedAccountUuid, linkedAccountName, remoteHeads,
                autoApplyRemote, lastSyncedGlobalSettings, queuedLaunchSettings, lastLocalOptionsEditAt, autoSyncEnabled
        );
    }

    public ClientConfig withCustomServerUrl(String newCustomServerUrl) {
        return new ClientConfig(
                firstLaunchCompleted, activeProfileId, cloudLinked, deviceTrust,
                newCustomServerUrl == null ? "" : newCustomServerUrl.trim(),
                modConfigSyncEnabled, enabledModIds, scopeOverrides, lastManifestSerial, cachedManifestJson,
                deviceId, deviceName, linkedAccountUuid, linkedAccountName, remoteHeads,
                autoApplyRemote, lastSyncedGlobalSettings, queuedLaunchSettings, lastLocalOptionsEditAt, autoSyncEnabled
        );
    }

    public ClientConfig withCachedManifest(long serial, String rawJson) {
        return new ClientConfig(
                firstLaunchCompleted, activeProfileId, cloudLinked, deviceTrust, customServerUrl, modConfigSyncEnabled,
                enabledModIds, scopeOverrides, serial, rawJson,
                deviceId, deviceName, linkedAccountUuid, linkedAccountName, remoteHeads,
                autoApplyRemote, lastSyncedGlobalSettings, queuedLaunchSettings, lastLocalOptionsEditAt, autoSyncEnabled
        );
    }

    public ClientConfig withCloudAccount(
            boolean linked,
            String newDeviceTrust,
            String newDeviceId,
            String newDeviceName,
            String uuid,
            String username
    ) {
        return new ClientConfig(
                firstLaunchCompleted, activeProfileId, linked, newDeviceTrust, customServerUrl, modConfigSyncEnabled,
                enabledModIds, scopeOverrides, lastManifestSerial, cachedManifestJson,
                newDeviceId, newDeviceName, uuid, username, remoteHeads,
                autoApplyRemote, lastSyncedGlobalSettings, queuedLaunchSettings, lastLocalOptionsEditAt, autoSyncEnabled
        );
    }

    public ClientConfig withDeviceTrust(String newDeviceTrust) {
        return new ClientConfig(
                firstLaunchCompleted, activeProfileId, cloudLinked, newDeviceTrust, customServerUrl, modConfigSyncEnabled,
                enabledModIds, scopeOverrides, lastManifestSerial, cachedManifestJson,
                deviceId, deviceName, linkedAccountUuid, linkedAccountName, remoteHeads,
                autoApplyRemote, lastSyncedGlobalSettings, queuedLaunchSettings, lastLocalOptionsEditAt, autoSyncEnabled
        );
    }

    public ClientConfig withRemoteHead(String profileId, String headSnapshotId) {
        Map<String, String> next = new LinkedHashMap<>(remoteHeads);
        if (headSnapshotId == null) {
            next.remove(profileId);
        } else {
            next.put(profileId, headSnapshotId);
        }
        return new ClientConfig(
                firstLaunchCompleted, activeProfileId, cloudLinked, deviceTrust, customServerUrl, modConfigSyncEnabled,
                enabledModIds, scopeOverrides, lastManifestSerial, cachedManifestJson,
                deviceId, deviceName, linkedAccountUuid, linkedAccountName, next,
                autoApplyRemote, lastSyncedGlobalSettings, queuedLaunchSettings, lastLocalOptionsEditAt, autoSyncEnabled
        );
    }

    public ClientConfig withAutoApplyRemote(boolean enabled) {
        return new ClientConfig(
                firstLaunchCompleted, activeProfileId, cloudLinked, deviceTrust, customServerUrl, modConfigSyncEnabled,
                enabledModIds, scopeOverrides, lastManifestSerial, cachedManifestJson,
                deviceId, deviceName, linkedAccountUuid, linkedAccountName, remoteHeads,
                enabled, lastSyncedGlobalSettings, queuedLaunchSettings, lastLocalOptionsEditAt, autoSyncEnabled
        );
    }

    public ClientConfig withLastSyncedGlobalSettings(Map<String, String> synced) {
        return new ClientConfig(
                firstLaunchCompleted, activeProfileId, cloudLinked, deviceTrust, customServerUrl, modConfigSyncEnabled,
                enabledModIds, scopeOverrides, lastManifestSerial, cachedManifestJson,
                deviceId, deviceName, linkedAccountUuid, linkedAccountName, remoteHeads,
                autoApplyRemote, synced, queuedLaunchSettings, lastLocalOptionsEditAt, autoSyncEnabled
        );
    }

    public ClientConfig withQueuedLaunchSettings(Map<String, String> queued) {
        return new ClientConfig(
                firstLaunchCompleted, activeProfileId, cloudLinked, deviceTrust, customServerUrl, modConfigSyncEnabled,
                enabledModIds, scopeOverrides, lastManifestSerial, cachedManifestJson,
                deviceId, deviceName, linkedAccountUuid, linkedAccountName, remoteHeads,
                autoApplyRemote, lastSyncedGlobalSettings, queued, lastLocalOptionsEditAt, autoSyncEnabled
        );
    }

    public ClientConfig withLastLocalOptionsEditAt(Instant editedAt) {
        return new ClientConfig(
                firstLaunchCompleted, activeProfileId, cloudLinked, deviceTrust, customServerUrl, modConfigSyncEnabled,
                enabledModIds, scopeOverrides, lastManifestSerial, cachedManifestJson,
                deviceId, deviceName, linkedAccountUuid, linkedAccountName, remoteHeads,
                autoApplyRemote, lastSyncedGlobalSettings, queuedLaunchSettings, editedAt, autoSyncEnabled
        );
    }

    public ClientConfig withAutoSyncEnabled(boolean enabled) {
        return new ClientConfig(
                firstLaunchCompleted, activeProfileId, cloudLinked, deviceTrust, customServerUrl, modConfigSyncEnabled,
                enabledModIds, scopeOverrides, lastManifestSerial, cachedManifestJson,
                deviceId, deviceName, linkedAccountUuid, linkedAccountName, remoteHeads,
                autoApplyRemote, lastSyncedGlobalSettings, queuedLaunchSettings, lastLocalOptionsEditAt, enabled
        );
    }
}
