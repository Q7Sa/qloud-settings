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
import net.q7sa.qloudsettings.core.ui.OptionsButtonLayout;
import org.lwjgl.system.MemoryStack;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Predicate;

//? if <26.3 {
/*import org.lwjgl.PointerBuffer;
import org.lwjgl.util.tinyfd.TinyFileDialogs;*/
//?} else {
import org.lwjgl.sdl.SDLDialog;
import org.lwjgl.sdl.SDLError;
import org.lwjgl.sdl.SDL_DialogFileCallback;
import org.lwjgl.sdl.SDL_DialogFileFilter;
import org.lwjgl.system.MemoryUtil;

import java.util.concurrent.atomic.AtomicReference;
//?}

//? if <=1.20.1 {
/*import net.minecraft.client.gui.screens.OptionsScreen;
import net.minecraft.client.gui.screens.OptionsSubScreen;*/
//?} else {
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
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

    public static List<AbstractWidget> getScreenWidgets(Screen screen) {
        //? if <26.1 {
        /*return Screens.getButtons(screen);*/
        //?} else {
        return Screens.getWidgets(screen);
        //?}
    }

    /** Hover tooltip; vanilla widget tooltips exist from 1.19.3, so 1.19.2 relies on narration only. */
    public static void setTooltip(AbstractWidget widget, Component text) {
        //? if >1.19.2 {
        widget.setTooltip(net.minecraft.client.gui.components.Tooltip.create(text));
        //?}
    }

    public static void removeScreenWidgets(Screen screen, Predicate<AbstractWidget> filter) {
        getScreenWidgets(screen).removeIf(filter);
    }

    public static int widgetX(AbstractWidget widget) {
        //? if <=1.19.2 {
        /*return widget.x;*/
        //?} else {
        return widget.getX();
        //?}
    }

    public static int widgetY(AbstractWidget widget) {
        //? if <=1.19.2 {
        /*return widget.y;*/
        //?} else {
        return widget.getY();
        //?}
    }

    public static List<OptionsButtonLayout.Rect> collectWidgetBounds(Screen screen) {
        List<OptionsButtonLayout.Rect> rects = new ArrayList<>();
        for (AbstractWidget widget : getScreenWidgets(screen)) {
            rects.add(new OptionsButtonLayout.Rect(
                    widgetX(widget),
                    widgetY(widget),
                    widget.getWidth(),
                    widget.getHeight()
            ));
        }
        return rects;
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
        reloadOptionsLive(reloadResourcePacks, null, null);
    }

    /**
     * Re-reads options.txt into the running game on the client thread, then rebuilds any open Options
     * screen so sliders/buttons show the new values. {@code before}/{@code after} run around it on the
     * client thread (used to mark the reload as Qloud's own, so the save it triggers isn't a "local edit").
     */
    public static void reloadOptionsLive(boolean reloadResourcePacks, Runnable before, Runnable after) {
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            if (before != null) {
                before.run();
            }
            try {
                mc.options.load();
                if (reloadResourcePacks) {
                    mc.reloadResourcePacks();
                }
                refreshOpenOptionsScreen();
            } finally {
                if (after != null) {
                    after.run();
                }
            }
        });
    }

    /** Rebuilds the current screen if it's an Options screen (or sub-screen) so it shows reloaded values. */
    private static void refreshOpenOptionsScreen() {
        Screen current = getCurrentScreen();
        if (current instanceof OptionsScreen || current instanceof OptionsSubScreen) {
            //? if <26.2 {
            /*Minecraft.getInstance().setScreen(current);*/
            //?} else {
            Minecraft.getInstance().gui.setScreen(current);
            //?}
        }
    }

    /**
     * Writes the game's in-memory options to options.txt now. Minecraft normally does this only when an
     * Options screen closes, so anything that reads options.txt (Push, Pull, merges) must call this first.
     * Must run on the client thread.
     */
    public static void saveOptionsNow() {
        Minecraft.getInstance().options.save();
    }

    /** {@link #saveOptionsNow()} from any thread; waits up to {@code timeoutMs} for the client thread. */
    public static void saveOptionsBlocking(long timeoutMs) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.isSameThread()) {
            saveOptionsNow();
            return;
        }
        try {
            mc.submit(McCompat::saveOptionsNow).get(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {
            // Best effort: if the client thread is busy we merge against what's on disk.
        }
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

    /**
     * Opens a native OS Save File dialog using TinyFileDialogs (&lt;26.3) or SDL3 file dialogs (&gt;=26.3).
     * Never blocks the render thread while the user picks a destination.
     */
    public static CompletableFuture<Optional<Path>> showSaveFileDialogAsync(
            String title,
            Path defaultFile,
            String filterPattern,
            String filterDescription
    ) {
        String resolvedTitle = title != null ? title : "Save File";
        String defaultPathStr = defaultFile != null
                ? defaultFile.toAbsolutePath().normalize().toString()
                : null;
        //? if <26.3 {
        /*return CompletableFuture.supplyAsync(() -> {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                PointerBuffer filters = null;
                if (filterPattern != null && !filterPattern.isBlank()) {
                    filters = stack.mallocPointer(1);
                    filters.put(stack.UTF8(filterPattern));
                    filters.flip();
                }
                String selected = TinyFileDialogs.tinyfd_saveFileDialog(
                        resolvedTitle,
                        defaultPathStr,
                        filters,
                        filterDescription
                );
                if (selected == null || selected.isBlank()) {
                    return Optional.empty();
                }
                return Optional.of(Path.of(selected));
            } catch (Throwable t) {
                throw new CompletionException(
                        new IOException("Native save dialog is unavailable on this system; use Copy Recovery Key instead.", t)
                );
            }
        });*/
        //?} else {
        CompletableFuture<Optional<Path>> future = new CompletableFuture<>();
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            AtomicReference<SDL_DialogFileCallback> cbRef = new AtomicReference<>();
            SDL_DialogFileCallback callback = SDL_DialogFileCallback.create((userdata, filelist, filter) -> {
                try {
                    if (filelist == 0L) {
                        future.completeExceptionally(new IOException("Save dialog failed: " + SDLError.SDL_GetError()));
                    } else {
                        long first = MemoryUtil.memGetAddress(filelist);
                        if (first == 0L) {
                            future.complete(Optional.empty());
                        } else {
                            String chosen = MemoryUtil.memUTF8(first);
                            future.complete(chosen.isBlank() ? Optional.empty() : Optional.of(Path.of(chosen)));
                        }
                    }
                } catch (Throwable t) {
                    future.completeExceptionally(t);
                } finally {
                    mc.execute(() -> {
                        SDL_DialogFileCallback cb = cbRef.getAndSet(null);
                        if (cb != null) {
                            cb.free();
                        }
                    });
                }
            });
            cbRef.set(callback);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                SDL_DialogFileFilter.Buffer filters = null;
                if (filterPattern != null && !filterPattern.isBlank()) {
                    String sdlExt = filterPattern.startsWith("*.") ? filterPattern.substring(2) : filterPattern;
                    filters = SDL_DialogFileFilter.calloc(1, stack);
                    filters.get(0).set(
                            stack.UTF8(filterDescription != null ? filterDescription : "Files"),
                            stack.UTF8(sdlExt)
                    );
                }
                long windowHandle = mc.getWindow().handle();
                SDLDialog.SDL_ShowSaveFileDialog(callback, 0L, windowHandle, filters, defaultPathStr);
            } catch (Throwable t) {
                SDL_DialogFileCallback cb = cbRef.getAndSet(null);
                if (cb != null) {
                    cb.free();
                }
                future.completeExceptionally(
                        new IOException("Native save dialog is unavailable on this system; use Copy Recovery Key instead.", t)
                );
            }
        });
        return future;
        //?}
    }
}
