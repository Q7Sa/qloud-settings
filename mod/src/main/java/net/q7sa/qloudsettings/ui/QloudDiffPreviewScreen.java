package net.q7sa.qloudsettings.ui;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.q7sa.qloudsettings.compat.McCompat;
import net.q7sa.qloudsettings.core.diff.SettingChange;
import net.q7sa.qloudsettings.core.storage.LocalProfile;
import net.q7sa.qloudsettings.service.QloudService;

import java.io.IOException;
import java.util.List;

/**
 * Interactive diff preview shown before applying a profile, highlighting added/modified/removed
 * settings and whether each requires a reload or restart.
 */
public final class QloudDiffPreviewScreen extends AnimatedQloudScreen {
    private final QloudService service;
    private final LocalProfile profile;
    private final List<SettingChange> changes;

    public QloudDiffPreviewScreen(Screen parent, QloudService service, LocalProfile profile, List<SettingChange> changes) {
        super(Component.translatable("qloudsettings.diff.title"), parent);
        this.service = service;
        this.profile = profile;
        this.changes = changes;
    }

    @Override
    protected void init() {
        super.init();
        int panelW = Math.min(480, width - 32);
        int x = (width - panelW) / 2;
        int bottomY = height - 38;

        addQloudWidget(McCompat.createButton(
                x, bottomY, 110, 22,
                Component.translatable("qloudsettings.common.back"),
                this::onClose
        ));
        addQloudWidget(McCompat.createButton(
                x + panelW - 180, bottomY, 180, 22,
                Component.translatable("qloudsettings.diff.apply_btn"),
                this::applyNow
        ));
    }

    private void applyNow() {
        try {
            QloudService.ApplyOutcome outcome = service.applyProfile(profile);
            McCompat.showToast(
                    Component.translatable("qloudsettings.toast.applied_title"),
                    Component.literal(profile.name() + " (" + outcome.appliedCount() + " settings)")
            );
            onClose();
        } catch (IOException e) {
            showBanner("Apply failed: " + e.getMessage(), 0xFFEF4444);
        }
    }

    @Override
    protected boolean onMouseScroll(double mouseX, double mouseY, double deltaY) {
        int maxScroll = Math.max(0, changes.size() * 28 - (height - 140));
        targetScrollOffset = Math.max(0.0, Math.min(maxScroll, targetScrollOffset - deltaY * 24.0));
        return true;
    }

    @Override
    protected void renderContent(UiCanvas canvas, int mouseX, int mouseY, float dtSeconds) {
        int panelW = Math.min(480, width - 32);
        int x = (width - panelW) / 2;
        int y = 18 + slideOffsetY();

        canvas.fillCard(x, y, panelW, 38, 0xF0111827, 0xFF334155, 0xFF38BDF8);
        canvas.drawText(Component.translatable("qloudsettings.diff.header", profile.name(), changes.size()), x + 12, y + 8, 0xFFF8FAFC);
        canvas.drawText(Component.translatable("qloudsettings.diff.backup_note"), x + 12, y + 22, 0xFF94A3B8);

        int listTop = y + 46;
        int listBottom = height - 48;
        int curY = listTop - (int) Math.round(scrollOffset);

        if (changes.isEmpty()) {
            canvas.fillCard(x, listTop, panelW, 44, 0xE00F172A, 0xFF1E293B, 0xFF2DD4BF);
            canvas.drawCenteredText(Component.translatable("qloudsettings.diff.no_changes"), width / 2, listTop + 18, 0xFF94A3B8);
            return;
        }

        for (SettingChange change : changes) {
            if (curY + 24 >= listTop && curY <= listBottom) {
                int accent = switch (change.type()) {
                    case ADDED -> 0xFF22C55E;
                    case MODIFIED -> 0xFFF59E0B;
                    case REMOVED -> 0xFFEF4444;
                };
                String prefix = switch (change.type()) {
                    case ADDED -> "+ ";
                    case MODIFIED -> "~ ";
                    case REMOVED -> "- ";
                };
                canvas.fillCard(x, curY, panelW, 24, 0xE60F172A, 0xFF1E293B, accent);
                String summary = prefix + change.key() + ": "
                        + (change.oldValue() == null ? "∅" : change.oldValue())
                        + " -> "
                        + (change.newValue() == null ? "∅" : change.newValue());
                canvas.drawText(canvas.trimToWidth(summary, panelW - 104), x + 10, curY + 8, 0xFFE2E8F0);
                String modeBadge = "[" + change.applyMode().wireName() + "]";
                canvas.drawText(modeBadge, x + panelW - canvas.textWidth(modeBadge) - 8, curY + 8, 0xFF94A3B8);
            }
            curY += 28;
        }
    }
}
