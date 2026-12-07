package net.q7sa.qloudsettings.core.storage;

import net.q7sa.qloudsettings.core.crypto.VaultCrypto;
import net.q7sa.qloudsettings.core.json.MiniJson;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.UserPrincipal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

/**
 * Stores {@link DeviceSecrets} in an OS-private directory outside the Minecraft {@code config/} folder
 * keyed by Minecraft account UUID ({@link #forAccount(String)}) so instances on the same PC share
 * one identity, with restricted file permissions and an exclusive cross-process refresh lock.
 */
public final class SecretStore {
    private static final Pattern LEGACY_PATH_SECRET_PATTERN = Pattern.compile("^secrets-[0-9a-f]{16}\\.json$");
    private static final ConcurrentHashMap<Path, Object> IN_PROCESS_LOCKS = new ConcurrentHashMap<>();

    private final Path secretFile;

    public record TokenPair(String deviceToken, String refreshToken) {
    }

    @FunctionalInterface
    public interface TokenRefresher {
        TokenPair refresh(String currentRefreshToken) throws IOException, InterruptedException;
    }

    @FunctionalInterface
    private interface LockedOperation<T> {
        T run() throws IOException, InterruptedException;
    }

    public SecretStore(Path secretFile) {
        this.secretFile = Objects.requireNonNull(secretFile, "secretFile");
    }

    public Path secretFile() {
        return secretFile;
    }

    /**
     * Canonical per-PC, per-Minecraft-account secret file shared across all Prism/Vanilla instances.
     */
    public static SecretStore forAccount(String accountUuid) {
        String normalized = normalizeUuid(accountUuid);
        return new SecretStore(resolvePrivateDataDir().resolve("secrets-" + normalized + ".json"));
    }

    /**
     * Legacy per-instance secret path (hash of gameDir). Retained only for migrating existing installs
     * to {@link #forAccount(String)} and cleaning up old files.
     */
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

    private static String normalizeUuid(String accountUuid) {
        if (accountUuid == null || accountUuid.isBlank()) {
            return "offline";
        }
        String cleaned = accountUuid.replace("-", "").toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "");
        return cleaned.isEmpty() ? "offline" : (cleaned.length() > 64 ? cleaned.substring(0, 64) : cleaned);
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
                asString(root.get("refreshToken")),
                asString(root.get("deviceId")),
                asString(root.get("deviceName")),
                asString(root.get("accountUuid")),
                asString(root.get("accountName")),
                asString(root.get("deviceTrust"))
        );
    }

    public void save(DeviceSecrets secrets) throws IOException {
        Objects.requireNonNull(secrets, "secrets");
        withExclusiveLockUnchecked(() -> {
            saveUnlocked(secrets);
            return null;
        });
    }

    /**
     * Atomically reads the latest secrets file under {@code secrets-<uuid>.lock}, applies
     * {@code updater} to produce the next state, and writes back only if changed. All non-refresh
     * callers must go through this helper so a concurrent refresh token rotation by another
     * instance on this PC is never overwritten with stale in-memory tokens.
     */
    public DeviceSecrets updateLocked(UnaryOperator<DeviceSecrets> updater) throws IOException {
        Objects.requireNonNull(updater, "updater");
        return withExclusiveLockUnchecked(() -> {
            DeviceSecrets latest = load();
            DeviceSecrets next = Objects.requireNonNull(updater.apply(latest), "updated secrets");
            if (!next.equals(latest)) {
                saveUnlocked(next);
            }
            return next;
        });
    }

    private void saveUnlocked(DeviceSecrets secrets) throws IOException {
        ensureParentDirRestricted();

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("vaultKeyBase64", secrets.vaultKeyBase64());
        root.put("deviceX25519PrivateBase64", secrets.deviceX25519PrivateBase64());
        root.put("deviceX25519PublicBase64", secrets.deviceX25519PublicBase64());
        root.put("deviceToken", secrets.deviceToken());
        root.put("refreshToken", secrets.refreshToken());
        if (secrets.deviceId() != null) {
            root.put("deviceId", secrets.deviceId());
        }
        if (secrets.deviceName() != null) {
            root.put("deviceName", secrets.deviceName());
        }
        if (secrets.accountUuid() != null) {
            root.put("accountUuid", secrets.accountUuid());
        }
        if (secrets.accountName() != null) {
            root.put("accountName", secrets.accountName());
        }
        if (secrets.deviceTrust() != null) {
            root.put("deviceTrust", secrets.deviceTrust());
        }

        AtomicFileWriter.writeString(secretFile, MiniJson.stringify(root));
        restrictPermissions(secretFile, false);
    }

    /**
     * Migrates a legacy path-hash secrets file into this canonical account store when empty,
     * and deletes the old file so future instances find the unified identity cleanly.
     */
    public boolean migrateFromLegacyStore(SecretStore legacyStore) throws IOException {
        if (legacyStore == null || isSameFileQuietly(secretFile, legacyStore.secretFile())) {
            return false;
        }
        if (!Files.isRegularFile(legacyStore.secretFile())) {
            return false;
        }
        DeviceSecrets legacy = legacyStore.load();
        if (legacy.isEmpty()) {
            return false;
        }
        boolean migrated = Boolean.TRUE.equals(withExclusiveLockUnchecked(() -> {
            DeviceSecrets current = load();
            if (!current.isEmpty()) {
                return false;
            }
            saveUnlocked(legacy);
            return true;
        }));
        if (migrated) {
            Files.deleteIfExists(legacyStore.secretFile());
        }
        return migrated;
    }

    /**
     * Cross-process locked token refresh (passive-sync §1): acquires an exclusive file lock on
     * {@code secrets-<uuid>.lock}, re-reads the file, and skips the HTTP refresh if another
     * running instance already rotated the token.
     */
    public DeviceSecrets refreshTokensLocked(String failedAccessToken, TokenRefresher refresher)
            throws IOException, InterruptedException {
        Objects.requireNonNull(refresher, "refresher");
        return withExclusiveLock(() -> {
            DeviceSecrets latest = load();
            if (latest.hasTokens()
                    && failedAccessToken != null
                    && !failedAccessToken.equals(latest.deviceToken())) {
                // Another instance on this PC refreshed while we waited for the lock.
                return latest;
            }
            if (latest.refreshToken() == null || latest.refreshToken().isBlank()) {
                throw new IOException("No refresh token available");
            }
            TokenPair rotated = refresher.refresh(latest.refreshToken());
            DeviceSecrets updated = latest.withTokens(rotated.deviceToken(), rotated.refreshToken());
            saveUnlocked(updated);
            return updated;
        });
    }

    private <T> T withExclusiveLockUnchecked(LockedOperation<T> op) throws IOException {
        try {
            return withExclusiveLock(op);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while waiting for secrets lock", e);
        }
    }

    private <T> T withExclusiveLock(LockedOperation<T> op) throws IOException, InterruptedException {
        ensureParentDirRestricted();
        Path lockFile = lockFilePath();
        Object monitor = IN_PROCESS_LOCKS.computeIfAbsent(lockFile, ignored -> new Object());
        synchronized (monitor) {
            try (FileChannel ch = FileChannel.open(
                    lockFile,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE
            ); FileLock ignoredLock = ch.lock()) {
                restrictPermissions(lockFile, false);
                return op.run();
            }
        }
    }

    private Path lockFilePath() {
        String name = secretFile.getFileName().toString();
        String base = name.endsWith(".json") ? name.substring(0, name.length() - 5) : name;
        return secretFile.toAbsolutePath().normalize().resolveSibling(base + ".lock");
    }

    private void ensureParentDirRestricted() throws IOException {
        Path parent = secretFile.toAbsolutePath().normalize().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
            restrictPermissions(parent, true);
        }
    }

    public void clear() throws IOException {
        withExclusiveLockUnchecked(() -> {
            Files.deleteIfExists(secretFile);
            return null;
        });
    }

    /**
     * Lists sibling {@code secrets-*.json} files in the same private directory belonging to other or moved/deleted instances.
     */
    public List<Path> listOtherSecretFiles() throws IOException {
        Path parent = secretFile.toAbsolutePath().normalize().getParent();
        if (parent == null || !Files.isDirectory(parent)) {
            return List.of();
        }
        List<Path> others = new ArrayList<>();
        try (var stream = Files.list(parent)) {
            for (Path candidate : stream.toList()) {
                String name = candidate.getFileName().toString();
                if (!Files.isRegularFile(candidate) || !LEGACY_PATH_SECRET_PATTERN.matcher(name).matches()) {
                    continue;
                }
                if (isSameFileQuietly(candidate, secretFile)) {
                    continue;
                }
                others.add(candidate);
            }
        }
        others.sort(Comparator.comparing(p -> p.getFileName().toString()));
        return List.copyOf(others);
    }

    /**
     * Deletes sibling {@code secrets-*.json} files left behind by moved, renamed, or deleted instances.
     */
    public int cleanOtherSecretFiles() throws IOException {
        int removed = 0;
        for (Path stale : listOtherSecretFiles()) {
            if (Files.deleteIfExists(stale)) {
                removed++;
            }
        }
        return removed;
    }

    private static boolean isSameFileQuietly(Path a, Path b) {
        try {
            return Files.exists(a) && Files.exists(b) && Files.isSameFile(a, b);
        } catch (IOException e) {
            return a.toAbsolutePath().normalize().equals(b.toAbsolutePath().normalize());
        }
    }

    public static void restrictFilePermissions(Path file) throws IOException {
        if (file != null && Files.exists(file)) {
            restrictPermissions(file, false);
        }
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
            AclEntry.Builder builder = AclEntry.newBuilder()
                    .setType(AclEntryType.ALLOW)
                    .setPrincipal(owner)
                    .setPermissions(EnumSet.allOf(AclEntryPermission.class));
            if (isDir) {
                builder.setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT);
            }
            acl.setAcl(List.of(builder.build()));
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
