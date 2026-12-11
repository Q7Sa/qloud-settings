package net.q7sa.qloudsettings.ui;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.q7sa.qloudsettings.compat.McCompat;
import net.q7sa.qloudsettings.service.QloudService;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Shown once on first launch with a simple one-click choice:
 * enable passive E2E cloud sync now, or continue in local-only offline mode.
 */
public final class QloudFirstLaunchScreen extends AnimatedQloudScreen {
    private final QloudService service;
    private int lastContentHeight;

    public QloudFirstLaunchScreen(Screen parent, QloudService service) {
        super(Component.translatable("qloudsettings.first_launch.title"), parent);
        this.service = service;
    }

    @Override
    protected void init() {
        super.init();
        clearWidgets();
        int cardW = Math.min(420, width - 24);
        int cardH = Math.min(height - 20, Math.max(176, 200));
        int x = (width - cardW) / 2;
        int y = (height - cardH) / 2;
        int btnW = (cardW - 48) / 2; // 16px left + 16px middle? Use >= 12px gap: (cardW - 44)/2
        btnW = Math.max(90, (cardW - 44) / 2);
        int rightX = x + cardW - 16 - btnW;
        int btnY = y + cardH - 34;

        addQloudWidget(new QloudButton(
                x + 16, btnY, btnW, 22,
                Component.literal("Keep Local Only"),
                QloudButton.Variant.SECONDARY,
                () -> {
                    markSeen();
                    onClose();
                }
        ));
        addQloudWidget(new QloudButton(
                rightX, btnY, btnW, 22,
                Component.literal("Enable Cloud Sync"),
                QloudButton.Variant.PRIMARY,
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
    protected boolean onMouseScroll(double mouseX, double mouseY, double deltaY) {
        int cardH = Math.min(height - 20, Math.max(176, 200));
        int viewH = Math.max(40, cardH - 84);
        int maxScroll = Math.max(0, lastContentHeight - viewH);
        targetScrollOffset = Math.max(0.0, Math.min(maxScroll, targetScrollOffset - deltaY * 20.0));
        return true;
    }

    @Override
    protected void renderContent(UiCanvas canvas, int mouseX, int mouseY, float dtSeconds) {
        int cardW = Math.min(420, width - 24);
        int cardH = Math.min(height - 20, Math.max(176, 200));
        int x = (width - cardW) / 2;
        int y = (height - cardH) / 2 + slideOffsetY();

        canvas.fillCard(x, y, cardW, cardH, QloudTheme.SURFACE, QloudTheme.BRAND_BLUE, QloudTheme.BRAND_BLUE);
        Component heading = Component.translatable("qloudsettings.first_launch.title");
        int headingW = canvas.textWidth(heading.getString());
        int startX = width / 2 - (16 + 6 + headingW) / 2;
        canvas.drawTexture("qloudsettings", "textures/gui/logo_icon.png", startX, y + 12, 16, 16);
        canvas.drawText(heading, startX + 22, y + 16, QloudTheme.TEXT_PRIMARY);
        canvas.fill(x + 16, y + 34, x + cardW - 16, y + 35, QloudTheme.BORDER_SUBTLE);

        record ColoredLine(String text, int color) {}
        List<String[]> rawBullets = List.of(
                new String[]{"Sync keybinds, FOV, and options silently across your PCs.", String.valueOf(QloudTheme.TEXT_PRIMARY)},
                new String[]{"• Hardware & GPU settings stay local per device.", String.valueOf(QloudTheme.TEXT_SECONDARY)},
                new String[]{"• End-to-end encrypted before leaving your computer.", String.valueOf(0xFF2DD4BF)},
                new String[]{"• Zero network traffic if you choose Keep Local Only.", String.valueOf(QloudTheme.TEXT_MUTED)},
                new String[]{"Open Options -> Qloud Settings anytime to review, undo, or manage.", String.valueOf(QloudTheme.WARNING_GOLD)}
        );
        List<ColoredLine> lines = new ArrayList<>();
        int wrapW = cardW - 40;
        for (String[] item : rawBullets) {
            int color = Integer.parseInt(item[1]);
            for (String wline : canvas.wrapLines(item[0], wrapW)) {
                lines.add(new ColoredLine(wline, color));
            }
            lines.add(new ColoredLine("", color));
        }

        int viewTop = y + 40;
        int viewBottom = y + cardH - 42;
        int viewH = Math.max(30, viewBottom - viewTop);
        int curY = viewTop - (int) Math.round(scrollOffset);
        int startY = curY;

        canvas.enableScissor(x + 10, viewTop, x + cardW - 6, viewBottom);
        for (ColoredLine line : lines) {
            if (line.text().isEmpty()) {
                curY += 4;
                continue;
            }
            if (curY + 11 >= viewTop && curY <= viewBottom) {
                canvas.drawText(line.text(), x + 18, curY, line.color());
            }
            curY += 12;
        }
        canvas.disableScissor();

        lastContentHeight = Math.max(0, curY - startY);
        int maxScroll = Math.max(0, lastContentHeight - viewH);
        if (targetScrollOffset > maxScroll) {
            targetScrollOffset = maxScroll;
        }
        canvas.drawScrollbar(x + cardW - 8, viewTop, viewBottom, scrollOffset, maxScroll);
    }
}
