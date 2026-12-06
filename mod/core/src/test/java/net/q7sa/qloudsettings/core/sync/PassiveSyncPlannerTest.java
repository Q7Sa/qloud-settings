package net.q7sa.qloudsettings.core.sync;

import net.q7sa.qloudsettings.core.options.OptionsDocument;
import net.q7sa.qloudsettings.core.options.OptionsParser;
import net.q7sa.qloudsettings.core.registry.KeyRegistry;
import net.q7sa.qloudsettings.core.registry.ScopeOverrides;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PassiveSyncPlannerTest {
    @Test
    void separatesLiveAndLaunchDeferredGlobalKeysWhileIgnoringPerDevice() throws IOException {
        KeyRegistry registry = KeyRegistry.loadDefault();
        OptionsDocument current = OptionsParser.parse("""
                fov:0.0
                lang:en_us
                renderDistance:12
                tutorialStep:movement
                """);

        Map<String, String> remote = Map.of(
                "fov", "0.35",                // global, live -> apply now
                "lang", "fr_fr",              // global, resource_reload -> defer mid-game, apply at startup
                "renderDistance", "24",       // per_device -> ignored by passive auto-apply
                "tutorialStep", "none"        // never_sync -> ignored
        );

        PassiveSyncPlanner.PlanResult midGame = PassiveSyncPlanner.planRemoteApply(
                current, remote, registry, ScopeOverrides.empty(), false
        );
        assertEquals(Map.of("fov", "0.35"), midGame.applyNow());
        assertEquals(Map.of("lang", "fr_fr"), midGame.deferToNextLaunch());
        assertEquals("0.35", midGame.nextSyncedGlobal().get("fov"));
        assertFalse(midGame.nextSyncedGlobal().containsKey("renderDistance"));

        PassiveSyncPlanner.PlanResult startup = PassiveSyncPlanner.planRemoteApply(
                current, remote, registry, ScopeOverrides.empty(), true
        );
        assertEquals(Map.of("fov", "0.35", "lang", "fr_fr"), startup.applyNow());
        assertTrue(startup.deferToNextLaunch().isEmpty());
    }

    @Test
    void echoLoopGuardSuppressesUploadWhenSyncedGlobalKeysMatch() throws IOException {
        KeyRegistry registry = KeyRegistry.loadDefault();
        OptionsDocument applied = OptionsParser.parse("""
                fov:0.35
                renderDistance:12
                autoJump:false
                """);
        Map<String, String> lastSynced = PassiveSyncPlanner.extractGlobalSettings(
                applied, registry, ScopeOverrides.empty()
        );
        assertEquals(Map.of("autoJump", "false", "fov", "0.35"), lastSynced);

        // Changing a per-device key (renderDistance) does NOT trigger an upload
        OptionsDocument deviceOnlyChange = applied.withSetting("renderDistance", "16");
        assertFalse(PassiveSyncPlanner.shouldAutoUpload(
                deviceOnlyChange, lastSynced, registry, ScopeOverrides.empty()
        ));

        // Changing a global key (fov) DOES trigger an upload
        OptionsDocument userGlobalEdit = deviceOnlyChange.withSetting("fov", "0.5");
        assertTrue(PassiveSyncPlanner.shouldAutoUpload(
                userGlobalEdit, lastSynced, registry, ScopeOverrides.empty()
        ));
    }
}
