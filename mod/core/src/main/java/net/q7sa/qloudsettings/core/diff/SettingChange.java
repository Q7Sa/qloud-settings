package net.q7sa.qloudsettings.core.diff;

import net.q7sa.qloudsettings.core.registry.ApplyMode;
import net.q7sa.qloudsettings.core.registry.SettingScope;

import java.util.Objects;

/**
 * Single setting delta between two {@code options.txt} documents.
 */
public record SettingChange(
        ChangeType type,
        String key,
        String oldValue,
        String newValue,
        SettingScope scope,
        ApplyMode applyMode
) {
    public enum ChangeType {
        ADDED("added"),
        MODIFIED("modified"),
        REMOVED("removed");

        private final String wireName;

        ChangeType(String wireName) {
            this.wireName = wireName;
        }

        public String wireName() {
            return wireName;
        }
    }

    public SettingChange {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(applyMode, "applyMode");
    }
}
