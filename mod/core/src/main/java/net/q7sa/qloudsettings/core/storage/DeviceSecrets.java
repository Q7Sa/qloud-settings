package net.q7sa.qloudsettings.core.storage;

/**
 * Sensitive device credentials and cryptographic keys stored outside {@code config/}
 * with restricted OS file permissions.
 */
public record DeviceSecrets(
        String vaultKeyBase64,
        String deviceX25519PrivateBase64,
        String deviceX25519PublicBase64,
        String deviceToken,
        String refreshToken
) {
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

    public DeviceSecrets withTokens(String newDeviceToken, String newRefreshToken) {
        return new DeviceSecrets(
                vaultKeyBase64,
                deviceX25519PrivateBase64,
                deviceX25519PublicBase64,
                newDeviceToken,
                newRefreshToken
        );
    }

    public DeviceSecrets withVaultKey(String newVaultKeyBase64) {
        return new DeviceSecrets(
                newVaultKeyBase64,
                deviceX25519PrivateBase64,
                deviceX25519PublicBase64,
                deviceToken,
                refreshToken
        );
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
