package net.q7sa.qloudsettings.core.sync;

import net.q7sa.qloudsettings.core.options.OptionsDocument;
import net.q7sa.qloudsettings.core.registry.ApplyMode;
import net.q7sa.qloudsettings.core.registry.KeyRegistry;
import net.q7sa.qloudsettings.core.registry.ScopeOverrides;
import net.q7sa.qloudsettings.core.registry.SettingScope;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Pure-Java planning logic for passive sync (§2):
 * - Extracts canonical {@code global} settings for echo-loop comparison
 * - Separates live-safe remote changes from reload/restart changes deferred until next launch
 */
public final class PassiveSyncPlanner {
    private PassiveSyncPlanner() {
    }

    public record PlanResult(
            Map<String, String> applyNow,
            Map<String, String> deferToNextLaunch,
            Map<String, String> nextSyncedGlobal
    ) {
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
     * Plans how an incoming remote snapshot's settings should be applied:
     * only {@code global} keys are considered; mid-game updates apply {@code LIVE} keys now and
     * defer {@code RESOURCE_RELOAD}/{@code RESTART_REQUIRED} keys until next launch, whereas
     * {@code startupPhase == true} applies all three before the TitleScreen opens.
     */
    public static PlanResult planRemoteApply(
            OptionsDocument current,
            Map<String, String> remoteSettings,
            KeyRegistry registry,
            ScopeOverrides overrides,
            boolean startupPhase
    ) {
        Objects.requireNonNull(current, "current");
        Objects.requireNonNull(remoteSettings, "remoteSettings");
        Objects.requireNonNull(registry, "registry");
        Objects.requireNonNull(overrides, "overrides");

        Map<String, String> applyNow = new LinkedHashMap<>();
        Map<String, String> defer = new LinkedHashMap<>();
        Map<String, String> nextSyncedGlobal = new TreeMap<>(extractGlobalSettings(current, registry, overrides));

        for (Map.Entry<String, String> entry : remoteSettings.entrySet()) {
            String key = entry.getKey();
            String remoteVal = entry.getValue();
            if (registry.effectiveScope(key, overrides) != SettingScope.GLOBAL) {
                continue;
            }
            if (!registry.validate(key, remoteVal).valid()) {
                continue;
            }
            ApplyMode mode = registry.applyMode(key);
            if (mode == ApplyMode.NEVER_APPLY) {
                continue;
            }
            String localVal = current.get(key).orElse(null);
            if (remoteVal.equals(localVal)) {
                nextSyncedGlobal.put(key, remoteVal);
                continue;
            }
            if (startupPhase || mode == ApplyMode.LIVE) {
                applyNow.put(key, remoteVal);
                nextSyncedGlobal.put(key, remoteVal);
            } else {
                defer.put(key, remoteVal);
            }
        }

        return new PlanResult(Map.copyOf(applyNow), Map.copyOf(defer), Map.copyOf(nextSyncedGlobal));
    }
}
