package net.q7sa.qloudsettings.core.storage;

/**
 * Sensitive device credentials and cryptographic keys stored outside {@code config/}
 * in the private app-data directory keyed by Minecraft account UUID (shared across all
 * instances for that account on this PC), with restricted OS file permissions.
 */
public record DeviceSecrets(
        String vaultKeyBase64,
        String deviceX25519PrivateBase64,
        String deviceX25519PublicBase64,
        String deviceToken,
        String refreshToken,
        String deviceId,
        String deviceName,
        String accountUuid,
        String accountName,
        String deviceTrust
) {
    public DeviceSecrets(
            String vaultKeyBase64,
            String deviceX25519PrivateBase64,
            String deviceX25519PublicBase64,
            String deviceToken,
            String refreshToken
    ) {
        this(
                vaultKeyBase64,
                deviceX25519PrivateBase64,
                deviceX25519PublicBase64,
                deviceToken,
                refreshToken,
                null,
                null,
                null,
                null,
                null
        );
    }

    public static DeviceSecrets empty() {
        return new DeviceSecrets(null, null, null, null, null);
    }

    public boolean isEmpty() {
        return isBlank(vaultKeyBase64)
                && isBlank(deviceX25519PrivateBase64)
                && isBlank(deviceX25519PublicBase64)
                && isBlank(deviceToken)
                && isBlank(refreshToken);
    }

    public boolean hasVaultKey() {
        return !isBlank(vaultKeyBase64);
    }

    public boolean hasTokens() {
        return !isBlank(deviceToken) && !isBlank(refreshToken);
    }

    public boolean isTrusted() {
        return hasVaultKey() && hasTokens() && ("trusted".equals(deviceTrust) || isBlank(deviceTrust));
    }

    public DeviceSecrets withTokens(String newDeviceToken, String newRefreshToken) {
        return new DeviceSecrets(
                vaultKeyBase64,
                deviceX25519PrivateBase64,
                deviceX25519PublicBase64,
                newDeviceToken,
                newRefreshToken,
                deviceId,
                deviceName,
                accountUuid,
                accountName,
                deviceTrust
        );
    }

    public DeviceSecrets withVaultKey(String newVaultKeyBase64) {
        return new DeviceSecrets(
                newVaultKeyBase64,
                deviceX25519PrivateBase64,
                deviceX25519PublicBase64,
                deviceToken,
                refreshToken,
                deviceId,
                deviceName,
                accountUuid,
                accountName,
                deviceTrust
        );
    }

    public DeviceSecrets withIdentity(
            String newDeviceId,
            String newDeviceName,
            String newAccountUuid,
            String newAccountName,
            String newDeviceTrust
    ) {
        return new DeviceSecrets(
                vaultKeyBase64,
                deviceX25519PrivateBase64,
                deviceX25519PublicBase64,
                deviceToken,
                refreshToken,
                newDeviceId,
                newDeviceName,
                newAccountUuid,
                newAccountName,
                newDeviceTrust
        );
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
