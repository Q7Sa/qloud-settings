package net.q7sa.qloudsettings.compat;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.q7sa.qloudsettings.core.mods.ModCompatibilityScanner;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

//? if <=1.20.1 {
/*import net.minecraft.client.gui.screens.OptionsScreen;*/
//?} else {
import net.minecraft.client.gui.screens.options.OptionsScreen;
//?}

//? if <26.1 {
/*import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;*/
//?} else {
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
//?}

/**
 * Isolates all Minecraft / Fabric API version differences across MC 1.19.2 – 26.3.
 */
public final class McCompat {
    private McCompat() {
    }

    public static Path getGameDir() {
        return Minecraft.getInstance().gameDirectory.toPath();
    }

    public static Path getOptionsFile() {
        return getGameDir().resolve("options.txt");
    }

    public static boolean isOptionsScreen(Screen screen) {
        return screen instanceof OptionsScreen;
    }

    public static Screen getCurrentScreen() {
        //? if <26.2 {
        /*return Minecraft.getInstance().screen;*/
        //?} else {
        return Minecraft.getInstance().gui.screen();
        //?}
    }

    public static void setScreen(Screen screen) {
        //? if <26.2 {
        /*Minecraft.getInstance().setScreen(screen);*/
        //?} else {
        Minecraft.getInstance().setScreenAndShow(screen);
        //?}
    }

    public static Button createButton(int x, int y, int width, int height, Component label, Runnable onPress) {
        //? if <=1.19.2 {
        /*return new Button(x, y, width, height, label, b -> onPress.run());*/
        //?} else {
        return Button.builder(label, b -> onPress.run()).bounds(x, y, width, height).build();
        //?}
    }

    public static void addWidgetToScreen(Screen screen, AbstractWidget widget) {
        //? if <26.1 {
        /*Screens.getButtons(screen).add(widget);*/
        //?} else {
        Screens.getWidgets(screen).add(widget);
        //?}
    }

    public static KeyMapping registerKeyMapping(String translationKey, int glfwKeyCode) {
        //? if <=1.21.1 {
        /*return KeyBindingHelper.registerKeyBinding(new KeyMapping(
                translationKey,
                InputConstants.Type.KEYSYM,
                glfwKeyCode,
                "key.categories.qloudsettings"
        ));*/
        //?} elif <26.1 {
        /*return KeyBindingHelper.registerKeyBinding(new KeyMapping(
                translationKey,
                InputConstants.Type.KEYSYM,
                glfwKeyCode,
                KeyMapping.Category.MISC
        ));*/
        //?} elif <26.3 {
        /*return KeyMappingHelper.registerKeyMapping(new KeyMapping(
                translationKey,
                InputConstants.Type.KEYSYM,
                glfwKeyCode,
                KeyMapping.Category.MISC
        ));*/
        //?} else {
        return KeyMappingHelper.registerKeyMapping(new KeyMapping(
                translationKey,
                InputConstants.Type.KEYBOARD,
                glfwKeyCode,
                KeyMapping.Category.MISC
        ));
        //?}
    }

    public static void showToast(Component title, Component body) {
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            //? if <=1.20.1 {
            /*SystemToast.addOrUpdate(
                    mc.getToasts(),
                    SystemToast.SystemToastIds.PERIODIC_NOTIFICATION,
                    title,
                    body
            );*/
            //?} elif <1.21.11 {
            /*SystemToast.addOrUpdate(
                    mc.getToasts(),
                    SystemToast.SystemToastId.PERIODIC_NOTIFICATION,
                    title,
                    body
            );*/
            //?} elif <26.2 {
            /*SystemToast.addOrUpdate(
                    mc.getToastManager(),
                    SystemToast.SystemToastId.PERIODIC_NOTIFICATION,
                    title,
                    body
            );*/
            //?} else {
            SystemToast.addOrUpdate(
                    mc.gui.toastManager(),
                    SystemToast.SystemToastId.PERIODIC_NOTIFICATION,
                    title,
                    body
            );
            //?}
        });
    }

    public static void reloadOptionsLive(boolean reloadResourcePacks) {
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            mc.options.load();
            if (reloadResourcePacks) {
                mc.reloadResourcePacks();
            }
        });
    }

    public static List<ModCompatibilityScanner.InstalledModInfo> getInstalledMods() {
        List<ModCompatibilityScanner.InstalledModInfo> list = new ArrayList<>();
        for (ModContainer container : FabricLoader.getInstance().getAllMods()) {
            var meta = container.getMetadata();
            list.add(new ModCompatibilityScanner.InstalledModInfo(
                    meta.getId(),
                    meta.getName(),
                    meta.getVersion().getFriendlyString()
            ));
        }
        return list;
    }

    public record UserSessionInfo(String uuid, String username, String accessToken) {
    }

    public static UserSessionInfo getUserSession() {
        var user = Minecraft.getInstance().getUser();
        return new UserSessionInfo(
                user.getProfileId().toString().replace("-", ""),
                user.getName(),
                user.getAccessToken()
        );
    }

    public static void copyToClipboard(String text) {
        Minecraft.getInstance().execute(() ->
                Minecraft.getInstance().keyboardHandler.setClipboard(text == null ? "" : text));
    }
}
