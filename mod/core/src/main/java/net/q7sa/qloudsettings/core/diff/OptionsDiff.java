package net.q7sa.qloudsettings.core.diff;

import net.q7sa.qloudsettings.core.options.OptionsDocument;
import net.q7sa.qloudsettings.core.registry.ApplyMode;
import net.q7sa.qloudsettings.core.registry.KeyRegistry;
import net.q7sa.qloudsettings.core.registry.ScopeOverrides;
import net.q7sa.qloudsettings.core.registry.SettingScope;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Computes deterministic, scope-filtered diffs between two {@link OptionsDocument}s.
 */
public final class OptionsDiff {
    private OptionsDiff() {
    }

    public static List<SettingChange> diff(
            OptionsDocument before,
            OptionsDocument after,
            KeyRegistry registry,
            Set<SettingScope> scopes,
            ScopeOverrides overrides
    ) {
        Objects.requireNonNull(before, "before");
        Objects.requireNonNull(after, "after");
        Objects.requireNonNull(registry, "registry");
        Objects.requireNonNull(scopes, "scopes");
        Objects.requireNonNull(overrides, "overrides");

        Map<String, String> beforeMap = before.toMap();
        Map<String, String> afterMap = after.toMap();

        Set<String> allKeys = new TreeSet<>();
        allKeys.addAll(beforeMap.keySet());
        allKeys.addAll(afterMap.keySet());

        List<SettingChange> changes = new ArrayList<>();
        for (String key : allKeys) {
            SettingScope scope = registry.effectiveScope(key, overrides);
            if (scope == SettingScope.NEVER_SYNC || !scopes.contains(scope)) {
                continue;
            }
            String oldVal = beforeMap.get(key);
            String newVal = afterMap.get(key);
            if (Objects.equals(oldVal, newVal)) {
                continue;
            }
            ApplyMode applyMode = registry.applyMode(key);
            if (oldVal == null) {
                changes.add(new SettingChange(SettingChange.ChangeType.ADDED, key, null, newVal, scope, applyMode));
            } else if (newVal == null) {
                changes.add(new SettingChange(SettingChange.ChangeType.REMOVED, key, oldVal, null, scope, applyMode));
            } else {
                changes.add(new SettingChange(SettingChange.ChangeType.MODIFIED, key, oldVal, newVal, scope, applyMode));
            }
        }
        return List.copyOf(changes);
    }
}
