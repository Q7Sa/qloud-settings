package net.q7sa.qloudsettings;

import net.fabricmc.api.ClientModInitializer;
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
                // Remove any prior Qloud button on this screen instance (26.x preserves widgets across resize).
                McCompat.removeScreenWidgets(screen, w -> w instanceof QloudOptionsButton);
                var existing = McCompat.collectWidgetBounds(screen);
                OptionsButtonLayout.Placement placed = OptionsButtonLayout.choosePlacement(
                        scaledWidth, scaledHeight, existing, 114, 72, 20
                );
                Component label = placed.compact()
                        ? Component.translatable("qloudsettings.options_button.short")
                        : Component.translatable("qloudsettings.options_button");
                McCompat.addWidgetToScreen(
                        screen,
                        new QloudOptionsButton(
                                placed.x(),
                                placed.y(),
                                placed.width(),
                                placed.height(),
                                label,
                                () -> McCompat.setScreen(new QloudMainScreen(screen, service))
                        )
                );
            } else if (screen instanceof TitleScreen
                    && !firstLaunchShownThisSession
                    && !service.config().firstLaunchCompleted()) {
                firstLaunchShownThisSession = true;
                client.execute(() -> McCompat.setScreen(new QloudFirstLaunchScreen(screen, service)));
            }
        });
    }

    public static void onGameOptionsSaved() {
        if (service != null) {
            service.onGameOptionsSaved();
        }
    }
}
