package net.q7sa.qloudsettings.ui;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.q7sa.qloudsettings.compat.McCompat;
import net.q7sa.qloudsettings.service.QloudService;

/**
 * Confirmation modal shown when a new PC/device requests access to the player's encrypted vault
 * (triggered by SSE {@code device.pending} or pending-device launch check).
 */
public final class QloudPendingDeviceScreen extends AnimatedQloudScreen {
    private final QloudService service;
    private final QloudService.DeviceListItem device;
    private boolean busy;

    public QloudPendingDeviceScreen(Screen parent, QloudService service, QloudService.DeviceListItem device) {
        super(Component.literal("New PC Wants to Join"), parent);
        this.service = service;
        this.device = device;
    }

    @Override
    protected void init() {
        super.init();
        int cardW = Math.min(400, width - 40);
        int cardH = 176;
        int x = (width - cardW) / 2;
        int y = (height - cardH) / 2;

        addQloudWidget(McCompat.createButton(
                x + 20, y + cardH - 36, (cardW - 52) / 2, 22,
                Component.literal("Ignore"),
                () -> {
                    service.ignorePendingJoinDevice(device.id());
                    onClose();
                }
        ));
        addQloudWidget(McCompat.createButton(
                x + 32 + (cardW - 52) / 2, y + cardH - 36, (cardW - 52) / 2, 22,
                Component.literal("Approve & Share Key"),
                () -> {
                    if (busy) {
                        return;
                    }
                    busy = true;
                    showBanner("Wrapping vault key for " + device.deviceName() + "...", 0xFF38BDF8);
                    service.approvePendingDeviceAsync(device.id(), device.x25519PubB64()).whenComplete((ignored, err) -> {
                        if (minecraft == null) {
                            return;
                        }
                        minecraft.execute(() -> {
                            busy = false;
                            if (err != null) {
                                showBanner("Approve failed: " + err.getMessage(), 0xFFEF4444);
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
    protected void renderContent(UiCanvas canvas, int mouseX, int mouseY, float dtSeconds) {
        int cardW = Math.min(400, width - 40);
        int cardH = 176;
        int x = (width - cardW) / 2;
        int y = (height - cardH) / 2 + slideOffsetY();

        canvas.fillCard(x, y, cardW, cardH, 0xF0111827, 0xFFF59E0B, 0xFFF59E0B);
        String heading = "New PC Wants to Join Your Vault";
        int headingW = canvas.textWidth(heading);
        int startX = width / 2 - (16 + 6 + headingW) / 2;
        canvas.drawTexture("qloudsettings", "textures/gui/logo_icon.png", startX, y + 12, 16, 16);
        canvas.drawText(heading, startX + 22, y + 16, 0xFFFDE68A);

        int ty = y + 42;
        canvas.drawText("Device: " + device.deviceName(), x + 20, ty, 0xFFF8FAFC);
        canvas.drawText("Key Fingerprint: " + device.fingerprint(), x + 20, ty + 20, 0xFF2DD4BF);
        canvas.drawText("Confirm this fingerprint matches what is shown on the new PC.", x + 20, ty + 42, 0xFFCBD5E1);
        canvas.drawText("Approving sends your E2E vault key wrapped for that PC only.", x + 20, ty + 60, 0xFF94A3B8);
    }
}
