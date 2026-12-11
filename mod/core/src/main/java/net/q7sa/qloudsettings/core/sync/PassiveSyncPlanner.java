package net.q7sa.qloudsettings.core.sync;

import net.q7sa.qloudsettings.core.diff.MergeConflict;
import net.q7sa.qloudsettings.core.diff.MergeResult;
import net.q7sa.qloudsettings.core.diff.SettingChange;
import net.q7sa.qloudsettings.core.diff.ThreeWayMerge;
import net.q7sa.qloudsettings.core.options.OptionsDocument;
import net.q7sa.qloudsettings.core.options.OptionsParser;
import net.q7sa.qloudsettings.core.registry.ApplyMode;
import net.q7sa.qloudsettings.core.registry.KeyRegistry;
import net.q7sa.qloudsettings.core.registry.ScopeOverrides;
import net.q7sa.qloudsettings.core.registry.SettingScope;

import java.time.Instant;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Pure-Java planning logic for passive sync (§2):
 * - Extracts canonical {@code global} settings for echo-loop comparison
 * - Performs 3-way merge against {@code lastSyncedGlobalSettings} so local edits are never clobbered
 * - Separates live-safe remote changes from reload/restart changes deferred until next launch
 */
public final class PassiveSyncPlanner {
    private PassiveSyncPlanner() {
    }

    public record PlanResult(
            Map<String, String> applyNow,
            Map<String, String> deferToNextLaunch,
            Map<String, String> nextSyncedGlobal,
            Map<String, String> keptLocalChanges,
            int conflictCount,
            int remoteWonConflicts,
            int localWonConflicts
    ) {
        public PlanResult(
                Map<String, String> applyNow,
                Map<String, String> deferToNextLaunch,
                Map<String, String> nextSyncedGlobal
        ) {
            this(applyNow, deferToNextLaunch, nextSyncedGlobal, Map.of(), 0, 0, 0);
        }
    }

    /**
     * Extracts sorted, validated {@code global}-scoped settings from {@code doc}.
     */
    public static Map<String, String> extractGlobalSettings(
            OptionsDocument doc,
            KeyRegistry registry,
            ScopeOverrides overrides
    ) {
        Objects.requireNonNull(doc, "doc");
        Objects.requireNonNull(registry, "registry");
        Objects.requireNonNull(overrides, "overrides");

        Map<String, String> out = new TreeMap<>();
        for (Map.Entry<String, String> entry : doc.toMap().entrySet()) {
            String key = entry.getKey();
            String val = entry.getValue();
            if (registry.effectiveScope(key, overrides) != SettingScope.GLOBAL) {
                continue;
            }
            if (registry.validate(key, val).valid()) {
                out.put(key, val);
            }
        }
        return Map.copyOf(out);
    }

    /**
     * Echo-loop guard: returns {@code true} only when the local document's synced global settings
     * differ from {@code lastSyncedGlobal}.
     */
    public static boolean shouldAutoUpload(
            OptionsDocument current,
            Map<String, String> lastSyncedGlobal,
            KeyRegistry registry,
            ScopeOverrides overrides
    ) {
        Map<String, String> currentGlobal = extractGlobalSettings(current, registry, overrides);
        Map<String, String> baseline = lastSyncedGlobal == null ? Map.of() : new TreeMap<>(lastSyncedGlobal);
        return !currentGlobal.equals(baseline);
    }

    /**
     * Legacy overload treating all differing remote keys as newer than local (e.g. direct/queued apply).
     */
    public static PlanResult planRemoteApply(
            OptionsDocument current,
            Map<String, String> remoteSettings,
            KeyRegistry registry,
            ScopeOverrides overrides,
            boolean startupPhase
    ) {
        return planRemoteApply(
                current,
                Map.of(),
                remoteSettings,
                Instant.now(),
                null,
                registry,
                overrides,
                startupPhase
        );
    }

    /**
     * Plans how an incoming remote snapshot's settings should be applied using 3-way merge across
     * {@code baseGlobal} ({@code lastSyncedGlobalSettings}), {@code current}, and {@code remoteSettings}:
     * <ul>
     *   <li>{@code remote == base}: local edit is preserved in {@code keptLocalChanges} so cloud catches up.</li>
     *   <li>{@code local == base}: remote edit is scheduled into {@code applyNow} or {@code deferToNextLaunch}.</li>
     *   <li>Both changed: newest edit wins by comparing {@code remoteCreatedAt} vs {@code localEditedAt}.</li>
     * </ul>
     */
    public static PlanResult planRemoteApply(
            OptionsDocument current,
            Map<String, String> baseGlobal,
            Map<String, String> remoteSettings,
            Instant remoteCreatedAt,
            Instant localEditedAt,
            KeyRegistry registry,
            ScopeOverrides overrides,
            boolean startupPhase
    ) {
        Objects.requireNonNull(current, "current");
        Objects.requireNonNull(remoteSettings, "remoteSettings");
        Objects.requireNonNull(registry, "registry");
        Objects.requireNonNull(overrides, "overrides");

        Map<String, String> baseMap = baseGlobal == null ? Map.of() : baseGlobal;
        OptionsDocument baseDoc = toOptionsDocument(baseMap);
        OptionsDocument remoteDoc = toOptionsDocument(remoteSettings);

        MergeResult merge = ThreeWayMerge.merge(
                baseDoc,
                current,
                remoteDoc,
                registry,
                EnumSet.of(SettingScope.GLOBAL),
                overrides
        );

        Map<String, String> currentGlobal = extractGlobalSettings(current, registry, overrides);
        Map<String, String> applyNow = new LinkedHashMap<>();
        Map<String, String> defer = new LinkedHashMap<>();
        Map<String, String> keptLocalChanges = new LinkedHashMap<>();
        Map<String, String> nextSyncedGlobal = new TreeMap<>(currentGlobal);

        // 1. Clean remote-only changes (local == base, remote != base)
        for (SettingChange change : merge.appliedChanges()) {
            if (change.type() == SettingChange.ChangeType.REMOVED || change.newValue() == null) {
                continue;
            }
            if (change.applyMode() == ApplyMode.NEVER_APPLY) {
                continue;
            }
            scheduleRemoteValue(
                    change.key(),
                    change.newValue(),
                    current.get(change.key()).orElse(null),
                    change.applyMode(),
                    startupPhase,
                    applyNow,
                    defer,
                    nextSyncedGlobal
            );
        }

        // 2. Real conflicts (both local and remote changed since base): newest edit wins
        int conflictCount = 0;
        int remoteWon = 0;
        int localWon = 0;
        for (MergeConflict conflict : merge.conflicts()) {
            String key = conflict.key();
            ApplyMode mode = registry.applyMode(key);
            if (mode == ApplyMode.NEVER_APPLY) {
                continue;
            }
            String remoteVal = conflict.remoteValue();
            if (remoteVal == null || !registry.validate(key, remoteVal).valid()) {
                continue;
            }
            conflictCount++;
            boolean remoteWins = (localEditedAt == null)
                    || (remoteCreatedAt != null && remoteCreatedAt.isAfter(localEditedAt));
            if (remoteWins) {
                remoteWon++;
                scheduleRemoteValue(
                        key,
                        remoteVal,
                        conflict.localValue(),
                        mode,
                        startupPhase,
                        applyNow,
                        defer,
                        nextSyncedGlobal
                );
            } else {
                localWon++;
                if (conflict.localValue() != null) {
                    keptLocalChanges.put(key, conflict.localValue());
                }
                // Record what the cloud currently holds so catch-up upload detects the winning local value.
                nextSyncedGlobal.put(key, remoteVal);
            }
        }

        // 3. Local-only edits where remote == base (or key added locally before ever synced): keep local!
        TreeSet<String> candidateKeys = new TreeSet<>(currentGlobal.keySet());
        candidateKeys.addAll(baseMap.keySet());
        for (String key : candidateKeys) {
            if (registry.effectiveScope(key, overrides) != SettingScope.GLOBAL
                    || registry.applyMode(key) == ApplyMode.NEVER_APPLY) {
                continue;
            }
            String localVal = currentGlobal.get(key);
            String baseVal = baseMap.get(key);
            String remoteVal = remoteSettings.get(key);
            if (Objects.equals(remoteVal, baseVal) && !Objects.equals(localVal, baseVal)) {
                if (localVal != null) {
                    keptLocalChanges.put(key, localVal);
                }
                if (baseVal != null && registry.validate(key, baseVal).valid()) {
                    nextSyncedGlobal.put(key, baseVal);
                } else {
                    nextSyncedGlobal.remove(key);
                }
            }
        }

        return new PlanResult(
                Map.copyOf(applyNow),
                Map.copyOf(defer),
                Map.copyOf(nextSyncedGlobal),
                Map.copyOf(keptLocalChanges),
                conflictCount,
                remoteWon,
                localWon
        );
    }

    private static void scheduleRemoteValue(
            String key,
            String remoteVal,
            String localVal,
            ApplyMode mode,
            boolean startupPhase,
            Map<String, String> applyNow,
            Map<String, String> defer,
            Map<String, String> nextSyncedGlobal
    ) {
        if (startupPhase || mode == ApplyMode.LIVE) {
            applyNow.put(key, remoteVal);
            nextSyncedGlobal.put(key, remoteVal);
        } else {
            defer.put(key, remoteVal);
            if (localVal != null) {
                nextSyncedGlobal.put(key, localVal);
            } else {
                nextSyncedGlobal.remove(key);
            }
        }
    }

    private static OptionsDocument toOptionsDocument(Map<String, String> map) {
        if (map == null || map.isEmpty()) {
            return OptionsDocument.empty();
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : map.entrySet()) {
            sb.append(entry.getKey()).append(':').append(entry.getValue()).append('\n');
        }
        return OptionsParser.parse(sb.toString());
    }
}
