package net.q7sa.qloudsettings;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import net.q7sa.qloudsettings.compat.McCompat;
import net.q7sa.qloudsettings.core.mods.KnownModsRegistry;
import net.q7sa.qloudsettings.core.registry.KeyRegistry;
import net.q7sa.qloudsettings.core.storage.LocalProfile;
import net.q7sa.qloudsettings.service.QloudService;
import net.q7sa.qloudsettings.ui.QloudFirstLaunchScreen;
import net.q7sa.qloudsettings.ui.QloudMainScreen;
import net.q7sa.qloudsettings.ui.QloudPendingDeviceScreen;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.List;

/**
 * Client entrypoint for Qloud Settings.
 * Zero network activity occurs until the user explicitly links an account.
 */
public final class QloudSettingsClient implements ClientModInitializer {
    public static final String MOD_ID = "qloudsettings";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static QloudService service;
    private static KeyMapping openHubKey;
    private static KeyMapping cycleProfileKey;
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

        openHubKey = McCompat.registerKeyMapping("key.qloudsettings.open", InputConstants.KEY_K);
        cycleProfileKey = McCompat.registerKeyMapping("key.qloudsettings.cycle_profile", InputConstants.KEY_RBRACKET);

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
                McCompat.addWidgetToScreen(
                        screen,
                        McCompat.createButton(
                                scaledWidth - 126,
                                8,
                                118,
                                20,
                                Component.translatable("qloudsettings.options_button"),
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

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (openHubKey != null && openHubKey.consumeClick()) {
                McCompat.setScreen(new QloudMainScreen(null, service));
            }
            if (cycleProfileKey != null && cycleProfileKey.consumeClick()) {
                cycleActiveProfile();
            }
        });
    }

    public static void onGameOptionsSaved() {
        if (service != null) {
            service.onGameOptionsSaved();
        }
    }

    private static void cycleActiveProfile() {
        try {
            List<LocalProfile> profiles = service.listProfiles();
            if (profiles.isEmpty()) {
                McCompat.showToast(
                        Component.translatable("qloudsettings.name"),
                        Component.translatable("qloudsettings.toast.no_profiles")
                );
                return;
            }
            String activeId = service.config().activeProfileId();
            int nextIndex = 0;
            for (int i = 0; i < profiles.size(); i++) {
                if (profiles.get(i).id().equals(activeId)) {
                    nextIndex = (i + 1) % profiles.size();
                    break;
                }
            }
            LocalProfile next = profiles.get(nextIndex);
            var outcome = service.applyProfile(next);
            McCompat.showToast(
                    Component.translatable("qloudsettings.toast.applied_title"),
                    Component.literal(next.name() + " (" + outcome.appliedCount() + " settings)")
            );
        } catch (IOException e) {
            LOGGER.warn("Quick profile cycle failed", e);
        }
    }
}
