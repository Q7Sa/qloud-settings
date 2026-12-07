package net.q7sa.qloudsettings.ui;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.q7sa.qloudsettings.compat.McCompat;
import net.q7sa.qloudsettings.service.QloudService;

import java.io.IOException;

/**
 * Shown once on first launch with a simple one-click choice:
 * enable passive E2E cloud sync now, or continue in local-only offline mode.
 */
public final class QloudFirstLaunchScreen extends AnimatedQloudScreen {
    private final QloudService service;

    public QloudFirstLaunchScreen(Screen parent, QloudService service) {
        super(Component.translatable("qloudsettings.first_launch.title"), parent);
        this.service = service;
    }

    @Override
    protected void init() {
        super.init();
        int cardW = Math.min(400, width - 40);
        int cardH = 186;
        int x = (width - cardW) / 2;
        int y = (height - cardH) / 2;

        addQloudWidget(McCompat.createButton(
                x + 20, y + cardH - 36, (cardW - 52) / 2, 22,
                Component.literal("Keep Local Only"),
                () -> {
                    markSeen();
                    onClose();
                }
        ));
        addQloudWidget(McCompat.createButton(
                x + 32 + (cardW - 52) / 2, y + cardH - 36, (cardW - 52) / 2, 22,
                Component.literal("Enable Cloud Sync"),
                () -> {
                    markSeen();
                    McCompat.setScreen(new QloudMainScreen(parent, service, true));
                }
        ));
    }

    private void markSeen() {
        try {
            service.updateConfig(service.config().withFirstLaunchCompleted(true));
        } catch (IOException ignored) {
        }
    }

    @Override
    protected void renderContent(UiCanvas canvas, int mouseX, int mouseY, float dtSeconds) {
        int cardW = Math.min(400, width - 40);
        int cardH = 186;
        int x = (width - cardW) / 2;
        int y = (height - cardH) / 2 + slideOffsetY();

        canvas.fillCard(x, y, cardW, cardH, 0xF0111827, 0xFF3B6CF6, 0xFF3B6CF6);
        Component heading = Component.translatable("qloudsettings.first_launch.title");
        int headingW = canvas.textWidth(heading.getString());
        int startX = width / 2 - (16 + 6 + headingW) / 2;
        canvas.drawTexture("qloudsettings", "textures/gui/logo_icon.png", startX, y + 12, 16, 16);
        canvas.drawText(heading, startX + 22, y + 16, 0xFFF8FAFC);

        int ty = y + 40;
        canvas.drawText("Sync your keybinds, FOV, and game options silently across PCs.", x + 20, ty, 0xFFE2E8F0);
        canvas.drawText("• Hardware & GPU settings stay local per device.", x + 20, ty + 18, 0xFF94A3B8);
        canvas.drawText("• End-to-end encrypted before leaving your computer.", x + 20, ty + 36, 0xFF2DD4BF);
        canvas.drawText("• Zero network traffic if you choose Keep Local Only.", x + 20, ty + 54, 0xFF94A3B8);
        canvas.drawText("Open Options → Qloud Settings... anytime to review, undo, or manage Advanced options.", x + 20, ty + 76, 0xFFFBBF24);
    }
}
