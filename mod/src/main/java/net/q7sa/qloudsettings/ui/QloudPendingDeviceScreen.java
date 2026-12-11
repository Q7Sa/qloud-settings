package net.q7sa.qloudsettings.ui;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.q7sa.qloudsettings.compat.McCompat;
import net.q7sa.qloudsettings.service.QloudService;

import java.util.ArrayList;
import java.util.List;

/**
 * Confirmation modal shown when a new PC/device requests access to the player's encrypted vault
 * (triggered by SSE {@code device.pending} or pending-device launch check).
 */
public final class QloudPendingDeviceScreen extends AnimatedQloudScreen {
    private final QloudService service;
    private final QloudService.DeviceListItem device;
    private boolean busy;
    private int lastContentHeight;

    public QloudPendingDeviceScreen(Screen parent, QloudService service, QloudService.DeviceListItem device) {
        super(Component.literal("New PC Wants to Join"), parent);
        this.service = service;
        this.device = device;
    }

    @Override
    protected void init() {
        super.init();
        clearWidgets();
        int cardW = Math.min(420, width - 24);
        int cardH = Math.min(height - 20, 192);
        int x = (width - cardW) / 2;
        int y = (height - cardH) / 2;
        int btnW = Math.max(90, (cardW - 44) / 2);
        int rightX = x + cardW - 16 - btnW;
        int btnY = y + cardH - 34;

        addQloudWidget(new QloudButton(
                x + 16, btnY, btnW, 22,
                Component.literal("Ignore"),
                QloudButton.Variant.SECONDARY,
                () -> {
                    service.ignorePendingJoinDevice(device.id());
                    onClose();
                }
        ));
        addQloudWidget(new QloudButton(
                rightX, btnY, btnW, 22,
                Component.literal("Approve & Share Key"),
                QloudButton.Variant.PRIMARY,
                () -> {
                    if (busy) {
                        return;
                    }
                    busy = true;
                    showBanner("Wrapping vault key for " + device.deviceName() + "...", QloudTheme.BRAND_SOFT);
                    service.approvePendingDeviceAsync(device.id(), device.x25519PubB64()).whenComplete((ignored, err) -> {
                        if (minecraft == null) {
                            return;
                        }
                        minecraft.execute(() -> {
                            busy = false;
                            if (err != null) {
                                showBanner("Approve failed: " + err.getMessage(), QloudTheme.DANGER);
                            } else {
                                McCompat.showToast(
                                        Component.translatable("qloudsettings.name"),
                                        Component.literal("Approved " + device.deviceName())
                                );
                                onClose();
                            }
                        });
                    });
                }
        ));
    }

    @Override
    protected boolean onMouseScroll(double mouseX, double mouseY, double deltaY) {
        int cardH = Math.min(height - 20, 192);
        int viewH = Math.max(40, cardH - 84);
        int maxScroll = Math.max(0, lastContentHeight - viewH);
        targetScrollOffset = Math.max(0.0, Math.min(maxScroll, targetScrollOffset - deltaY * 20.0));
        return true;
    }

    @Override
    protected void renderContent(UiCanvas canvas, int mouseX, int mouseY, float dtSeconds) {
        int cardW = Math.min(420, width - 24);
        int cardH = Math.min(height - 20, 192);
        int x = (width - cardW) / 2;
        int y = (height - cardH) / 2 + slideOffsetY();

        canvas.fillCard(x, y, cardW, cardH, QloudTheme.SURFACE, QloudTheme.WARNING, QloudTheme.WARNING);
        String heading = "New PC Wants to Join Your Vault";
        int headingW = canvas.textWidth(heading);
        int startX = width / 2 - (16 + 6 + headingW) / 2;
        canvas.drawTexture("qloudsettings", "textures/gui/logo_icon.png", startX, y + 12, 16, 16);
        canvas.drawText(heading, startX + 22, y + 16, QloudTheme.WARNING_TEXT);
        canvas.fill(x + 16, y + 34, x + cardW - 16, y + 35, QloudTheme.BORDER_SUBTLE);

        record ColoredLine(String text, int color) {}
        List<String[]> items = List.of(
                new String[]{"Device: " + device.deviceName(), String.valueOf(QloudTheme.TEXT_PRIMARY)},
                new String[]{"Key Fingerprint: " + device.fingerprint(), String.valueOf(0xFF2DD4BF)},
                new String[]{"Confirm this fingerprint matches what is shown on the new PC.", String.valueOf(QloudTheme.TEXT_SECONDARY)},
                new String[]{"Approving sends your E2E vault key wrapped for that PC only.", String.valueOf(QloudTheme.TEXT_MUTED)}
        );
        List<ColoredLine> lines = new ArrayList<>();
        int wrapW = cardW - 40;
        for (String[] item : items) {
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
