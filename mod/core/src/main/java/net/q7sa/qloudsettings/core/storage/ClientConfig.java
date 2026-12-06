package net.q7sa.qloudsettings.core.storage;

import net.q7sa.qloudsettings.core.registry.SettingScope;

import java.util.Map;
import java.util.Set;

/**
 * Local client configuration for Qloud Settings.
 * Networking remains completely inactive unless {@link #cloudLinked()} is true.
 */
public record ClientConfig(
        boolean firstLaunchCompleted,
        String activeProfileId,
        boolean cloudLinked,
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
        String deviceToken,
        String refreshToken,
        String vaultKeyBase64,
        String deviceX25519PrivateBase64,
        String deviceX25519PublicBase64
) {
    public ClientConfig {
        enabledModIds = enabledModIds == null ? Set.of() : Set.copyOf(enabledModIds);
        scopeOverrides = scopeOverrides == null ? Map.of() : Map.copyOf(scopeOverrides);
    }

    public static ClientConfig defaults() {
        return new ClientConfig(
                false,
                null,
                false,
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
                null,
                null,
                null,
                null,
                null
        );
    }

    public ClientConfig withFirstLaunchCompleted(boolean completed) {
        return new ClientConfig(
                completed, activeProfileId, cloudLinked, customServerUrl, modConfigSyncEnabled,
                enabledModIds, scopeOverrides, lastManifestSerial, cachedManifestJson,
                deviceId, deviceName, linkedAccountUuid, linkedAccountName, deviceToken, refreshToken,
                vaultKeyBase64, deviceX25519PrivateBase64, deviceX25519PublicBase64
        );
    }

    public ClientConfig withActiveProfileId(String newActiveProfileId) {
        return new ClientConfig(
                firstLaunchCompleted, newActiveProfileId, cloudLinked, customServerUrl, modConfigSyncEnabled,
                enabledModIds, scopeOverrides, lastManifestSerial, cachedManifestJson,
                deviceId, deviceName, linkedAccountUuid, linkedAccountName, deviceToken, refreshToken,
                vaultKeyBase64, deviceX25519PrivateBase64, deviceX25519PublicBase64
        );
    }

    public ClientConfig withModConfigSyncEnabled(boolean enabled) {
        return new ClientConfig(
                firstLaunchCompleted, activeProfileId, cloudLinked, customServerUrl, enabled,
                enabledModIds, scopeOverrides, lastManifestSerial, cachedManifestJson,
                deviceId, deviceName, linkedAccountUuid, linkedAccountName, deviceToken, refreshToken,
                vaultKeyBase64, deviceX25519PrivateBase64, deviceX25519PublicBase64
        );
    }

    public ClientConfig withEnabledModIds(Set<String> newEnabledModIds) {
        return new ClientConfig(
                firstLaunchCompleted, activeProfileId, cloudLinked, customServerUrl, modConfigSyncEnabled,
                newEnabledModIds, scopeOverrides, lastManifestSerial, cachedManifestJson,
                deviceId, deviceName, linkedAccountUuid, linkedAccountName, deviceToken, refreshToken,
                vaultKeyBase64, deviceX25519PrivateBase64, deviceX25519PublicBase64
        );
    }

    public ClientConfig withCustomServerUrl(String newCustomServerUrl) {
        return new ClientConfig(
                firstLaunchCompleted, activeProfileId, cloudLinked, newCustomServerUrl == null ? "" : newCustomServerUrl.trim(),
                modConfigSyncEnabled, enabledModIds, scopeOverrides, lastManifestSerial, cachedManifestJson,
                deviceId, deviceName, linkedAccountUuid, linkedAccountName, deviceToken, refreshToken,
                vaultKeyBase64, deviceX25519PrivateBase64, deviceX25519PublicBase64
        );
    }

    public ClientConfig withCachedManifest(long serial, String rawJson) {
        return new ClientConfig(
                firstLaunchCompleted, activeProfileId, cloudLinked, customServerUrl, modConfigSyncEnabled,
                enabledModIds, scopeOverrides, serial, rawJson,
                deviceId, deviceName, linkedAccountUuid, linkedAccountName, deviceToken, refreshToken,
                vaultKeyBase64, deviceX25519PrivateBase64, deviceX25519PublicBase64
        );
    }

    public ClientConfig withCloudAccount(
            boolean linked,
            String newDeviceId,
            String newDeviceName,
            String uuid,
            String username,
            String token,
            String refresh,
            String vaultKey,
            String privKey,
            String pubKey
    ) {
        return new ClientConfig(
                firstLaunchCompleted, activeProfileId, linked, customServerUrl, modConfigSyncEnabled,
                enabledModIds, scopeOverrides, lastManifestSerial, cachedManifestJson,
                newDeviceId, newDeviceName, uuid, username, token, refresh,
                vaultKey, privKey, pubKey
        );
    }
}
