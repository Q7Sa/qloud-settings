package net.q7sa.qloudsettings.core.registry;

import java.util.Map;
import java.util.Optional;

/**
 * Per-key scope overrides supplied by a user profile.
 */
public final class ScopeOverrides {
    private static final ScopeOverrides EMPTY = new ScopeOverrides(Map.of());
    private final Map<String, SettingScope> overrides;

    private ScopeOverrides(Map<String, SettingScope> overrides) {
        this.overrides = Map.copyOf(overrides);
    }

    public static ScopeOverrides empty() {
        return EMPTY;
    }

    public static ScopeOverrides of(Map<String, SettingScope> overrides) {
        if (overrides == null || overrides.isEmpty()) {
            return EMPTY;
        }
        return new ScopeOverrides(overrides);
    }

    public Optional<SettingScope> get(String key) {
        return Optional.ofNullable(overrides.get(key));
    }

    public Map<String, SettingScope> asMap() {
        return overrides;
    }
}
