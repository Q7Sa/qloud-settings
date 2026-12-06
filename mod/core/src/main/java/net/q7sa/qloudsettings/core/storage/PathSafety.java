package net.q7sa.qloudsettings.core.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Strict path validation under the Minecraft game directory to prevent path traversal,
 * symlink escapes, oversized payloads, and executable/script writes.
 */
public final class PathSafety {
    public static final int MAX_SYNCED_FILE_BYTES = 512 * 1024; // 512 KB

    public static final Set<String> ALLOWED_CONFIG_EXTENSIONS = Set.of(
            ".json", ".json5", ".toml", ".properties", ".yaml", ".yml", ".cfg", ".txt"
    );

    public static final Set<String> DEFAULT_BLOCKED_DIRS = Set.of(
            "kubejs", "scripts", "mods", "saves", "crash-reports", "logs", "libraries", ".git"
    );

    public static final Set<String> DEFAULT_BLOCKED_EXTENSIONS = Set.of(
            ".jar", ".class", ".exe", ".dll", ".so", ".dylib", ".sh", ".bat", ".cmd", ".ps1", ".js", ".ts", ".py"
    );

    private PathSafety() {
    }

    public static Path resolveSafeRelative(Path gameDir, String relativePath) throws IOException {
        return resolveSafeRelative(gameDir, relativePath, List.of(), List.of());
    }

    public static Path resolveSafeRelative(
            Path gameDir,
            String relativePath,
            List<String> extraBlockedDirs,
            List<String> extraBlockedExtensions
    ) throws IOException {
        Objects.requireNonNull(gameDir, "gameDir");
        if (relativePath == null || relativePath.isBlank()) {
            throw new IllegalArgumentException("Path must not be empty");
        }
        if (relativePath.indexOf('\0') >= 0 || relativePath.indexOf('\\') >= 0) {
            throw new IllegalArgumentException("Invalid characters in relative path: " + relativePath);
        }
        if (relativePath.startsWith("/") || (relativePath.length() >= 2 && relativePath.charAt(1) == ':')) {
            throw new IllegalArgumentException("Absolute paths are not allowed: " + relativePath);
        }

        Path base = gameDir.toAbsolutePath().normalize();
        if (Files.exists(base)) {
            base = base.toRealPath();
        }

        String[] segments = relativePath.split("/");
        Path current = base;
        for (int i = 0; i < segments.length; i++) {
            String seg = segments[i];
            if (seg.isEmpty() || ".".equals(seg) || "..".equals(seg)) {
                throw new IllegalArgumentException("Unsafe path segment '" + seg + "' in " + relativePath);
            }
            String lower = seg.toLowerCase(Locale.ROOT);
            if (i == 0 && (DEFAULT_BLOCKED_DIRS.contains(lower) || extraBlockedDirs.contains(lower))) {
                throw new IllegalArgumentException("Blocked directory '" + seg + "' in " + relativePath);
            }
            current = current.resolve(seg);
            if (Files.exists(current) && Files.isSymbolicLink(current)) {
                throw new IllegalArgumentException("Symbolic links are disallowed: " + current);
            }
        }

        Path normalized = current.normalize();
        if (!normalized.startsWith(base)) {
            throw new IllegalArgumentException("Path escapes game directory: " + relativePath);
        }
        if (Files.exists(normalized)) {
            Path real = normalized.toRealPath();
            if (!real.startsWith(base)) {
                throw new IllegalArgumentException("Real path escapes game directory: " + relativePath);
            }
        }

        String fileName = normalized.getFileName().toString().toLowerCase(Locale.ROOT);
        for (String blockedExt : DEFAULT_BLOCKED_EXTENSIONS) {
            if (fileName.endsWith(blockedExt)) {
                throw new IllegalArgumentException("Blocked file extension: " + fileName);
            }
        }
        for (String blockedExt : extraBlockedExtensions) {
            if (fileName.endsWith(blockedExt.toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("Blocked file extension: " + fileName);
            }
        }
        return normalized;
    }

    public static boolean isAllowedModConfigPath(String relativePath) {
        if (relativePath == null) {
            return false;
        }
        String normalized = relativePath.toLowerCase(Locale.ROOT);
        if (!normalized.startsWith("config/")) {
            return false;
        }
        for (String ext : ALLOWED_CONFIG_EXTENSIONS) {
            if (normalized.endsWith(ext)) {
                return true;
            }
        }
        return false;
    }

    public static void validatePayloadSize(byte[] bytes) {
        Objects.requireNonNull(bytes, "bytes");
        if (bytes.length > MAX_SYNCED_FILE_BYTES) {
            throw new IllegalArgumentException(
                    "File size " + bytes.length + " exceeds 512 KB cap (" + MAX_SYNCED_FILE_BYTES + " bytes)"
            );
        }
    }
}
