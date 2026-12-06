package net.q7sa.qloudsettings.core.storage;

import net.q7sa.qloudsettings.core.registry.SettingScope;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Named settings profile stored locally and/or synced encrypted to the cloud.
 */
public record LocalProfile(
        String id,
        String name,
        String description,
        Instant createdAt,
        Instant updatedAt,
        int dataVersion,
        Map<String, String> settings,
        Map<String, SettingScope> scopeOverrides,
        Map<String, String> modConfigs,
        Map<String, String> modVersions,
        List<ProfileSnapshotMeta> history
) {
    public record ProfileSnapshotMeta(
            String snapshotId,
            Instant createdAt,
            String summary,
            Map<String, String> settings,
            Map<String, String> modConfigs
    ) {
        public ProfileSnapshotMeta {
            Objects.requireNonNull(snapshotId, "snapshotId");
            Objects.requireNonNull(createdAt, "createdAt");
            summary = summary == null ? "" : summary;
            settings = settings == null ? Map.of() : Map.copyOf(settings);
            modConfigs = modConfigs == null ? Map.of() : Map.copyOf(modConfigs);
        }
    }

    public LocalProfile {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        description = description == null ? "" : description;
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        settings = settings == null ? Map.of() : Map.copyOf(settings);
        scopeOverrides = scopeOverrides == null ? Map.of() : Map.copyOf(scopeOverrides);
        modConfigs = modConfigs == null ? Map.of() : Map.copyOf(modConfigs);
        modVersions = modVersions == null ? Map.of() : Map.copyOf(modVersions);
        history = history == null ? List.of() : List.copyOf(history);
    }
}
