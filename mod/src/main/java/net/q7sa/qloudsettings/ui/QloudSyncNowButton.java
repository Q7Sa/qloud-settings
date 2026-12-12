package net.q7sa.qloudsettings.ui;

import net.minecraft.network.chat.Component;

/**
 * Square one-click "Sync now" button placed beside {@link QloudOptionsButton} on the Options screen,
 * so players can force a sync without opening the Qloud menu.
 */
public final class QloudSyncNowButton extends QloudButton {
    public static final int SIZE = 20;

    public QloudSyncNowButton(int x, int y, Runnable onPressAction) {
        super(
                x,
                y,
                SIZE,
                SIZE,
                Component.translatable("qloudsettings.sync_now"),
                Variant.SECONDARY,
                "qloudsettings",
                "textures/gui/sync_icon.png",
                onPressAction
        );
    }

    @Override
    protected boolean iconOnly() {
        return true;
    }
}
