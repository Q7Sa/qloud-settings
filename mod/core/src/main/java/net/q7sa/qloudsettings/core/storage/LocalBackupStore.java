package net.q7sa.qloudsettings.core.storage;

import net.q7sa.qloudsettings.core.json.MiniJson;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Automatic rolling local backup store under {@code config/qloudsettings/backups/},
 * keeping the latest {@value #MAX_BACKUPS} snapshots before profile applies or restores.
 */
public final class LocalBackupStore {
    public static final int MAX_BACKUPS = 10;

    private final Path backupsDir;

    public record BackupEntry(
            String id,
            Instant createdAt,
            String reason,
            String optionsTxt,
            Map<String, String> modConfigs
    ) {
        public BackupEntry {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(createdAt, "createdAt");
            Objects.requireNonNull(reason, "reason");
            Objects.requireNonNull(optionsTxt, "optionsTxt");
            modConfigs = modConfigs == null ? Map.of() : Map.copyOf(modConfigs);
        }
    }

    public LocalBackupStore(Path backupsDir) {
        this.backupsDir = Objects.requireNonNull(backupsDir, "backupsDir");
    }

    public static LocalBackupStore forGameDir(Path gameDir) {
        return new LocalBackupStore(gameDir.resolve("config").resolve("qloudsettings").resolve("backups"));
    }

    public BackupEntry createBackup(String reason, String optionsTxt, Map<String, String> modConfigs) throws IOException {
        Files.createDirectories(backupsDir);
        Instant now = Instant.now();
        String safeId = String.format("backup-%013d-%06d", now.toEpochMilli(), System.nanoTime() % 1_000_000L);
        BackupEntry entry = new BackupEntry(safeId, now, reason, optionsTxt, modConfigs);

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("id", entry.id());
        root.put("createdAt", entry.createdAt().toString());
        root.put("reason", entry.reason());
        root.put("optionsTxt", entry.optionsTxt());
        root.put("modConfigs", entry.modConfigs());

        AtomicFileWriter.writeString(backupsDir.resolve(safeId + ".json"), MiniJson.stringify(root));
        pruneOldBackups();
        return entry;
    }

    public List<BackupEntry> listBackups() throws IOException {
        if (!Files.isDirectory(backupsDir)) {
            return List.of();
        }
        List<Path> files;
        try (var stream = Files.list(backupsDir)) {
            files = stream
                    .filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".json"))
                    .sorted(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed())
                    .toList();
        }
        List<BackupEntry> entries = new ArrayList<>(files.size());
        for (Path file : files) {
            entries.add(readBackup(file));
        }
        return List.copyOf(entries);
    }

    public BackupEntry getBackup(String id) throws IOException {
        Path file = backupsDir.resolve(id + ".json");
        if (!Files.isRegularFile(file)) {
            throw new IOException("Backup not found: " + id);
        }
        return readBackup(file);
    }

    @SuppressWarnings("unchecked")
    private static BackupEntry readBackup(Path file) throws IOException {
        String raw = Files.readString(file, StandardCharsets.UTF_8);
        Map<String, Object> root = MiniJson.parseObject(raw);
        String id = (String) root.get("id");
        Instant createdAt = Instant.parse((String) root.get("createdAt"));
        String reason = (String) root.get("reason");
        String optionsTxt = (String) root.get("optionsTxt");
        Map<String, String> modConfigs = new LinkedHashMap<>();
        if (root.get("modConfigs") instanceof Map<?, ?> mcMap) {
            for (Map.Entry<?, ?> e : mcMap.entrySet()) {
                modConfigs.put(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
            }
        }
        return new BackupEntry(id, createdAt, reason, optionsTxt, modConfigs);
    }

    private void pruneOldBackups() throws IOException {
        List<Path> files;
        try (var stream = Files.list(backupsDir)) {
            files = stream
                    .filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".json"))
                    .sorted(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed())
                    .toList();
        }
        for (int i = MAX_BACKUPS; i < files.size(); i++) {
            Files.deleteIfExists(files.get(i));
        }
    }
}
