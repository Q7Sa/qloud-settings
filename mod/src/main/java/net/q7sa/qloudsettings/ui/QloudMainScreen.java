package net.q7sa.qloudsettings.ui;

import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.q7sa.qloudsettings.compat.McCompat;
import net.q7sa.qloudsettings.core.mods.KnownModEntry;
import net.q7sa.qloudsettings.core.mods.ModCompatibilityScanner;
import net.q7sa.qloudsettings.core.mods.SupportTier;
import net.q7sa.qloudsettings.core.storage.LocalBackupStore;
import net.q7sa.qloudsettings.core.storage.LocalProfile;
import net.q7sa.qloudsettings.core.sync.SyncEngine;
import net.q7sa.qloudsettings.core.ui.UiFlowLayout;
import net.q7sa.qloudsettings.service.QloudService;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Unified modern passive-first hub for Qloud Settings:
 * - Custom-drawn controls with hover, pressed, and keyboard-focus states
 * - >= 8 px spacing across all buttons, inputs, and inline card actions
 * - Responsive row-wrapping & scissor-clipped scroll viewports for GUI scales 1–4
 */
public final class QloudMainScreen extends AnimatedQloudScreen {
    private static final int GAP = 8;

    private enum Tab {
        SYNC("Sync"),
        ADVANCED("Advanced");

        final String label;

        Tab(String label) {
            this.label = label;
        }
    }

    private enum AdvancedSection {
        PROFILES("Profiles"),
        MODS("Mods"),
        SERVER_DEVICES("Server & Devices");

        final String label;

        AdvancedSection(String label) {
            this.label = label;
        }
    }

    private enum TierFilter {
        ALL("All"),
        GOLDEN("Golden"),
        SILVER("Silver"),
        DIRT("Dirt");

        final String label;

        TierFilter(String label) {
            this.label = label;
        }
    }

    private record InlineAction(
            String id,
            int x,
            int y,
            int width,
            int height,
            Runnable action
    ) {
        boolean contains(double mx, double my) {
            return mx >= x && mx <= x + width && my >= y && my <= y + height;
        }
    }

    private final QloudService service;
    private Tab activeTab = Tab.SYNC;
    private AdvancedSection advancedSection = AdvancedSection.PROFILES;
    private float tabIndicatorX;
    private TierFilter tierFilter = TierFilter.ALL;

    private List<LocalProfile> profiles = List.of();
    private List<LocalBackupStore.BackupEntry> backups = List.of();
    private List<ModCompatibilityScanner.DetectedMod> detectedMods = List.of();
    private List<QloudService.DeviceListItem> cloudDevices = List.of();

    private EditBox inputBox;
    private int inputFrameX;
    private int inputFrameY;
    private int inputFrameW;
    private int inputFrameH;
    private int contentTop = 76;
    private int lastContentHeight;

    private String recoveryKeyNotice;
    private long recoveryKeyCopiedUntilMs;
    private boolean savingRecoveryKey;
    private boolean showSupportDetails;
    private int staleSecretsCount;
    private boolean pendingAutoEnableSync;

    private final List<InlineAction> inlineActions = new ArrayList<>();
    private String pressedInlineId;
    private int focusedInlineIndex = -1;

    public QloudMainScreen(Screen parent, QloudService service) {
        this(parent, service, false);
    }

    public QloudMainScreen(Screen parent, QloudService service, boolean startEnableSync) {
        super(Component.translatable("qloudsettings.name"), parent);
        this.service = service;
        this.pendingAutoEnableSync = startEnableSync;
        refreshData();
    }

    private void refreshData() {
        try {
            profiles = service.listProfiles();
            backups = service.listBackups();
            detectedMods = service.scanInstalledMods();
            staleSecretsCount = service.countOtherSecretFiles();
        } catch (IOException e) {
            showBanner("Failed to read local data: " + e.getMessage(), QloudTheme.DANGER);
        }
    }

    @Override
    protected void init() {
        super.init();
        clearWidgets();
        inputBox = null;
        inputFrameW = 0;
        pressedInlineId = null;
        focusedInlineIndex = -1;

        int panelW = panelWidth();
        int x = panelX(panelW);

        int tabW = panelW < 420 ? 74 : 88;
        int tab2X = x + panelW - tabW;
        int tab1X = tab2X - tabW - GAP;
        int[] tabXs = new int[]{tab1X, tab2X};
        for (int i = 0; i < Tab.values().length; i++) {
            Tab tab = Tab.values()[i];
            addQloudWidget(new QloudButton(
                    tabXs[i], 7, tabW, 20,
                    Component.literal(tab.label),
                    tab == activeTab ? QloudButton.Variant.TAB_ACTIVE : QloudButton.Variant.TAB,
                    () -> switchTab(tab)
            ));
        }

        if (activeTab == Tab.SYNC) {
            initSyncTab(x, panelW);
        } else {
            initAdvancedTab(x, panelW);
        }

        // Fixed footer bar buttons (>= 8 px gap between Close and Review)
        int footerBtnY = height - 27;
        addQloudWidget(new QloudButton(
                x, footerBtnY, 84, 20,
                Component.translatable("qloudsettings.common.close"),
                QloudButton.Variant.SECONDARY,
                this::onClose
        ));

        LocalProfile pendingRemote = service.pendingRemoteUpdate();
        boolean showReviewBtn = pendingRemote != null && (activeTab == Tab.ADVANCED && advancedSection == AdvancedSection.PROFILES);
        if (showReviewBtn) {
            int revW = Math.min(160, Math.max(110, panelW - 92));
            addQloudWidget(new QloudButton(
                    x + panelW - revW, footerBtnY, revW, 20,
                    Component.literal("Review Update"),
                    QloudButton.Variant.PRIMARY,
                    () -> reviewRemoteProfile(pendingRemote)
            ));
        }

        if (pendingAutoEnableSync) {
            pendingAutoEnableSync = false;
            triggerLinkAccount();
        }
    }

    private void addFlowButtons(
            UiFlowLayout.Result layout,
            Map<String, ButtonSpec> specs
    ) {
        for (UiFlowLayout.Placed p : layout.items()) {
            ButtonSpec spec = specs.get(p.id());
            if (spec != null) {
                addQloudWidget(new QloudButton(
                        p.x(), p.y(), p.width(), p.height(),
                        spec.label(), spec.variant(), spec.onPress()
                ));
            }
        }
    }

    private record ButtonSpec(Component label, QloudButton.Variant variant, Runnable onPress) {
    }

    private void placeStyledEditBox(int frameX, int frameY, int frameW, int maxLength, String initialValue, Component label) {
        this.inputFrameX = frameX;
        this.inputFrameY = frameY;
        this.inputFrameW = frameW;
        this.inputFrameH = 20;
        inputBox = new EditBox(font, frameX + 6, frameY + 6, Math.max(40, frameW - 12), 10, label);
        inputBox.setBordered(false);
        inputBox.setMaxLength(maxLength);
        inputBox.setTextColor(QloudTheme.TEXT_PRIMARY);
        if (initialValue != null) {
            inputBox.setValue(initialValue);
        }
        addQloudWidget(inputBox);
    }

    private void initSyncTab(int x, int panelW) {
        boolean trusted = service.config().isTrusted();
        boolean pending = service.config().isPendingApproval();
        int curY = 40;

        if (pending) {
            List<UiFlowLayout.Item> rowItems = List.of(
                    new UiFlowLayout.Item("check", 142, 20),
                    new UiFlowLayout.Item("unlock", 118, 20)
            );
            UiFlowLayout.Result row1 = UiFlowLayout.layoutRows(x, curY, panelW, GAP, GAP, rowItems);
            Map<String, ButtonSpec> specs = new LinkedHashMap<>();
            specs.put("check", new ButtonSpec(Component.literal("Check Approval"), QloudButton.Variant.PRIMARY, this::checkPendingApproval));
            specs.put("unlock", new ButtonSpec(Component.literal("Unlock w/ Key"), QloudButton.Variant.SECONDARY, this::unlockWithRecoveryKey));
            addFlowButtons(row1, specs);
            curY += row1.totalHeight() + GAP;

            placeStyledEditBox(x, curY, panelW, 120, "", Component.literal("Recovery Key"));
            curY += 20;
            this.contentTop = curY + GAP;
        } else if (!trusted) {
            List<UiFlowLayout.Item> rowItems = List.of(
                    new UiFlowLayout.Item("enable", 146, 20),
                    new UiFlowLayout.Item("adv", 128, 20),
                    new UiFlowLayout.Item("support", 110, 20)
            );
            UiFlowLayout.Result row1 = UiFlowLayout.layoutRows(x, curY, panelW, GAP, GAP, rowItems);
            Map<String, ButtonSpec> specs = new LinkedHashMap<>();
            specs.put("enable", new ButtonSpec(Component.literal("Enable Cloud Sync"), QloudButton.Variant.PRIMARY, this::triggerLinkAccount));
            specs.put("adv", new ButtonSpec(Component.literal("Advanced"), QloudButton.Variant.SECONDARY, () -> {
                activeTab = Tab.ADVANCED;
                advancedSection = AdvancedSection.SERVER_DEVICES;
                init();
            }));
            specs.put("support", new ButtonSpec(Component.translatable("qloudsettings.cloud.support_btn"), QloudButton.Variant.SECONDARY, () -> showSupportDetails = !showSupportDetails));
            addFlowButtons(row1, specs);
            curY += row1.totalHeight();
            this.contentTop = curY + GAP;
        } else {
            boolean autoSync = service.config().autoSyncEnabled();
            boolean hasUndo = service.hasUndoableAutoSync();

            List<UiFlowLayout.Item> rowItems = new ArrayList<>();
            rowItems.add(new UiFlowLayout.Item("autosync", 96, 20));
            rowItems.add(new UiFlowLayout.Item("push", 70, 20));
            rowItems.add(new UiFlowLayout.Item("pull", 70, 20));
            if (hasUndo) {
                rowItems.add(new UiFlowLayout.Item("undo", 104, 20));
            }
            rowItems.add(new UiFlowLayout.Item("support", 98, 20));

            UiFlowLayout.Result row1 = UiFlowLayout.layoutRows(x, curY, panelW, GAP, GAP, rowItems);
            for (UiFlowLayout.Placed p : row1.items()) {
                switch (p.id()) {
                    case "autosync" -> {
                        QloudCheckbox box = new QloudCheckbox(
                                p.x(), p.y(), p.width(), p.height(),
                                Component.translatable("qloudsettings.auto_sync"), autoSync, this::toggleAutoSync
                        );
                        McCompat.setTooltip(box, Component.translatable("qloudsettings.auto_sync.tooltip"));
                        addQloudWidget(box);
                    }
                    case "push", "pull" -> {
                        boolean push = "push".equals(p.id());
                        QloudButton b = new QloudButton(
                                p.x(), p.y(), p.width(), p.height(),
                                Component.translatable(push ? "qloudsettings.push" : "qloudsettings.pull"),
                                push ? QloudButton.Variant.PRIMARY : QloudButton.Variant.SECONDARY,
                                "qloudsettings",
                                push ? "textures/gui/push_icon.png" : "textures/gui/pull_icon.png",
                                () -> triggerSyncAction(push ? QloudService.SyncAction.PUSH : QloudService.SyncAction.PULL)
                        );
                        McCompat.setTooltip(b, Component.translatable(push ? "qloudsettings.push.tooltip" : "qloudsettings.pull.tooltip"));
                        addQloudWidget(b);
                    }
                    case "undo" -> addQloudWidget(new QloudButton(
                            p.x(), p.y(), p.width(), p.height(),
                            Component.literal("Undo Last Sync"), QloudButton.Variant.WARNING, this::triggerUndoAutoSync
                    ));
                    case "support" -> addQloudWidget(new QloudButton(
                            p.x(), p.y(), p.width(), p.height(),
                            Component.translatable("qloudsettings.cloud.support_btn"), QloudButton.Variant.SECONDARY,
                            () -> showSupportDetails = !showSupportDetails
                    ));
                    default -> { }
                }
            }
            curY += row1.totalHeight();

            if (recoveryKeyNotice != null) {
                curY += GAP;
                List<UiFlowLayout.Item> keyItems = List.of(
                        new UiFlowLayout.Item("copy", 126, 20),
                        new UiFlowLayout.Item("save", 136, 20),
                        new UiFlowLayout.Item("dismiss", 82, 20)
                );
                UiFlowLayout.Result row2 = UiFlowLayout.layoutRows(x, curY, panelW, GAP, GAP, keyItems);
                Map<String, ButtonSpec> keySpecs = new LinkedHashMap<>();
                keySpecs.put("copy", new ButtonSpec(Component.literal("Copy Key"), QloudButton.Variant.PRIMARY, () -> {
                    copyRecoveryKey();
                }));
                keySpecs.put("save", new ButtonSpec(Component.literal("Save to File..."), QloudButton.Variant.SECONDARY, this::saveRecoveryKeyFile));
                keySpecs.put("dismiss", new ButtonSpec(Component.literal("Dismiss"), QloudButton.Variant.SECONDARY, () -> {
                    recoveryKeyNotice = null;
                    init();
                }));
                addFlowButtons(row2, keySpecs);
                curY += row2.totalHeight();
            } else if (service.pendingJoinDevice() != null) {
                curY += GAP;
                QloudService.DeviceListItem pendingDev = service.pendingJoinDevice();
                List<UiFlowLayout.Item> joinItems = List.of(
                        new UiFlowLayout.Item("approve", 184, 20),
                        new UiFlowLayout.Item("ignore", 76, 20)
                );
                UiFlowLayout.Result row2 = UiFlowLayout.layoutRows(x, curY, panelW, GAP, GAP, joinItems);
                Map<String, ButtonSpec> joinSpecs = new LinkedHashMap<>();
                joinSpecs.put("approve", new ButtonSpec(
                        Component.literal("Approve " + pendingDev.deviceName()),
                        QloudButton.Variant.WARNING,
                        () -> McCompat.setScreen(new QloudPendingDeviceScreen(this, service, pendingDev))
                ));
                joinSpecs.put("ignore", new ButtonSpec(
                        Component.literal("Ignore"),
                        QloudButton.Variant.SECONDARY,
                        () -> {
                            service.ignorePendingJoinDevice(pendingDev.id());
                            init();
                        }
                ));
                addFlowButtons(row2, joinSpecs);
                curY += row2.totalHeight();
            }
            this.contentTop = curY + GAP;
        }
    }

    private void initAdvancedTab(int x, int panelW) {
        int curY = 40;
        int secCount = AdvancedSection.values().length;
        int secW = (panelW - GAP * (secCount - 1)) / secCount;
        for (int i = 0; i < secCount; i++) {
            AdvancedSection sec = AdvancedSection.values()[i];
            int sx = x + i * (secW + GAP);
            int w = (i == secCount - 1) ? (x + panelW - sx) : secW;
            addQloudWidget(new QloudButton(
                    sx, curY, w, 20,
                    Component.literal(sec.label),
                    sec == advancedSection ? QloudButton.Variant.TAB_ACTIVE : QloudButton.Variant.TAB,
                    () -> {
                        advancedSection = sec;
                        targetScrollOffset = 0;
                        scrollOffset = 0;
                        if (sec == AdvancedSection.SERVER_DEVICES && service.config().isTrusted()) {
                            refreshCloudDevices();
                        }
                        init();
                    }
            ));
        }
        curY += 20 + GAP;

        if (advancedSection == AdvancedSection.PROFILES) {
            int saveW = 120;
            int boxW = Math.max(100, panelW - saveW - GAP);
            placeStyledEditBox(x, curY, boxW, 48, "My Profile", Component.literal("Profile name"));
            addQloudWidget(new QloudButton(
                    x + boxW + GAP, curY, panelW - boxW - GAP, 20,
                    Component.translatable("qloudsettings.profiles.save_current"),
                    QloudButton.Variant.PRIMARY,
                    this::saveCurrentProfile
            ));
            this.contentTop = curY + 20 + GAP;
        } else if (advancedSection == AdvancedSection.MODS) {
            boolean modSyncOn = service.config().modConfigSyncEnabled();
            List<UiFlowLayout.Item> modControls = new ArrayList<>();
            modControls.add(new UiFlowLayout.Item("toggle", 142, 20));
            for (TierFilter f : TierFilter.values()) {
                int fw = f == TierFilter.ALL ? 48 : 64;
                modControls.add(new UiFlowLayout.Item("f_" + f.name(), fw, 20));
            }
            UiFlowLayout.Result flow = UiFlowLayout.layoutRows(x, curY, panelW, GAP, GAP, modControls);
            Map<String, ButtonSpec> specs = new LinkedHashMap<>();
            specs.put("toggle", new ButtonSpec(
                    Component.literal("Mod Sync: " + (modSyncOn ? "ON" : "OFF")),
                    modSyncOn ? QloudButton.Variant.SUCCESS : QloudButton.Variant.SECONDARY,
                    () -> {
                        try {
                            service.updateConfig(service.config().withModConfigSyncEnabled(!modSyncOn));
                            init();
                        } catch (IOException e) {
                            showBanner(e.getMessage(), QloudTheme.DANGER);
                        }
                    }
            ));
            for (TierFilter filter : TierFilter.values()) {
                specs.put("f_" + filter.name(), new ButtonSpec(
                        Component.literal(filter.label),
                        tierFilter == filter ? QloudButton.Variant.PRIMARY : QloudButton.Variant.SECONDARY,
                        () -> {
                            tierFilter = filter;
                            targetScrollOffset = 0;
                            scrollOffset = 0;
                            init();
                        }
                ));
            }
            addFlowButtons(flow, specs);
            this.contentTop = curY + flow.totalHeight() + GAP;
        } else if (advancedSection == AdvancedSection.SERVER_DEVICES) {
            boolean trusted = service.config().isTrusted();
            String customUrl = service.config().customServerUrl();
            placeStyledEditBox(
                    x, curY, panelW, 120,
                    customUrl == null ? "" : customUrl,
                    Component.literal(trusted ? "Web Code or Server URL" : "Custom Server URL")
            );
            curY += 20 + GAP;

            List<UiFlowLayout.Item> srvItems = new ArrayList<>();
            if (trusted) {
                srvItems.add(new UiFlowLayout.Item("code", 118, 20));
                srvItems.add(new UiFlowLayout.Item("url", 86, 20));
                srvItems.add(new UiFlowLayout.Item("refresh", 118, 20));
            } else {
                srvItems.add(new UiFlowLayout.Item("url", 132, 20));
            }
            if (staleSecretsCount > 0) {
                srvItems.add(new UiFlowLayout.Item("clean", 146, 20));
            }

            UiFlowLayout.Result flow = UiFlowLayout.layoutRows(x, curY, panelW, GAP, GAP, srvItems);
            Map<String, ButtonSpec> specs = new LinkedHashMap<>();
            if (trusted) {
                specs.put("code", new ButtonSpec(Component.literal("Approve Code"), QloudButton.Variant.PRIMARY, this::approveBrowserCode));
                specs.put("url", new ButtonSpec(Component.literal("Save URL"), QloudButton.Variant.SECONDARY, this::saveCustomServerUrl));
                specs.put("refresh", new ButtonSpec(Component.literal("Refresh Devices"), QloudButton.Variant.SECONDARY, this::refreshCloudDevices));
            } else {
                specs.put("url", new ButtonSpec(Component.literal("Save Custom URL"), QloudButton.Variant.PRIMARY, this::saveCustomServerUrl));
            }
            if (staleSecretsCount > 0) {
                specs.put("clean", new ButtonSpec(
                        Component.literal("Clean Legacy (" + staleSecretsCount + ")"),
                        QloudButton.Variant.WARNING,
                        () -> {
                            try {
                                int cleaned = service.cleanOtherSecretFiles();
                                staleSecretsCount = service.countOtherSecretFiles();
                                showBanner("Removed " + cleaned + " legacy secret file(s).", QloudTheme.SUCCESS);
                                init();
                            } catch (IOException e) {
                                showBanner("Cleanup failed: " + e.getMessage(), QloudTheme.DANGER);
                            }
                        }
                ));
            }
            addFlowButtons(flow, specs);
            this.contentTop = curY + flow.totalHeight() + GAP;
        }
    }

    private int panelWidth() {
        return Math.min(520, width - 24);
    }

    private int panelX(int panelW) {
        return (width - panelW) / 2;
    }

    private int viewportBottom() {
        return height - 40;
    }

    private void switchTab(Tab next) {
        this.activeTab = next;
        this.targetScrollOffset = 0;
        this.scrollOffset = 0;
        if (next == Tab.ADVANCED && advancedSection == AdvancedSection.SERVER_DEVICES && service.config().isTrusted()) {
            refreshCloudDevices();
        }
        init();
    }

    private void toggleAutoSync(boolean enabled) {
        try {
            service.setAutoSyncEnabled(enabled);
            showBanner(
                    enabled ? "Auto sync on: changes upload and apply by themselves."
                            : "Auto sync off: use Push and Pull to sync.",
                    0xFF2DD4BF
            );
            init();
        } catch (IOException e) {
            showBanner("Failed to save preference: " + e.getMessage(), QloudTheme.DANGER);
        }
    }

    private void triggerSyncAction(QloudService.SyncAction action) {
        boolean push = action == QloudService.SyncAction.PUSH;
        showBanner(push ? "Pushing your settings..." : "Pulling the newest settings...", QloudTheme.BRAND_SOFT);
        McCompat.saveOptionsNow();
        service.syncNowAsync(action, null).whenComplete((result, err) -> {
            if (minecraft == null) {
                return;
            }
            minecraft.execute(() -> {
                QloudService.SyncNowResult r = err != null ? QloudService.SyncNowResult.OFFLINE : result;
                switch (r) {
                    case UPLOADED -> showBanner("Pushed your settings to the cloud.", QloudTheme.SUCCESS);
                    case DOWNLOADED -> showBanner("Pulled the newest settings from the cloud.", QloudTheme.SUCCESS);
                    case UP_TO_DATE -> showBanner(push ? "The cloud already has your latest settings."
                            : "No new settings in the cloud.", 0xFF2DD4BF);
                    case BUSY -> showBanner("Already syncing, one moment...", QloudTheme.WARNING);
                    case NOT_LINKED -> showBanner("Enable Cloud Sync first.", QloudTheme.WARNING);
                    default -> showBanner("Couldn't reach the Qloud server. Try again in a moment.", QloudTheme.DANGER);
                }
                refreshData();
                init();
            });
        });
    }

    private void triggerUndoAutoSync() {
        try {
            if (service.undoLastAutoSync()) {
                refreshData();
                showBanner("Reverted last automatic sync and pushed undo.", QloudTheme.SUCCESS);
                init();
            } else {
                showBanner("Nothing to undo.", QloudTheme.WARNING);
            }
        } catch (IOException e) {
            showBanner("Undo failed: " + e.getMessage(), QloudTheme.DANGER);
        }
    }

    private void saveRecoveryKeyFile() {
        if (recoveryKeyNotice == null || savingRecoveryKey) {
            return;
        }
        savingRecoveryKey = true;
        final String keyToSave = recoveryKeyNotice;
        final Path defaultPath = service.defaultRecoveryKeySavePath();
        showBanner("Choose where to save your recovery key (avoid cloud-synced folders)...", QloudTheme.BRAND_SOFT);
        McCompat.showSaveFileDialogAsync(
                "Save Qloud Recovery Key (keep offline)",
                defaultPath,
                "*.txt",
                "Text files (*.txt)"
        ).thenApplyAsync(chosenOpt -> chosenOpt.map(chosen -> {
            try {
                return service.saveRecoveryKeyToFile(keyToSave, chosen);
            } catch (IOException e) {
                throw new RuntimeException(e.getMessage(), e);
            }
        })).whenComplete((savedOpt, err) -> {
            if (minecraft == null) {
                savingRecoveryKey = false;
                return;
            }
            minecraft.execute(() -> {
                savingRecoveryKey = false;
                if (err != null) {
                    Throwable cause = err.getCause() != null ? err.getCause() : err;
                    showBanner("Save failed: " + cause.getMessage(), QloudTheme.DANGER);
                } else if (savedOpt.isEmpty()) {
                    showBanner("Recovery key save cancelled.", QloudTheme.TEXT_MUTED);
                } else {
                    Path savedPath = savedOpt.get();
                    if (QloudService.looksLikeCloudSyncedPath(savedPath)) {
                        showBanner("Saved to " + savedPath.getFileName() + " — WARNING: cloud-synced folder! Move offline.", QloudTheme.WARNING);
                    } else {
                        showBanner("Saved recovery key to " + savedPath.getFileName() + " (keep offline).", QloudTheme.SUCCESS);
                    }
                }
            });
        });
    }

    private void saveCurrentProfile() {
        String name = inputBox != null ? inputBox.getValue().trim() : "";
        if (name.isEmpty()) {
            showBanner("Enter a profile name first.", QloudTheme.WARNING);
            return;
        }
        try {
            LocalProfile saved = service.saveCurrentAsProfile(name, "Captured in-game");
            refreshData();
            showBanner("Saved profile '" + saved.name() + "'", QloudTheme.SUCCESS);
        } catch (IOException e) {
            showBanner("Save failed: " + e.getMessage(), QloudTheme.DANGER);
        }
    }

    private void reviewRemoteProfile(LocalProfile remoteProfile) {
        try {
            var diff = service.previewApply(remoteProfile);
            McCompat.setScreen(new QloudDiffPreviewScreen(this, service, remoteProfile, diff));
        } catch (IOException e) {
            showBanner("Preview failed: " + e.getMessage(), QloudTheme.DANGER);
        }
    }

    private void triggerLinkAccount() {
        showBanner("Enabling Qloud Sync via Mojang session...", QloudTheme.BRAND_SOFT);
        service.linkAccountAsync().whenComplete((outcome, err) -> {
            if (minecraft == null) {
                return;
            }
            minecraft.execute(() -> {
                if (err != null) {
                    showBanner("Enable failed: " + err.getMessage(), QloudTheme.DANGER);
                } else if (outcome.pendingApproval()) {
                    showBanner("New PC pending approval! Fingerprint: " + outcome.fingerprint(), QloudTheme.WARNING);
                    init();
                } else {
                    recoveryKeyNotice = outcome.recoveryKey();
                    Runnable askToast = () -> McCompat.showToast(
                            Component.translatable("qloudsettings.toast.remote_title"),
                            Component.translatable("qloudsettings.toast.remote_body")
                    );
                    service.startSseIfLinked(askToast);
                    refreshData();
                    targetScrollOffset = 0;
                    scrollOffset = 0;
                    showBanner("Cloud Sync enabled! Save your recovery key.", QloudTheme.SUCCESS);
                    init();
                }
            });
        });
    }

    private void checkPendingApproval() {
        service.checkPendingApprovalAsync().whenComplete((trusted, err) -> {
            if (minecraft == null) {
                return;
            }
            minecraft.execute(() -> {
                if (err != null) {
                    showBanner("Check failed: " + err.getMessage(), QloudTheme.DANGER);
                } else if (Boolean.TRUE.equals(trusted)) {
                    Runnable askToast = () -> McCompat.showToast(
                            Component.translatable("qloudsettings.toast.remote_title"),
                            Component.translatable("qloudsettings.toast.remote_body")
                    );
                    service.startSseIfLinked(askToast);
                    service.runStartupSync(askToast);
                    showBanner("PC approved & passive sync unlocked!", QloudTheme.SUCCESS);
                    init();
                } else {
                    showBanner("Still waiting for approval from another PC or Recovery Key.", QloudTheme.WARNING);
                }
            });
        });
    }

    private void unlockWithRecoveryKey() {
        String key = inputBox != null ? inputBox.getValue().trim() : "";
        if (key.isEmpty()) {
            showBanner("Paste your recovery key first.", QloudTheme.WARNING);
            return;
        }
        service.recoverWithKeyAsync(key).whenComplete((ignored, err) -> {
            if (minecraft == null) {
                return;
            }
            minecraft.execute(() -> {
                if (err != null) {
                    showBanner("Recovery failed: " + err.getMessage(), QloudTheme.DANGER);
                } else {
                    Runnable askToast = () -> McCompat.showToast(
                            Component.translatable("qloudsettings.toast.remote_title"),
                            Component.translatable("qloudsettings.toast.remote_body")
                    );
                    service.startSseIfLinked(askToast);
                    service.runStartupSync(askToast);
                    showBanner("Unlocked with recovery key! Passive sync active.", QloudTheme.SUCCESS);
                    init();
                }
            });
        });
    }

    private void refreshCloudDevices() {
        service.listDevicesAsync().whenComplete((list, err) -> {
            if (minecraft == null) {
                return;
            }
            minecraft.execute(() -> {
                if (err == null) {
                    cloudDevices = list;
                }
            });
        });
    }

    private void approveBrowserCode() {
        String code = inputBox != null ? inputBox.getValue().trim() : "";
        if (code.isEmpty() || code.startsWith("http")) {
            showBanner("Enter the short link code shown on the web dashboard.", QloudTheme.WARNING);
            return;
        }
        service.approveBrowserCodeAsync(code).whenComplete((ignored, err) -> {
            if (minecraft == null) {
                return;
            }
            minecraft.execute(() -> {
                if (err != null) {
                    showBanner("Approval failed: " + err.getMessage(), QloudTheme.DANGER);
                } else {
                    showBanner("Approved browser device " + code.toUpperCase(), QloudTheme.SUCCESS);
                    refreshCloudDevices();
                }
            });
        });
    }

    private void saveCustomServerUrl() {
        String url = inputBox != null ? inputBox.getValue().trim() : "";
        try {
            service.updateConfig(service.config().withCustomServerUrl(url));
            showBanner(url.isEmpty() ? "Cleared custom server URL." : "Saved custom server URL.", 0xFF2DD4BF);
        } catch (IOException e) {
            showBanner("Failed to save URL: " + e.getMessage(), QloudTheme.DANGER);
        }
    }

    @Override
    protected boolean onMouseScroll(double mouseX, double mouseY, double deltaY) {
        int viewH = Math.max(40, viewportBottom() - contentTop);
        int maxScroll = Math.max(0, lastContentHeight - viewH);
        targetScrollOffset = Math.max(0.0, Math.min(maxScroll, targetScrollOffset - deltaY * 24.0));
        return true;
    }

    @Override
    protected boolean onMouseClick(double mouseX, double mouseY, int button) {
        if (button != 0) {
            return false;
        }
        if (mouseY >= contentTop && mouseY <= viewportBottom()) {
            for (int i = 0; i < inlineActions.size(); i++) {
                InlineAction act = inlineActions.get(i);
                if (act.contains(mouseX, mouseY)) {
                    pressedInlineId = act.id();
                    focusedInlineIndex = i;
                    act.action().run();
                    return true;
                }
            }
        }
        focusedInlineIndex = -1;
        return false;
    }

    @Override
    protected boolean onMouseRelease(double mouseX, double mouseY, int button) {
        if (pressedInlineId != null) {
            pressedInlineId = null;
            return true;
        }
        return false;
    }

    @Override
    protected boolean onKeyPress(int keyCode) {
        if (inlineActions.isEmpty() || (inputBox != null && inputBox.isFocused())) {
            return false;
        }
        // Up=265, Down=264, Enter=257, Space=32
        if (keyCode == 264) {
            focusedInlineIndex = (focusedInlineIndex + 1) % inlineActions.size();
            return true;
        }
        if (keyCode == 265) {
            focusedInlineIndex = focusedInlineIndex <= 0 ? inlineActions.size() - 1 : focusedInlineIndex - 1;
            return true;
        }
        if ((keyCode == 257 || keyCode == 32) && focusedInlineIndex >= 0 && focusedInlineIndex < inlineActions.size()) {
            inlineActions.get(focusedInlineIndex).action().run();
            return true;
        }
        return false;
    }

    private List<ModCompatibilityScanner.DetectedMod> filteredMods() {
        if (tierFilter == TierFilter.ALL) {
            return detectedMods;
        }
        List<ModCompatibilityScanner.DetectedMod> out = new ArrayList<>();
        for (ModCompatibilityScanner.DetectedMod mod : detectedMods) {
            if (mod.tier().name().equals(tierFilter.name())) {
                out.add(mod);
            }
        }
        return out;
    }

    @Override
    protected void renderContent(UiCanvas canvas, int mouseX, int mouseY, float dtSeconds) {
        int panelW = panelWidth();
        int x = panelX(panelW);
        inlineActions.clear();

        // Fixed top header bar with Layered Counter logo + title
        canvas.fill(0, 0, width, 34, QloudTheme.BAR_BG);
        canvas.fill(0, 0, width, 2, QloudTheme.BRAND_BLUE);
        canvas.drawTexture("qloudsettings", "textures/gui/logo_icon.png", x, 9, 16, 16);
        canvas.drawText(Component.translatable("qloudsettings.name"), x + 22, 13, QloudTheme.TEXT_PRIMARY);
        canvas.fill(0, 34, width, 35, QloudTheme.BORDER_SUBTLE);

        // Animated indicator under Sync / Advanced tab
        int tabW = panelW < 420 ? 74 : 88;
        int tab2X = x + panelW - tabW;
        int tab1X = tab2X - tabW - GAP;
        float targetX = activeTab == Tab.SYNC ? tab1X : tab2X;
        if (tabIndicatorX == 0f) {
            tabIndicatorX = targetX;
        } else {
            tabIndicatorX += (targetX - tabIndicatorX) * Math.min(1.0f, dtSeconds * 16.0f);
        }
        canvas.fill(Math.round(tabIndicatorX), 28, Math.round(tabIndicatorX) + tabW, 30, QloudTheme.BRAND_BLUE);

        if (inputBox != null && inputFrameW > 0) {
            boolean boxHovered = mouseX >= inputFrameX && mouseX <= inputFrameX + inputFrameW
                    && mouseY >= inputFrameY && mouseY <= inputFrameY + inputFrameH;
            canvas.drawStyledEditBoxFrame(inputFrameX, inputFrameY, inputFrameW, inputFrameH, inputBox, boxHovered);
        }

        int viewTop = contentTop + slideOffsetY();
        int viewBottom = viewportBottom();
        int viewH = Math.max(40, viewBottom - viewTop);

        canvas.enableScissor(x - 2, viewTop, x + panelW + 6, viewBottom);
        int startY = viewTop - (int) Math.round(scrollOffset);
        int endY = switch (activeTab) {
            case SYNC -> renderSyncViewport(canvas, x, panelW, startY, viewTop, viewBottom, mouseX, mouseY);
            case ADVANCED -> switch (advancedSection) {
                case PROFILES -> renderProfilesViewport(canvas, x, panelW, startY, viewTop, viewBottom, mouseX, mouseY);
                case MODS -> renderModsViewport(canvas, x, panelW, startY, viewTop, viewBottom, mouseX, mouseY);
                case SERVER_DEVICES -> renderServerDevicesViewport(canvas, x, panelW, startY, viewTop, viewBottom, mouseX, mouseY);
            };
        };
        canvas.disableScissor();

        lastContentHeight = Math.max(0, endY - startY);
        int maxScroll = Math.max(0, lastContentHeight - viewH);
        if (targetScrollOffset > maxScroll) {
            targetScrollOffset = maxScroll;
        }
        canvas.drawScrollbar(x + panelW + 2, viewTop, viewBottom, scrollOffset, maxScroll);

        // Fixed bottom footer bar so scrollable content never collides with Close
        canvas.fill(0, height - 34, width, height, QloudTheme.BAR_BG);
        canvas.fill(0, height - 35, width, height - 34, QloudTheme.BORDER_SUBTLE);
    }

    private int drawWrappedCard(
            UiCanvas canvas,
            int x,
            int y,
            int w,
            int bg,
            int border,
            int accent,
            List<CardLine> rawLines
    ) {
        int textMaxW = Math.max(80, w - 24);
        List<CardLine> wrapped = new ArrayList<>();
        for (CardLine line : rawLines) {
            for (String s : canvas.wrapLines(line.text(), textMaxW)) {
                wrapped.add(new CardLine(s, line.color()));
            }
        }
        int cardH = 14 + wrapped.size() * 13;
        canvas.fillCard(x, y, w, cardH, bg, border, accent);
        int ty = y + 9;
        for (CardLine line : wrapped) {
            canvas.drawText(line.text(), x + 12, ty, line.color());
            ty += 13;
        }
        return y + cardH + GAP;
    }

    private record CardLine(String text, int color) {
    }

    /**
     * Recovery key card: the key sits in a click-to-copy box (mouse, or keyboard focus + Enter/Space)
     * with a hover state and a "Copied to clipboard" confirmation for a few seconds afterwards.
     */
    private int drawRecoveryKeyCard(
            UiCanvas canvas, int x, int w, int y, int viewTop, int viewBottom, int mouseX, int mouseY
    ) {
        int innerX = x + 12;
        int innerW = Math.max(80, w - 24);
        List<String> title = canvas.wrapLines("SAVE YOUR RECOVERY KEY. It's shown only once.", innerW);
        List<String> keyLines = canvas.wrapLines(recoveryKeyNotice, innerW - 16);
        List<String> warn = canvas.wrapLines(
                "Keep it somewhere safe, like a password manager. Not in a cloud-synced folder "
                        + "(OneDrive, Dropbox, iCloud, Google Drive).", innerW);
        int boxH = 6 + keyLines.size() * 12 + 14;
        int cardH = 9 + title.size() * 13 + 3 + boxH + 7 + warn.size() * 13 + 2;
        canvas.fillCard(x, y, w, cardH, 0xF02B1604, QloudTheme.WARNING, QloudTheme.WARNING_GOLD);

        int ty = y + 9;
        for (String line : title) {
            canvas.drawText(line, innerX, ty, QloudTheme.WARNING_TEXT);
            ty += 13;
        }
        int boxY = ty + 3;

        int idx = inlineActions.size();
        inlineActions.add(new InlineAction("copy-recovery-key", innerX, boxY, innerW, boxH, this::copyRecoveryKey));
        boolean hovered = mouseX >= innerX && mouseX <= innerX + innerW
                && mouseY >= boxY && mouseY <= boxY + boxH
                && mouseY >= viewTop && mouseY <= viewBottom;
        boolean focused = idx == focusedInlineIndex;
        boolean copied = System.currentTimeMillis() < recoveryKeyCopiedUntilMs;

        int border = copied ? QloudTheme.SUCCESS : (hovered || focused ? QloudTheme.BRAND_SOFT : QloudTheme.BORDER_CONTROL);
        canvas.fill(innerX, boxY, innerX + innerW, boxY + boxH, hovered ? QloudTheme.SURFACE_HOVER : QloudTheme.BRAND_INK);
        canvas.outline(innerX, boxY, innerW, boxH, border);
        if (focused) {
            canvas.outline(innerX + 1, boxY + 1, innerW - 2, boxH - 2, QloudTheme.FOCUS_RING);
        }
        int ky = boxY + 6;
        for (String line : keyLines) {
            canvas.drawText(line, innerX + 8, ky, QloudTheme.TEXT_PRIMARY);
            ky += 12;
        }
        if (copied) {
            canvas.drawTexture("qloudsettings", "textures/gui/check_icon.png", innerX + 8, ky, 8, 8);
            canvas.drawText("Copied to clipboard", innerX + 20, ky, QloudTheme.SUCCESS);
        } else {
            canvas.drawText(hovered || focused ? "Click to copy" : "Click the key to copy it",
                    innerX + 8, ky, hovered || focused ? QloudTheme.BRAND_PALE : QloudTheme.TEXT_MUTED);
        }

        ty = boxY + boxH + 7;
        for (String line : warn) {
            canvas.drawText(line, innerX, ty, 0xFFFCA5A5);
            ty += 13;
        }
        return y + cardH + GAP;
    }

    private void copyRecoveryKey() {
        if (recoveryKeyNotice == null) {
            return;
        }
        McCompat.copyToClipboard(recoveryKeyNotice);
        recoveryKeyCopiedUntilMs = System.currentTimeMillis() + 3000L;
        showBanner("Recovery key copied. Paste it somewhere safe.", QloudTheme.SUCCESS);
    }

    private int renderSyncViewport(
            UiCanvas canvas, int x, int panelW, int curY, int viewTop, int viewBottom, int mouseX, int mouseY
    ) {
        var cfg = service.config();
        var manifest = service.currentManifestOrFallback();
        String activeApi = SyncEngine.resolveApiUrl(cfg);

        // Show recovery key first so it's immediately visible & never clipped on GUI scale 4
        if (recoveryKeyNotice != null) {
            curY = drawRecoveryKeyCard(canvas, x, panelW, curY, viewTop, viewBottom, mouseX, mouseY);
        }

        if (cfg.isTrusted() && service.pendingJoinDevice() != null) {
            QloudService.DeviceListItem pd = service.pendingJoinDevice();
            curY = drawWrappedCard(
                    canvas, x, curY, panelW, 0xE61E1B4B, QloudTheme.WARNING, QloudTheme.WARNING,
                    List.of(
                            new CardLine("New PC wants to join: " + pd.deviceName(), QloudTheme.WARNING_TEXT),
                            new CardLine("Fingerprint: " + pd.fingerprint() + " (use Approve above)", QloudTheme.TEXT_SECONDARY)
                    )
            );
        }

        if (cfg.isTrusted()) {
            int queuedCount = cfg.queuedLaunchSettings().size();
            String modeLine = (cfg.autoSyncEnabled() ? "Auto sync: on" : "Auto sync: off · use Push / Pull")
                    + " · Hardware keys stay local"
                    + (queuedCount > 0 ? " · " + queuedCount + " queued" : "");
            curY = drawWrappedCard(
                    canvas, x, curY, panelW, QloudTheme.SURFACE, QloudTheme.BORDER_SUBTLE, QloudTheme.SUCCESS,
                    List.of(
                            new CardLine((cfg.autoSyncEnabled() ? "Auto Sync On (" : "Cloud Sync Linked (")
                                    + cfg.linkedAccountName() + ")", cfg.autoSyncEnabled() ? 0xFF86EFAC : 0xFFFDE68A),
                            new CardLine(cfg.autoSyncEnabled()
                                    ? "Changes in Options sync and apply automatically across your instances & PCs."
                                    : "Nothing syncs by itself. Push uploads this PC's settings, Pull gets the newest.",
                                    QloudTheme.TEXT_PRIMARY),
                            new CardLine(modeLine, QloudTheme.TEXT_MUTED),
                            new CardLine("API: " + (activeApi != null ? activeApi : "unconfigured"), QloudTheme.TEXT_DIM)
                    )
            );
        } else if (cfg.isPendingApproval()) {
            curY = drawWrappedCard(
                    canvas, x, curY, panelW, QloudTheme.SURFACE, QloudTheme.BORDER_SUBTLE, QloudTheme.WARNING,
                    List.of(
                            new CardLine("Waiting for PC Approval (" + cfg.linkedAccountName() + ")", QloudTheme.WARNING_TEXT),
                            new CardLine("PC Fingerprint: " + service.currentDeviceFingerprint(), 0xFFFEF3C7),
                            new CardLine("Approve on your linked PC or paste your Recovery Key above.", QloudTheme.TEXT_MUTED),
                            new CardLine("Same-PC instances share your encrypted identity automatically.", QloudTheme.TEXT_DIM)
                    )
            );
        } else {
            curY = drawWrappedCard(
                    canvas, x, curY, panelW, QloudTheme.SURFACE, QloudTheme.BORDER_SUBTLE, QloudTheme.BRAND_BLUE,
                    List.of(
                            new CardLine("Local-Only Mode (Cloud sync off)", QloudTheme.TEXT_PRIMARY),
                            new CardLine("Click 'Enable Cloud Sync' above to encrypt & sync your settings everywhere.", QloudTheme.TEXT_SECONDARY),
                            new CardLine(
                                    activeApi != null ? "Ready to connect: " + activeApi : "Set Custom Server URL in Advanced.",
                                    activeApi != null ? 0xFF2DD4BF : QloudTheme.WARNING_GOLD
                            ),
                            new CardLine("Zero network traffic until you click Enable Cloud Sync.", QloudTheme.TEXT_DIM)
                    )
            );
        }

        if (showSupportDetails) {
            curY = drawWrappedCard(
                    canvas, x, curY, panelW, QloudTheme.SURFACE, 0xFF2DD4BF, 0xFF2DD4BF,
                    List.of(
                            new CardLine("Support Qloud Settings (100% optional, zero locked features):", 0xFF99F6E4),
                            new CardLine("Donations help cover homelab storage, domain & backups: " + manifest.donateUrl(), QloudTheme.TEXT_SECONDARY)
                    )
            );
        }
        return curY;
    }

    private int renderProfilesViewport(
            UiCanvas canvas,
            int x,
            int panelW,
            int curY,
            int viewTop,
            int viewBottom,
            int mouseX,
            int mouseY
    ) {
        String activeId = service.config().activeProfileId();
        LocalProfile remotePending = service.pendingRemoteUpdate();

        if (remotePending != null) {
            curY = drawWrappedCard(
                    canvas, x, curY, panelW, 0xF0064E3B, 0xFF2DD4BF, 0xFF2DD4BF,
                    List.of(new CardLine("Cloud update ready for '" + remotePending.name() + "' — use Review Update below.", 0xFFCCFBF1))
            );
        }

        if (profiles.isEmpty()) {
            curY = drawWrappedCard(
                    canvas, x, curY, panelW, QloudTheme.SURFACE, QloudTheme.BORDER_SUBTLE, QloudTheme.BRAND_BLUE,
                    List.of(new CardLine("No saved profiles yet. Name one above and click Save Current.", QloudTheme.TEXT_MUTED))
            );
        } else {
            int btnH = 20;
            int applyW = 58;
            int exportW = 58;
            int exportX = x + panelW - exportW - 8;
            int applyX = exportX - applyW - GAP; // strict 8 px gap

            for (LocalProfile profile : profiles) {
                int cardH = 42;
                boolean visible = curY + cardH >= viewTop && curY <= viewBottom;
                if (visible) {
                    boolean active = profile.id().equals(activeId);
                    boolean rowHover = mouseX >= x && mouseX <= x + panelW && mouseY >= curY && mouseY <= curY + cardH
                            && mouseY >= viewTop && mouseY <= viewBottom;
                    canvas.fillCard(
                            x, curY, panelW, cardH,
                            rowHover ? QloudTheme.SURFACE_HOVER : QloudTheme.SURFACE,
                            active ? 0xFF2DD4BF : QloudTheme.BORDER_SUBTLE,
                            active ? 0xFF2DD4BF : QloudTheme.BRAND_BLUE
                    );
                    int textW = applyX - x - 18;
                    canvas.drawText(
                            canvas.trimToWidth(profile.name() + (active ? " [ACTIVE]" : ""), textW),
                            x + 10, curY + 8, QloudTheme.TEXT_PRIMARY
                    );
                    canvas.drawText(
                            canvas.trimToWidth(profile.settings().size() + " keys · " + profile.history().size() + " snapshots", textW),
                            x + 10, curY + 24, QloudTheme.TEXT_MUTED
                    );

                    drawRegisteredInline(
                            canvas, "apply:" + profile.id(), applyX, curY + 11, applyW, btnH,
                            "Apply", QloudTheme.BRAND_BLUE, QloudTheme.BRAND_SOFT, QloudTheme.TEXT_PRIMARY,
                            mouseX, mouseY, viewTop, viewBottom,
                            () -> reviewRemoteProfile(profile)
                    );
                    drawRegisteredInline(
                            canvas, "export:" + profile.id(), exportX, curY + 11, exportW, btnH,
                            "Export", QloudTheme.BRAND_INK, QloudTheme.BORDER_CONTROL, QloudTheme.TEXT_SECONDARY,
                            mouseX, mouseY, viewTop, viewBottom,
                            () -> service.exportPortableShareJson(profile).thenAccept(json -> {
                                McCompat.copyToClipboard(json);
                                if (minecraft != null) {
                                    minecraft.execute(() -> showBanner("Copied portable profile JSON to clipboard.", QloudTheme.BRAND_SOFT));
                                }
                            })
                    );
                }
                curY += cardH + GAP;
            }
        }

        if (curY + 14 >= viewTop && curY <= viewBottom) {
            canvas.drawText("Automatic Local Backups (Latest 10)", x, curY + 2, QloudTheme.TEXT_MUTED);
        }
        curY += 18;

        int restoreW = 74;
        int restoreX = x + panelW - restoreW - 8;
        for (int i = 0; i < backups.size(); i++) {
            LocalBackupStore.BackupEntry backup = backups.get(i);
            int cardH = 30;
            if (curY + cardH >= viewTop && curY <= viewBottom) {
                boolean rowHover = mouseX >= x && mouseX <= x + panelW && mouseY >= curY && mouseY <= curY + cardH
                        && mouseY >= viewTop && mouseY <= viewBottom;
                canvas.fillCard(
                        x, curY, panelW, cardH,
                        rowHover ? QloudTheme.SURFACE_HOVER : QloudTheme.SURFACE,
                        QloudTheme.BORDER_SUBTLE,
                        QloudTheme.TEXT_DIM
                );
                canvas.drawText(canvas.trimToWidth(backup.reason(), restoreX - x - 18), x + 10, curY + 11, QloudTheme.TEXT_SECONDARY);
                drawRegisteredInline(
                        canvas, "restore:" + i, restoreX, curY + 5, restoreW, 20,
                        "Restore", QloudTheme.BRAND_INK, QloudTheme.BRAND_BLUE, QloudTheme.BRAND_PALE,
                        mouseX, mouseY, viewTop, viewBottom,
                        () -> {
                            try {
                                service.restoreBackup(backup);
                                showBanner("Restored backup: " + backup.reason(), QloudTheme.SUCCESS);
                            } catch (IOException e) {
                                showBanner("Restore failed: " + e.getMessage(), QloudTheme.DANGER);
                            }
                        }
                );
            }
            curY += cardH + GAP;
        }
        return curY;
    }

    private int renderModsViewport(
            UiCanvas canvas,
            int x,
            int panelW,
            int curY,
            int viewTop,
            int viewBottom,
            int mouseX,
            int mouseY
    ) {
        List<ModCompatibilityScanner.DetectedMod> filtered = filteredMods();
        if (filtered.isEmpty()) {
            return drawWrappedCard(
                    canvas, x, curY, panelW, QloudTheme.SURFACE, QloudTheme.BORDER_SUBTLE, QloudTheme.BRAND_BLUE,
                    List.of(new CardLine("No mods matching this tier filter.", QloudTheme.TEXT_MUTED))
            );
        }

        float goldShimmer = pulse(1.2f);
        int goldBorder = goldShimmer > 0.5f ? QloudTheme.WARNING_GOLD : 0xFFD97706;
        int syncW = 72;
        int ctrlW = 80;
        int syncX = x + panelW - syncW - 8;
        int ctrlX = syncX - ctrlW - GAP; // strict 8 px gap

        for (ModCompatibilityScanner.DetectedMod mod : filtered) {
            int cardH = 44;
            if (curY + cardH >= viewTop && curY <= viewBottom) {
                int accent = switch (mod.tier()) {
                    case GOLDEN -> goldBorder;
                    case SILVER -> 0xFFCBD5E1;
                    case DIRT -> 0xFF92400E;
                };
                boolean rowHover = mouseX >= x && mouseX <= x + panelW && mouseY >= curY && mouseY <= curY + cardH
                        && mouseY >= viewTop && mouseY <= viewBottom;
                canvas.fillCard(
                        x, curY, panelW, cardH,
                        rowHover ? QloudTheme.SURFACE_HOVER : QloudTheme.SURFACE,
                        QloudTheme.BORDER_SUBTLE,
                        accent
                );
                int maxLeftW = (mod.tier() == SupportTier.GOLDEN ? ctrlX : syncX) - x - 18;
                canvas.drawText(
                        canvas.trimToWidth("[" + mod.tier().displayName().toUpperCase() + "] " + mod.name() + " v" + mod.version(), maxLeftW),
                        x + 10, curY + 8, QloudTheme.TEXT_PRIMARY
                );
                canvas.drawText(
                        canvas.trimToWidth(mod.description(), maxLeftW),
                        x + 10, curY + 24, QloudTheme.TEXT_MUTED
                );

                if (mod.tier() == SupportTier.GOLDEN) {
                    drawRegisteredInline(
                            canvas, "controls:" + mod.modId(), ctrlX, curY + 12, ctrlW, 20,
                            "Controls", QloudTheme.WARNING_BG, QloudTheme.WARNING_GOLD, QloudTheme.WARNING_TEXT,
                            mouseX, mouseY, viewTop, viewBottom,
                            () -> {
                                KnownModEntry entry = service.knownModsRegistry().mods().get(mod.modId());
                                if (entry != null) {
                                    McCompat.setScreen(new QloudGoldenModScreen(this, service, entry));
                                }
                            }
                    );
                }

                if (mod.tier() == SupportTier.DIRT) {
                    canvas.drawInlineControl(
                            syncX, curY + 12, syncW, 20,
                            "Locked", QloudTheme.SURFACE_DEEP, QloudTheme.BORDER_SUBTLE, QloudTheme.TEXT_DIM,
                            false, false, false
                    );
                } else {
                    boolean enabled = service.config().enabledModIds().contains(mod.modId());
                    drawRegisteredInline(
                            canvas, "modtoggle:" + mod.modId(), syncX, curY + 12, syncW, 20,
                            enabled ? "Synced" : "Off",
                            enabled ? QloudTheme.SUCCESS_BG : QloudTheme.BRAND_INK,
                            enabled ? 0xFF34D399 : QloudTheme.BORDER_CONTROL,
                            enabled ? QloudTheme.SUCCESS_TEXT : QloudTheme.TEXT_SECONDARY,
                            mouseX, mouseY, viewTop, viewBottom,
                            () -> {
                                try {
                                    service.toggleModEnabled(mod.modId());
                                    init();
                                } catch (IOException e) {
                                    showBanner(e.getMessage(), QloudTheme.DANGER);
                                }
                            }
                    );
                }
            }
            curY += cardH + GAP;
        }
        return curY;
    }

    private int renderServerDevicesViewport(
            UiCanvas canvas,
            int x,
            int panelW,
            int curY,
            int viewTop,
            int viewBottom,
            int mouseX,
            int mouseY
    ) {
        var cfg = service.config();
        var manifest = service.currentManifestOrFallback();
        String activeApi = SyncEngine.resolveApiUrl(cfg);

        curY = drawWrappedCard(
                canvas, x, curY, panelW, QloudTheme.SURFACE, QloudTheme.BORDER_SUBTLE,
                cfg.isTrusted() ? QloudTheme.SUCCESS : QloudTheme.TEXT_DIM,
                List.of(
                        new CardLine("API: " + (activeApi != null ? activeApi : "not configured"), QloudTheme.TEXT_SECONDARY),
                        new CardLine("Web: " + (manifest.web() != null ? manifest.web() : "https://qloud.q7sa.net"), QloudTheme.TEXT_SECONDARY),
                        new CardLine("Device ID: " + (cfg.deviceId() != null ? cfg.deviceId() : "unlinked")
                                + " · Fingerprint: " + service.currentDeviceFingerprint(), QloudTheme.TEXT_MUTED),
                        new CardLine("Secrets file: per-account UUID (shared across instances on this PC)", QloudTheme.TEXT_DIM)
                )
        );

        if (cfg.isTrusted()) {
            int approveW = 76;
            int approveX = x + panelW - approveW - 8;
            for (QloudService.DeviceListItem dev : cloudDevices) {
                if (!"pending".equals(dev.trust())) {
                    continue;
                }
                int cardH = 34;
                if (curY + cardH >= viewTop && curY <= viewBottom) {
                    canvas.fillCard(x, curY, panelW, cardH, 0xE61E1B4B, QloudTheme.WARNING, QloudTheme.WARNING);
                    canvas.drawText(
                            canvas.trimToWidth("Pending: " + dev.deviceName() + " [" + dev.fingerprint() + "]", approveX - x - 18),
                            x + 10, curY + 13, QloudTheme.WARNING_TEXT
                    );
                    drawRegisteredInline(
                            canvas, "approveDev:" + dev.id(), approveX, curY + 7, approveW, 20,
                            "Approve", QloudTheme.SUCCESS_BG, 0xFF34D399, QloudTheme.SUCCESS_TEXT,
                            mouseX, mouseY, viewTop, viewBottom,
                            () -> service.approvePendingDeviceAsync(dev.id(), dev.x25519PubB64()).whenComplete((ignored, err) -> {
                                if (minecraft != null) {
                                    minecraft.execute(() -> {
                                        if (err != null) {
                                            showBanner("Approve failed: " + err.getMessage(), QloudTheme.DANGER);
                                        } else {
                                            showBanner("Approved " + dev.deviceName() + " (" + dev.fingerprint() + ")", QloudTheme.SUCCESS);
                                            refreshCloudDevices();
                                        }
                                    });
                                }
                            })
                    );
                }
                curY += cardH + GAP;
            }
        }
        return curY;
    }

    private void drawRegisteredInline(
            UiCanvas canvas,
            String id,
            int bx,
            int by,
            int bw,
            int bh,
            String label,
            int bg,
            int border,
            int fg,
            int mouseX,
            int mouseY,
            int viewTop,
            int viewBottom,
            Runnable action
    ) {
        int idx = inlineActions.size();
        inlineActions.add(new InlineAction(id, bx, by, bw, bh, action));
        boolean hovered = mouseX >= bx && mouseX <= bx + bw
                && mouseY >= by && mouseY <= by + bh
                && mouseY >= viewTop && mouseY <= viewBottom;
        boolean pressed = hovered && id.equals(pressedInlineId);
        boolean focused = (idx == focusedInlineIndex);
        canvas.drawInlineControl(bx, by, bw, bh, label, bg, border, fg, hovered, pressed, focused);
    }
}
