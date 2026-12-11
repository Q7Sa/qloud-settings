package net.q7sa.qloudsettings.ui;

import net.minecraft.network.chat.Component;

/**
 * Distinct widget subclass for the Options-screen entry button so {@code ScreenEvents.AFTER_INIT}
 * can reliably remove any prior instance before recomputing non-overlapping placement on resize.
 */
public final class QloudOptionsButton extends QloudButton {
    public QloudOptionsButton(int x, int y, int width, int height, Component label, Runnable onPressAction) {
        super(
                x,
                y,
                width,
                height,
                label,
                Variant.PRIMARY,
                "qloudsettings",
                "textures/gui/logo_icon.png",
                onPressAction
        );
    }
}
