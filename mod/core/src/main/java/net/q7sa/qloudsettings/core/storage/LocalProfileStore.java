package net.q7sa.qloudsettings.core.storage;

import net.q7sa.qloudsettings.core.json.MiniJson;
import net.q7sa.qloudsettings.core.registry.SettingScope;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Persists named {@link LocalProfile} records atomically under {@code config/qloudsettings/profiles/}.
 */
public final class LocalProfileStore {
    public static final int MAX_LOCAL_HISTORY = 50;
    public static final int MAX_ID_LENGTH = 64;
    private final Path profilesDir;

    public LocalProfileStore(Path profilesDir) {
        this.profilesDir = Objects.requireNonNull(profilesDir, "profilesDir");
    }

    public static LocalProfileStore forGameDir(Path gameDir) {
        return new LocalProfileStore(gameDir.resolve("config").resolve("qloudsettings").resolve("profiles"));
    }

    public List<LocalProfile> listProfiles() throws IOException {
        if (!Files.isDirectory(profilesDir)) {
            return List.of();
        }
        List<Path> files;
        try (var stream = Files.list(profilesDir)) {
            files = stream
                    .filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".json"))
                    .toList();
        }
        List<LocalProfile> profiles = new ArrayList<>(files.size());
        for (Path file : files) {
            profiles.add(migrateFileIfNeeded(file));
        }
        profiles.sort(Comparator.comparing(LocalProfile::updatedAt).reversed().thenComparing(LocalProfile::name));
        return List.copyOf(profiles);
    }

    public Optional<LocalProfile> getProfile(String id) throws IOException {
        Path file = profileFile(id);
        if (Files.isRegularFile(file)) {
            return Optional.of(migrateFileIfNeeded(file));
        }
        Path legacyFile = profilesDir.resolve(legacySanitizeId(id) + ".json");
        if (!legacyFile.equals(file) && Files.isRegularFile(legacyFile)) {
            return Optional.of(migrateFileIfNeeded(legacyFile));
        }
        return Optional.empty();
    }

    public LocalProfile saveProfile(LocalProfile profile) throws IOException {
        Objects.requireNonNull(profile, "profile");
        Files.createDirectories(profilesDir);

        List<LocalProfile.ProfileSnapshotMeta> trimmedHistory = profile.history();
        if (trimmedHistory.size() > MAX_LOCAL_HISTORY) {
            trimmedHistory = trimmedHistory.subList(trimmedHistory.size() - MAX_LOCAL_HISTORY, trimmedHistory.size());
        }
        LocalProfile normalized = new LocalProfile(
                sanitizeId(profile.id()),
                profile.name(),
                profile.description(),
                profile.createdAt(),
                profile.updatedAt(),
                profile.dataVersion(),
                profile.settings(),
                profile.scopeOverrides(),
                profile.modConfigs(),
                profile.modVersions(),
                trimmedHistory
        );

        AtomicFileWriter.writeString(profileFile(normalized.id()), serialize(normalized));
        return normalized;
    }

    public LocalProfile saveSnapshot(
            String idOrNull,
            String name,
            String description,
            int dataVersion,
            Map<String, String> settings,
            Map<String, SettingScope> scopeOverrides,
            Map<String, String> modConfigs,
            Map<String, String> modVersions,
            String summary
    ) throws IOException {
        Instant now = Instant.now();
        String id = (idOrNull == null || idOrNull.isBlank()) ? slugify(name) : sanitizeId(idOrNull);
        Optional<LocalProfile> existing = getProfile(id);

        List<LocalProfile.ProfileSnapshotMeta> history = existing
                .map(p -> new ArrayList<>(p.history()))
                .orElseGet(ArrayList::new);

        String snapId = "snap-" + now.toEpochMilli() + "-" + UUID.randomUUID().toString().substring(0, 6);
        history.add(new LocalProfile.ProfileSnapshotMeta(snapId, now, summary, settings, modConfigs));

        LocalProfile updated = new LocalProfile(
                id,
                name,
                description,
                existing.map(LocalProfile::createdAt).orElse(now),
                now,
                dataVersion,
                settings,
                scopeOverrides,
                modConfigs,
                modVersions,
                history
        );
        return saveProfile(updated);
    }

    public boolean deleteProfile(String id) throws IOException {
        return Files.deleteIfExists(profileFile(id));
    }

    private Path profileFile(String id) {
        return profilesDir.resolve(sanitizeId(id) + ".json");
    }

    public static String sanitizeId(String id) {
        if (id == null) {
            return "profile";
        }
        String cleaned = id.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9_-]", "-")
                .replaceAll("^-+|-+$", "");
        if (cleaned.length() > MAX_ID_LENGTH) {
            cleaned = cleaned.substring(0, MAX_ID_LENGTH).replaceAll("-+$", "");
        }
        if (cleaned.isEmpty() || ".".equals(cleaned) || "..".equals(cleaned)) {
            return "profile";
        }
        return cleaned;
    }

    public static String slugify(String name) {
        String slug = (name == null ? "" : name).toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("^-+|-+$", "");
        if (slug.length() > MAX_ID_LENGTH) {
            slug = slug.substring(0, MAX_ID_LENGTH).replaceAll("-+$", "");
        }
        return slug.isEmpty() ? "profile-" + UUID.randomUUID().toString().substring(0, 6) : slug;
    }

    private static String legacySanitizeId(String id) {
        if (id == null) {
            return "profile";
        }
        String cleaned = id.replaceAll("[^a-zA-Z0-9._-]", "_");
        if (cleaned.isEmpty() || ".".equals(cleaned) || "..".equals(cleaned)) {
            return "profile";
        }
        return cleaned;
    }

    private LocalProfile migrateFileIfNeeded(Path file) throws IOException {
        LocalProfile raw = readProfile(file);
        String baseId = sanitizeId(raw.id());
        String currentName = file.getFileName().toString();
        String expectedName = baseId + ".json";
        if (baseId.equals(raw.id()) && expectedName.equals(currentName)) {
            return raw;
        }

        String finalId = baseId;
        int suffix = 2;
        Path target = profilesDir.resolve(finalId + ".json");
        while (Files.exists(target) && !isSameFileQuietly(file, target)) {
            finalId = suffixedId(baseId, "-" + suffix++);
            target = profilesDir.resolve(finalId + ".json");
        }

        LocalProfile migrated = new LocalProfile(
                finalId,
                raw.name(),
                raw.description(),
                raw.createdAt(),
                raw.updatedAt(),
                raw.dataVersion(),
                raw.settings(),
                raw.scopeOverrides(),
                raw.modConfigs(),
                raw.modVersions(),
                raw.history()
        );
        String json = serialize(migrated);
        if (isSameFileQuietly(file, target)) {
            if (!currentName.equals(finalId + ".json")) {
                Path tmp = profilesDir.resolve("." + finalId + ".migrate.tmp");
                AtomicFileWriter.writeString(tmp, json);
                Files.deleteIfExists(file);
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            } else {
                AtomicFileWriter.writeString(target, json);
            }
        } else {
            AtomicFileWriter.writeString(target, json);
            Files.deleteIfExists(file);
        }
        return migrated;
    }

    private static boolean isSameFileQuietly(Path a, Path b) {
        try {
            return Files.exists(a) && Files.exists(b) && Files.isSameFile(a, b);
        } catch (IOException e) {
            return false;
        }
    }

    private static String suffixedId(String baseId, String suffix) {
        int maxBase = Math.max(1, MAX_ID_LENGTH - suffix.length());
        String head = baseId.length() > maxBase ? baseId.substring(0, maxBase).replaceAll("-+$", "") : baseId;
        if (head.isEmpty()) {
            head = "p";
        }
        return head + suffix;
    }

    private static String serialize(LocalProfile p) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("id", p.id());
        root.put("name", p.name());
        root.put("description", p.description());
        root.put("createdAt", p.createdAt().toString());
        root.put("updatedAt", p.updatedAt().toString());
        root.put("dataVersion", p.dataVersion());
        root.put("settings", p.settings());

        Map<String, String> scopes = new LinkedHashMap<>();
        for (Map.Entry<String, SettingScope> e : p.scopeOverrides().entrySet()) {
            scopes.put(e.getKey(), e.getValue().wireName());
        }
        root.put("scopeOverrides", scopes);
        root.put("modConfigs", p.modConfigs());
        root.put("modVersions", p.modVersions());

        List<Map<String, Object>> historyList = new ArrayList<>(p.history().size());
        for (LocalProfile.ProfileSnapshotMeta snap : p.history()) {
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("snapshotId", snap.snapshotId());
            s.put("createdAt", snap.createdAt().toString());
            s.put("summary", snap.summary());
            s.put("settings", snap.settings());
            s.put("modConfigs", snap.modConfigs());
            historyList.add(s);
        }
        root.put("history", historyList);
        return MiniJson.stringify(root);
    }

    @SuppressWarnings("unchecked")
    private static LocalProfile readProfile(Path file) throws IOException {
        Map<String, Object> root = MiniJson.parseObject(Files.readString(file, StandardCharsets.UTF_8));
        String id = (String) root.get("id");
        String name = (String) root.get("name");
        String description = (String) root.getOrDefault("description", "");
        Instant createdAt = Instant.parse((String) root.get("createdAt"));
        Instant updatedAt = Instant.parse((String) root.get("updatedAt"));
        int dataVersion = root.get("dataVersion") instanceof Number n ? n.intValue() : 0;

        Map<String, String> settings = readStringMap(root.get("settings"));
        Map<String, SettingScope> scopeOverrides = new LinkedHashMap<>();
        if (root.get("scopeOverrides") instanceof Map<?, ?> scMap) {
            for (Map.Entry<?, ?> e : scMap.entrySet()) {
                scopeOverrides.put(String.valueOf(e.getKey()), SettingScope.fromWire(String.valueOf(e.getValue())));
            }
        }
        Map<String, String> modConfigs = readStringMap(root.get("modConfigs"));
        Map<String, String> modVersions = readStringMap(root.get("modVersions"));

        List<LocalProfile.ProfileSnapshotMeta> history = new ArrayList<>();
        if (root.get("history") instanceof List<?> list) {
            for (Object item : list) {
                Map<String, Object> s = (Map<String, Object>) item;
                history.add(new LocalProfile.ProfileSnapshotMeta(
                        (String) s.get("snapshotId"),
                        Instant.parse((String) s.get("createdAt")),
                        (String) s.getOrDefault("summary", ""),
                        readStringMap(s.get("settings")),
                        readStringMap(s.get("modConfigs"))
                ));
            }
        }

        return new LocalProfile(
                id, name, description, createdAt, updatedAt, dataVersion,
                settings, scopeOverrides, modConfigs, modVersions, history
        );
    }

    private static Map<String, String> readStringMap(Object raw) {
        Map<String, String> result = new LinkedHashMap<>();
        if (raw instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> e : map.entrySet()) {
                result.put(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
            }
        }
        return result;
    }
}
