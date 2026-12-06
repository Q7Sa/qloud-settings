package net.q7sa.qloudsettings.core.diff;

import net.q7sa.qloudsettings.core.options.OptionsDocument;
import net.q7sa.qloudsettings.core.registry.KeyRegistry;
import net.q7sa.qloudsettings.core.registry.ScopeOverrides;
import net.q7sa.qloudsettings.core.registry.SettingScope;
import net.q7sa.qloudsettings.core.registry.ValidationResult;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Performs per-key 3-way merge across {@code base}, {@code local}, and {@code remote} documents,
 * validating untrusted remote values against {@link KeyRegistry} before applying them.
 */
public final class ThreeWayMerge {
    private ThreeWayMerge() {
    }

    public static MergeResult merge(
            OptionsDocument base,
            OptionsDocument local,
            OptionsDocument remote,
            KeyRegistry registry,
            Set<SettingScope> scopes,
            ScopeOverrides overrides
    ) {
        Objects.requireNonNull(base, "base");
        Objects.requireNonNull(local, "local");
        Objects.requireNonNull(remote, "remote");
        Objects.requireNonNull(registry, "registry");
        Objects.requireNonNull(scopes, "scopes");
        Objects.requireNonNull(overrides, "overrides");

        Map<String, String> baseMap = base.toMap();
        Map<String, String> localMap = local.toMap();
        Map<String, String> remoteMap = remote.toMap();

        Set<String> allKeys = new TreeSet<>();
        allKeys.addAll(baseMap.keySet());
        allKeys.addAll(localMap.keySet());
        allKeys.addAll(remoteMap.keySet());

        OptionsDocument merged = local;
        List<SettingChange> applied = new ArrayList<>();
        List<MergeConflict> conflicts = new ArrayList<>();
        Map<String, String> rejected = new LinkedHashMap<>();

        for (String key : allKeys) {
            SettingScope scope = registry.effectiveScope(key, overrides);
            if (scope == SettingScope.NEVER_SYNC || !scopes.contains(scope)) {
                continue;
            }

            String baseVal = baseMap.get(key);
            String localVal = localMap.get(key);
            String remoteVal = remoteMap.get(key);

            if (Objects.equals(baseVal, remoteVal) || Objects.equals(localVal, remoteVal)) {
                continue;
            }

            if (Objects.equals(baseVal, localVal)) {
                if (remoteVal == null) {
                    merged = merged.withoutSetting(key);
                    applied.add(new SettingChange(
                            SettingChange.ChangeType.REMOVED,
                            key,
                            localVal,
                            null,
                            scope,
                            registry.applyMode(key)
                    ));
                } else {
                    ValidationResult validation = registry.validate(key, remoteVal);
                    if (!validation.valid()) {
                        rejected.put(key, validation.reason());
                        continue;
                    }
                    merged = merged.withSetting(key, remoteVal);
                    applied.add(new SettingChange(
                            localVal == null ? SettingChange.ChangeType.ADDED : SettingChange.ChangeType.MODIFIED,
                            key,
                            localVal,
                            remoteVal,
                            scope,
                            registry.applyMode(key)
                    ));
                }
            } else {
                conflicts.add(new MergeConflict(key, baseVal, localVal, remoteVal, scope));
            }
        }

        return new MergeResult(merged, applied, conflicts, rejected);
    }
}
