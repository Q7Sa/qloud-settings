package net.q7sa.qloudsettings;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import net.q7sa.qloudsettings.compat.McCompat;
import net.q7sa.qloudsettings.core.mods.KnownModsRegistry;
import net.q7sa.qloudsettings.core.registry.KeyRegistry;
import net.q7sa.qloudsettings.core.ui.OptionsButtonLayout;
import net.q7sa.qloudsettings.service.QloudService;
import net.q7sa.qloudsettings.ui.QloudFirstLaunchScreen;
import net.q7sa.qloudsettings.ui.QloudMainScreen;
import net.q7sa.qloudsettings.ui.QloudOptionsButton;
import net.q7sa.qloudsettings.ui.QloudPendingDeviceScreen;
import net.q7sa.qloudsettings.ui.QloudSyncActionButton;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;

/**
 * Client entrypoint for Qloud Settings.
 * Zero network activity occurs until the user explicitly links an account.
 */
public final class QloudSettingsClient implements ClientModInitializer {
    public static final String MOD_ID = "qloudsettings";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static QloudService service;
    private static boolean firstLaunchShownThisSession;
    private static volatile boolean pendingFirstLaunchScreen;

    @Override
    public void onInitializeClient() {
        try {
            KeyRegistry keyRegistry = KeyRegistry.loadDefault();
            KnownModsRegistry knownMods = KnownModsRegistry.loadDefault();
            service = new QloudService(McCompat.getGameDir(), keyRegistry, knownMods);
            LOGGER.info(
                    "Qloud Settings initialized (keys={}, knownMods={}, cloudLinked={})",
                    keyRegistry.keys().size(),
                    knownMods.mods().size(),
                    service.config().cloudLinked()
            );
        } catch (IOException e) {
            throw new IllegalStateException("Failed to initialize Qloud Settings", e);
        }

        // No keybinds on purpose (owner decision): Qloud is opened from the "Qloud Settings..." button
        // on the Options screen, so players don't get extra controls to manage.

        Runnable askApprovalToast = () -> McCompat.showToast(
                Component.translatable("qloudsettings.toast.remote_title"),
                Component.translatable("qloudsettings.toast.remote_body")
        );
        service.setPassiveToastCallback(msg -> McCompat.showToast(
                Component.translatable("qloudsettings.name"),
                Component.literal(msg)
        ));
        service.setPendingDeviceCallback(dev -> {
            McCompat.showToast(
                    Component.literal("New PC wants to join"),
                    Component.literal(dev.deviceName() + " · " + dev.fingerprint())
            );
            Minecraft mc = Minecraft.getInstance();
            mc.execute(() -> {
                Screen current = McCompat.getCurrentScreen();
                if (current instanceof TitleScreen) {
                    McCompat.setScreen(new QloudPendingDeviceScreen(current, service, dev));
                }
            });
        });
        service.runStartupSync(askApprovalToast);
        service.startSseIfLinked(askApprovalToast);

        ScreenEvents.AFTER_INIT.register((client, screen, scaledWidth, scaledHeight) -> {
            if (McCompat.isOptionsScreen(screen)) {
                // Remove prior Qloud buttons on this screen instance (26.x preserves widgets across resize).
                McCompat.removeScreenWidgets(screen,
                        w -> w instanceof QloudOptionsButton || w instanceof QloudSyncActionButton);
                var existing = McCompat.collectWidgetBounds(screen);
                // "Qloud Settings..." + [Push] + [Pull], placed as one group so nothing overlaps (8 px gaps).
                int gap = 8;
                int actionsW = 2 * (gap + QloudSyncActionButton.SIZE);
                OptionsButtonLayout.Placement placed = OptionsButtonLayout.choosePlacement(
                        scaledWidth, scaledHeight, existing, 114 + actionsW, 60 + actionsW, 20
                );
                int mainW = placed.width() - actionsW;
                Component label = placed.compact()
                        ? Component.translatable("qloudsettings.options_button.short")
                        : Component.translatable("qloudsettings.options_button");
                McCompat.addWidgetToScreen(
                        screen,
                        new QloudOptionsButton(
                                placed.x(),
                                placed.y(),
                                mainW,
                                placed.height(),
                                label,
                                () -> McCompat.setScreen(new QloudMainScreen(screen, service))
                        )
                );
                int nextX = placed.x() + mainW + gap;
                for (QloudService.SyncAction action : QloudService.SyncAction.values()) {
                    QloudSyncActionButton b = new QloudSyncActionButton(
                            nextX, placed.y(), action, () -> runSyncAction(screen, action, askApprovalToast)
                    );
                    b.active = !syncActionInFlight;
                    McCompat.setTooltip(b, Component.translatable(action == QloudService.SyncAction.PUSH
                            ? "qloudsettings.push.tooltip" : "qloudsettings.pull.tooltip"));
                    McCompat.addWidgetToScreen(screen, b);
                    nextX += QloudSyncActionButton.SIZE + gap;
                }
            } else if (screen instanceof TitleScreen
                    && !firstLaunchShownThisSession
                    && !service.config().firstLaunchCompleted()) {
                firstLaunchShownThisSession = true;
                // Never open a screen from here: the first TitleScreen init runs inside Minecraft's
                // constructor, and client.execute(...) runs inline on the render thread. On 26.2+
                // setScreenAndShow renders a frame immediately, before the framerate limiter exists ->
                // NPE + GPU surface left acquired = game never draws (friend's crash, 2026-12-12).
                // Open it on the first client tick instead, once the game is fully constructed.
                pendingFirstLaunchScreen = true;
            }
        });

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            tickInstantSync();
            if (!pendingFirstLaunchScreen) {
                return;
            }
            Screen current = McCompat.getCurrentScreen();
            if (current instanceof TitleScreen) {
                pendingFirstLaunchScreen = false;
                McCompat.setScreen(new QloudFirstLaunchScreen(current, service));
            } else if (current != null) {
                // The player already moved on (e.g. a mod opened another screen); don't hijack it.
                pendingFirstLaunchScreen = false;
            }
        });
    }

    private static volatile boolean syncActionInFlight;

    /** One-click Push / Pull from the Options screen; not linked yet → open Qloud so the player can enable sync. */
    private static void runSyncAction(Screen optionsScreen, QloudService.SyncAction action, Runnable askApprovalToast) {
        if (!service.config().isTrusted()) {
            McCompat.setScreen(new QloudMainScreen(optionsScreen, service));
            return;
        }
        // The FOV slider etc. only reach options.txt when the Options screen closes: save them first,
        // otherwise Push uploads the old values and Pull merges against stale ones.
        McCompat.saveOptionsNow();
        setSyncButtonsActive(false);
        service.syncNowAsync(action, askApprovalToast).whenComplete((result, err) -> Minecraft.getInstance().execute(() -> {
            setSyncButtonsActive(true);
            QloudService.SyncNowResult r = err != null ? QloudService.SyncNowResult.OFFLINE : result;
            boolean push = action == QloudService.SyncAction.PUSH;
            String key = switch (r) {
                case UPLOADED -> "qloudsettings.push.done";
                case UP_TO_DATE -> push ? "qloudsettings.push.up_to_date" : "qloudsettings.pull.up_to_date";
                case OFFLINE -> "qloudsettings.sync.offline";
                // DOWNLOADED: the apply step already showed "Synced N settings"; BUSY/NOT_LINKED: nothing to add.
                default -> null;
            };
            if (key != null) {
                McCompat.showToast(Component.translatable("qloudsettings.name"), Component.translatable(key));
            }
        }));
    }

    /** Greys out Push/Pull while one runs (also on buttons re-created by a resize meanwhile). */
    private static void setSyncButtonsActive(boolean active) {
        syncActionInFlight = !active;
        Screen current = McCompat.getCurrentScreen();
        if (current != null && McCompat.isOptionsScreen(current)) {
            for (var w : McCompat.getScreenWidgets(current)) {
                if (w instanceof QloudSyncActionButton b) {
                    b.active = active;
                }
            }
        }
    }

    // Instant sync: wait this long after the last setting change (e.g. slider drag) before saving + uploading.
    private static final long INSTANT_SYNC_QUIET_MS = 350L;
    private static volatile long lastOptionChangeMs;
    private static volatile boolean instantSavePending;

    /** Called from {@code OptionInstanceMixin} on every in-game setting change. */
    public static void onOptionValueChanged() {
        QloudService s = service;
        if (s == null || s.isOwnReloadInProgress()) {
            return;
        }
        lastOptionChangeMs = System.currentTimeMillis();
        instantSavePending = true;
    }

    private static void tickInstantSync() {
        if (!instantSavePending || System.currentTimeMillis() - lastOptionChangeMs < INSTANT_SYNC_QUIET_MS) {
            return;
        }
        instantSavePending = false;
        if (service != null && service.config().isTrusted() && service.config().autoSyncEnabled()
                && !service.isOwnReloadInProgress()) {
            // Writes options.txt now; the save hook then uploads if a synced setting really changed.
            McCompat.saveOptionsNow();
        }
    }

    public static void onGameOptionsSaved() {
        if (service != null) {
            service.onGameOptionsSaved();
        }
    }
}
