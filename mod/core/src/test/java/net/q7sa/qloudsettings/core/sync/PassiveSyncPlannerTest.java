package net.q7sa.qloudsettings.core.sync;

import net.q7sa.qloudsettings.core.options.OptionsDocument;
import net.q7sa.qloudsettings.core.options.OptionsParser;
import net.q7sa.qloudsettings.core.registry.KeyRegistry;
import net.q7sa.qloudsettings.core.registry.ScopeOverrides;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Instant;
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
                guiScale:3
                tutorialStep:movement
                """);

        Map<String, String> remote = Map.of(
                "fov", "0.35",                // global, live -> apply now
                "lang", "fr_fr",              // global, resource_reload -> defer mid-game, apply at startup
                "renderDistance", "24",       // per_device -> ignored by passive auto-apply
                "guiScale", "4",              // per_device -> ignored by passive auto-apply
                "tutorialStep", "none"        // never_sync -> ignored
        );

        PassiveSyncPlanner.PlanResult midGame = PassiveSyncPlanner.planRemoteApply(
                current, remote, registry, ScopeOverrides.empty(), false
        );
        assertEquals(Map.of("fov", "0.35"), midGame.applyNow());
        assertEquals(Map.of("lang", "fr_fr"), midGame.deferToNextLaunch());
        assertEquals("0.35", midGame.nextSyncedGlobal().get("fov"));
        assertFalse(midGame.nextSyncedGlobal().containsKey("renderDistance"));
        assertFalse(midGame.nextSyncedGlobal().containsKey("guiScale"));

        PassiveSyncPlanner.PlanResult startup = PassiveSyncPlanner.planRemoteApply(
                current, remote, registry, ScopeOverrides.empty(), true
        );
        assertEquals(Map.of("fov", "0.35", "lang", "fr_fr"), startup.applyNow());
        assertTrue(startup.deferToNextLaunch().isEmpty());
    }

    @Test
    void localMusicChangeAfterSnapshotIsNotRevertedByRemoteMatchingBase() throws IOException {
        KeyRegistry registry = KeyRegistry.loadDefault();
        Map<String, String> baseGlobal = Map.of(
                "fov", "0.0",
                "soundCategory_music", "1.0"
        );
        // Player changed fov (synced in snapshot), then turned music off locally right as the older snapshot came back
        OptionsDocument localCurrent = OptionsParser.parse("""
                fov:0.5
                soundCategory_music:0.0
                guiScale:3
                """);
        Map<String, String> remoteSettings = Map.of(
                "fov", "0.5",
                "soundCategory_music", "1.0",
                "guiScale", "4"
        );

        Instant remoteTime = Instant.parse("2026-12-12T00:00:00Z");
        Instant localEditTime = Instant.parse("2026-12-12T00:00:02Z");

        PassiveSyncPlanner.PlanResult plan = PassiveSyncPlanner.planRemoteApply(
                localCurrent, baseGlobal, remoteSettings, remoteTime, localEditTime,
                registry, ScopeOverrides.empty(), false
        );

        assertTrue(plan.applyNow().isEmpty(), "Older remote music=1.0 (equal to base) must not revert local music=0.0");
        assertTrue(plan.deferToNextLaunch().isEmpty());
        assertEquals("0.0", plan.keptLocalChanges().get("soundCategory_music"));
        assertEquals("1.0", plan.nextSyncedGlobal().get("soundCategory_music"));
        assertTrue(PassiveSyncPlanner.shouldAutoUpload(
                localCurrent, plan.nextSyncedGlobal(), registry, ScopeOverrides.empty()
        ), "Catch-up upload must trigger so cloud receives music=0.0");
    }

    @Test
    void conflictUsesNewerTimestampAndFreshInstanceAcceptsRemoteWithoutClobberingGuiScale() throws IOException {
        KeyRegistry registry = KeyRegistry.loadDefault();
        Map<String, String> baseGlobal = Map.of("fov", "0.0");
        OptionsDocument local = OptionsParser.parse("""
                fov:0.45
                guiScale:3
                """);
        Map<String, String> remote = Map.of(
                "fov", "0.8",
                "guiScale", "2"
        );

        // Newer local edit wins
        PassiveSyncPlanner.PlanResult localNewer = PassiveSyncPlanner.planRemoteApply(
                local, baseGlobal, remote,
                Instant.parse("2026-12-12T00:00:01Z"),
                Instant.parse("2026-12-12T00:00:05Z"),
                registry, ScopeOverrides.empty(), false
        );
        assertEquals(1, localNewer.conflictCount());
        assertEquals(1, localNewer.localWonConflicts());
        assertTrue(localNewer.applyNow().isEmpty());
        assertEquals("0.45", localNewer.keptLocalChanges().get("fov"));
        assertEquals("0.8", localNewer.nextSyncedGlobal().get("fov"));

        // Newer remote edit wins (and fresh instance with localEditedAt == null accepts remote)
        PassiveSyncPlanner.PlanResult remoteNewer = PassiveSyncPlanner.planRemoteApply(
                local, baseGlobal, remote,
                Instant.parse("2026-12-12T00:00:10Z"),
                Instant.parse("2026-12-12T00:00:05Z"),
                registry, ScopeOverrides.empty(), false
        );
        assertEquals(1, remoteNewer.conflictCount());
        assertEquals(1, remoteNewer.remoteWonConflicts());
        assertEquals(Map.of("fov", "0.8"), remoteNewer.applyNow());
        assertTrue(remoteNewer.keptLocalChanges().isEmpty());
        assertFalse(remoteNewer.applyNow().containsKey("guiScale"));

        // Fresh 2nd instance (base empty, localEditedAt null) receives remote settings without overwriting guiScale
        OptionsDocument freshInstance = OptionsParser.parse("fov:0.0\nguiScale:2\n");
        PassiveSyncPlanner.PlanResult bootstrap = PassiveSyncPlanner.planRemoteApply(
                freshInstance, Map.of(), remote,
                Instant.parse("2026-12-12T00:00:10Z"), null,
                registry, ScopeOverrides.empty(), true
        );
        assertEquals(Map.of("fov", "0.8"), bootstrap.applyNow());
        assertFalse(bootstrap.applyNow().containsKey("guiScale"));
    }

    @Test
    void toggleBackAndForthConvergesToRemoteStateWithoutDroppingRevert() throws IOException {
        KeyRegistry registry = KeyRegistry.loadDefault();

        // Step 1: A pushed music=1.0
        // Step 2: B sets music=0.0 and pushes; A applies music=0.0 so A's base & current are now music=0.0
        OptionsDocument aAfterStep2 = OptionsParser.parse("soundCategory_music:0.0\nfov:0.35\n");
        Map<String, String> aBaseAfterStep2 = PassiveSyncPlanner.extractGlobalSettings(
                aAfterStep2, registry, ScopeOverrides.empty()
        );

        // Step 3: B toggles music back to 1.0 (which matches what A originally pushed in step 1!) and pushes
        Map<String, String> bStep3Remote = Map.of("soundCategory_music", "1.0", "fov", "0.35");
        PassiveSyncPlanner.PlanResult plan = PassiveSyncPlanner.planRemoteApply(
                aAfterStep2, aBaseAfterStep2, bStep3Remote,
                Instant.parse("2026-12-12T00:02:00Z"), null,
                registry, ScopeOverrides.empty(), false
        );

        // A must apply music=1.0 cleanly instead of skipping it as "own content"
        assertEquals(Map.of("soundCategory_music", "1.0"), plan.applyNow());
        assertEquals("1.0", plan.nextSyncedGlobal().get("soundCategory_music"));
    }

    @Test
    void echoLoopGuardSuppressesUploadWhenSyncedGlobalKeysMatch() throws IOException {
        KeyRegistry registry = KeyRegistry.loadDefault();
        OptionsDocument applied = OptionsParser.parse("""
                fov:0.35
                renderDistance:12
                guiScale:3
                autoJump:false
                """);
        Map<String, String> lastSynced = PassiveSyncPlanner.extractGlobalSettings(
                applied, registry, ScopeOverrides.empty()
        );
        assertEquals(Map.of("autoJump", "false", "fov", "0.35"), lastSynced);

        // Changing per-device keys (renderDistance, guiScale) does NOT trigger an upload
        OptionsDocument deviceOnlyChange = applied
                .withSetting("renderDistance", "16")
                .withSetting("guiScale", "4");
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
