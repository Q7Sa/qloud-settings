package net.q7sa.qloudsettings.ui;

import net.minecraft.network.chat.Component;
import net.q7sa.qloudsettings.service.QloudService;

/**
 * Square one-click Push (↑ upload) / Pull (↓ download) button placed beside {@link QloudOptionsButton}
 * on the Options screen, so players can sync on demand without opening the Qloud menu.
 */
public final class QloudSyncActionButton extends QloudButton {
    public static final int SIZE = 20;

    private final QloudService.SyncAction action;

    public QloudSyncActionButton(int x, int y, QloudService.SyncAction action, Runnable onPressAction) {
        super(
                x,
                y,
                SIZE,
                SIZE,
                Component.translatable(action == QloudService.SyncAction.PUSH
                        ? "qloudsettings.push" : "qloudsettings.pull"),
                Variant.SECONDARY,
                "qloudsettings",
                action == QloudService.SyncAction.PUSH ? "textures/gui/push_icon.png" : "textures/gui/pull_icon.png",
                onPressAction
        );
        this.action = action;
    }

    public QloudService.SyncAction action() {
        return action;
    }

    @Override
    protected boolean iconOnly() {
        return true;
    }
}
