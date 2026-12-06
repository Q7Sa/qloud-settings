package net.q7sa.qloudsettings.core.storage;

import net.q7sa.qloudsettings.core.crypto.VaultCrypto;
import net.q7sa.qloudsettings.core.json.MiniJson;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.UserPrincipal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Stores {@link DeviceSecrets} in an OS-private directory outside the Minecraft {@code config/} folder
 * (so modpack exporters never include keys/tokens) and restricts file permissions to the current user.
 */
public final class SecretStore {
    private final Path secretFile;

    public SecretStore(Path secretFile) {
        this.secretFile = Objects.requireNonNull(secretFile, "secretFile");
    }

    public Path secretFile() {
        return secretFile;
    }

    public static SecretStore forGameDir(Path gameDir) {
        Objects.requireNonNull(gameDir, "gameDir");
        Path normalized;
        try {
            normalized = Files.exists(gameDir) ? gameDir.toRealPath() : gameDir.toAbsolutePath().normalize();
        } catch (IOException ignored) {
            normalized = gameDir.toAbsolutePath().normalize();
        }
        String instanceHash = sha256Prefix16(normalized.toString());
        Path baseDir = resolvePrivateDataDir();
        return new SecretStore(baseDir.resolve("secrets-" + instanceHash + ".json"));
    }

    static Path resolvePrivateDataDir() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String home = System.getProperty("user.home", ".");
        if (os.contains("win")) {
            String localAppData = System.getenv("LOCALAPPDATA");
            if (localAppData != null && !localAppData.isBlank()) {
                return Path.of(localAppData, "qloudsettings");
            }
            return Path.of(home, "AppData", "Local", "qloudsettings");
        }
        if (os.contains("mac")) {
            return Path.of(home, "Library", "Application Support", "qloudsettings");
        }
        String xdg = System.getenv("XDG_DATA_HOME");
        if (xdg != null && !xdg.isBlank()) {
            return Path.of(xdg, "qloudsettings");
        }
        return Path.of(home, ".local", "share", "qloudsettings");
    }

    public DeviceSecrets load() throws IOException {
        if (!Files.isRegularFile(secretFile)) {
            return DeviceSecrets.empty();
        }
        Map<String, Object> root = MiniJson.parseObject(Files.readString(secretFile, StandardCharsets.UTF_8));
        return new DeviceSecrets(
                asString(root.get("vaultKeyBase64")),
                asString(root.get("deviceX25519PrivateBase64")),
                asString(root.get("deviceX25519PublicBase64")),
                asString(root.get("deviceToken")),
                asString(root.get("refreshToken"))
        );
    }

    public void save(DeviceSecrets secrets) throws IOException {
        Objects.requireNonNull(secrets, "secrets");
        Path parent = secretFile.toAbsolutePath().normalize().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
            restrictPermissions(parent, true);
        }

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("vaultKeyBase64", secrets.vaultKeyBase64());
        root.put("deviceX25519PrivateBase64", secrets.deviceX25519PrivateBase64());
        root.put("deviceX25519PublicBase64", secrets.deviceX25519PublicBase64());
        root.put("deviceToken", secrets.deviceToken());
        root.put("refreshToken", secrets.refreshToken());

        AtomicFileWriter.writeString(secretFile, MiniJson.stringify(root));
        restrictPermissions(secretFile, false);
    }

    public void clear() throws IOException {
        Files.deleteIfExists(secretFile);
    }

    private static void restrictPermissions(Path path, boolean isDir) throws IOException {
        PosixFileAttributeView posix = Files.getFileAttributeView(path, PosixFileAttributeView.class);
        if (posix != null) {
            Set<PosixFilePermission> perms = isDir
                    ? EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE)
                    : EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
            posix.setPermissions(perms);
            return;
        }

        AclFileAttributeView acl = Files.getFileAttributeView(path, AclFileAttributeView.class);
        if (acl != null) {
            UserPrincipal owner = acl.getOwner();
            AclEntry entry = AclEntry.newBuilder()
                    .setType(AclEntryType.ALLOW)
                    .setPrincipal(owner)
                    .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                    .build();
            acl.setAcl(List.of(entry));
        }
    }

    private static String asString(Object raw) {
        return raw instanceof String s ? s : null;
    }

    private static String sha256Prefix16(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return VaultCrypto.toHex(digest).substring(0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
