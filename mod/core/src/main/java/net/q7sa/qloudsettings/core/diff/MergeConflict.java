package net.q7sa.qloudsettings.core.diff;

import net.q7sa.qloudsettings.core.registry.SettingScope;

import java.util.Objects;

/**
 * Conflict detected during per-key 3-way merge when both local and remote modified the same key differently.
 */
public record MergeConflict(
        String key,
        String baseValue,
        String localValue,
        String remoteValue,
        SettingScope scope
) {
    public MergeConflict {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(scope, "scope");
    }
}
