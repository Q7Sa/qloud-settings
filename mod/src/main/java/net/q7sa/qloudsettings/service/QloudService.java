package net.q7sa.qloudsettings.service;

import net.q7sa.qloudsettings.compat.McCompat;
import net.q7sa.qloudsettings.core.crypto.VaultCrypto;
import net.q7sa.qloudsettings.core.diff.OptionsDiff;
import net.q7sa.qloudsettings.core.diff.SettingChange;
import net.q7sa.qloudsettings.core.json.MiniJson;
import net.q7sa.qloudsettings.core.manifest.ManifestVerifier;
import net.q7sa.qloudsettings.core.manifest.ServiceManifest;
import net.q7sa.qloudsettings.core.mods.KnownModsRegistry;
import net.q7sa.qloudsettings.core.mods.ModCompatibilityScanner;
import net.q7sa.qloudsettings.core.mods.SecretScrubber;
import net.q7sa.qloudsettings.core.options.OptionsDocument;
import net.q7sa.qloudsettings.core.options.OptionsParser;
import net.q7sa.qloudsettings.core.options.OptionsWriter;
import net.q7sa.qloudsettings.core.registry.ApplyMode;
import net.q7sa.qloudsettings.core.registry.KeyRegistry;
import net.q7sa.qloudsettings.core.registry.ScopeOverrides;
import net.q7sa.qloudsettings.core.registry.SettingScope;
import net.q7sa.qloudsettings.core.sync.PassiveSyncPlanner;
import net.q7sa.qloudsettings.core.storage.AtomicFileWriter;
import net.q7sa.qloudsettings.core.storage.ClientConfig;
import net.q7sa.qloudsettings.core.storage.ClientConfigStore;
import net.q7sa.qloudsettings.core.storage.DeviceSecrets;
import net.q7sa.qloudsettings.core.storage.LocalBackupStore;
import net.q7sa.qloudsettings.core.storage.LocalProfile;
import net.q7sa.qloudsettings.core.storage.LocalProfileStore;
import net.q7sa.qloudsettings.core.storage.PathSafety;
import net.q7sa.qloudsettings.core.storage.SecretStore;
import net.q7sa.qloudsettings.core.sync.MojangSessionClient;
import net.q7sa.qloudsettings.core.sync.OfflineSyncQueue;
import net.q7sa.qloudsettings.core.sync.QloudApiClient;
import net.q7sa.qloudsettings.core.sync.SyncEngine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.time.Instant;
import java.util.Base64;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/**
 * Coordinates local profiles, automatic backups, Golden/Silver/Dirt mod scanning,
 * OS-private secret storage, and opt-in end-to-end encrypted cloud sync (API v1.1).
 * Zero network traffic occurs until the user explicitly links an account.
 */
public final class QloudService {
    private static final Logger LOGGER = LoggerFactory.getLogger("qloudsettings");

    public static final String DEFAULT_PROFILE_ID = "default";
    public static final String DEFAULT_PROFILE_NAME = "My Settings";
    // Short: instant sync already waits for the player to stop moving a slider before saving.
    private static final long AUTO_UPLOAD_DEBOUNCE_MS = 250L;

    private final Path gameDir;
    private final KeyRegistry keyRegistry;
    private final KnownModsRegistry knownModsRegistry;
    private final ClientConfigStore configStore;
    private final SecretStore secretStore;
    private final LocalProfileStore profileStore;
    private final LocalBackupStore backupStore;
    private final OfflineSyncQueue syncQueue;
    private final SyncEngine syncEngine;
    private final ScheduledExecutorService autoSaveScheduler;
    private final Set<String> localPushedSnapshotIds = ConcurrentHashMap.newKeySet();
    private final Set<String> ignoredPendingDeviceIds = ConcurrentHashMap.newKeySet();
    private final java.util.concurrent.atomic.AtomicBoolean syncNowRunning = new java.util.concurrent.atomic.AtomicBoolean();
    private volatile String lastCloudUpdateNotified;

    /** What a manual "Sync now" did, so the UI can show one clear toast. */
    public enum SyncNowResult { NOT_LINKED, BUSY, UP_TO_DATE, DOWNLOADED, UPLOADED, OFFLINE }

    /** Manual one-click actions on the Options screen. */
    public enum SyncAction { PUSH, PULL }

    private enum PullResult { FAILED, NO_CHANGES, HANDLED }

    private enum UploadResult { NOTHING, UPLOADED, NOT_SENT }

    private ClientConfig config;
    private DeviceSecrets secrets;
    private QloudApiClient.SseHandle sseHandle;
    private ScheduledFuture<?> pendingAutoUpload;
    private ScheduledFuture<?> pendingInitialPullRetry;
    private volatile String lastEtag;
    private volatile LocalProfile pendingRemoteUpdate;
    private volatile DeviceListItem pendingJoinDevice;
    private volatile boolean applyingRemoteSettings;
    private volatile int ownReloadDepth;
    private volatile boolean initialSyncReady;
    private volatile boolean initialPullWarned;
    private volatile int initialPullRetryDelaySec = 10;
    private volatile LocalBackupStore.BackupEntry lastAutoSyncBackup;
    private volatile Consumer<String> passiveToastCallback;
    private volatile Consumer<DeviceListItem> pendingDeviceCallback;

    public record LinkOutcome(boolean pendingApproval, String recoveryKey, String fingerprint) {
    }

    public record DeviceListItem(String id, String deviceName, String x25519PubB64, String fingerprint, String trust) {
    }

    public QloudService(Path gameDir, KeyRegistry keyRegistry, KnownModsRegistry knownModsRegistry) throws IOException {
        this.gameDir = gameDir;
        this.keyRegistry = keyRegistry;
        this.knownModsRegistry = knownModsRegistry;
        this.configStore = ClientConfigStore.forGameDir(gameDir);
        McCompat.UserSessionInfo session = McCompat.getUserSession();
        this.secretStore = SecretStore.forAccount(session != null ? session.uuid() : null);
        this.profileStore = LocalProfileStore.forGameDir(gameDir);
        this.backupStore = LocalBackupStore.forGameDir(gameDir);
        this.syncQueue = OfflineSyncQueue.forGameDir(gameDir);
        this.syncEngine = new SyncEngine(syncQueue);
        this.autoSaveScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "qloud-autosave");
            t.setDaemon(true);
            return t;
        });

        this.config = configStore.loadAndMigrateSecrets(secretStore);
        SecretStore legacyPathStore = SecretStore.forGameDir(gameDir);
        this.secretStore.migrateFromLegacyStore(legacyPathStore);
        this.secrets = secretStore.load();

        // Hydrate fresh/copied/moved instances on this PC from the shared UUID-keyed secrets file.
        if (this.secrets.isTrusted() && !this.config.isTrusted()) {
            String devId = this.secrets.deviceId() != null ? this.secrets.deviceId() : this.config.deviceId();
            String devName = this.secrets.deviceName() != null ? this.secrets.deviceName() : this.config.deviceName();
            String acctUuid = this.secrets.accountUuid() != null
                    ? this.secrets.accountUuid()
                    : (session != null ? session.uuid() : this.config.linkedAccountUuid());
            String acctName = this.secrets.accountName() != null
                    ? this.secrets.accountName()
                    : (session != null ? session.username() : this.config.linkedAccountName());
            this.config = this.config
                    .withCloudAccount(true, "trusted", devId, devName, acctUuid, acctName)
                    .withFirstLaunchCompleted(true);
            this.configStore.save(this.config);
        } else if (this.config.isTrusted() && this.secrets.deviceId() == null) {
            final String devId = this.config.deviceId();
            final String devName = this.config.deviceName();
            final String acctUuid = this.config.linkedAccountUuid();
            final String acctName = this.config.linkedAccountName();
            updateSecrets(latest -> latest.deviceId() == null
                    ? latest.withIdentity(devId, devName, acctUuid, acctName, "trusted")
                    : latest);
        }
        // Newly linked/hydrated instances on an existing account must pull & apply before auto-uploading defaults.
        this.initialSyncReady = !this.config.isTrusted()
                || !this.config.lastSyncedGlobalSettings().isEmpty()
                || !this.config.remoteHeads().isEmpty();
    }

    public Path gameDir() {
        return gameDir;
    }

    public KeyRegistry keyRegistry() {
        return keyRegistry;
    }

    public KnownModsRegistry knownModsRegistry() {
        return knownModsRegistry;
    }

    public synchronized ClientConfig config() {
        return config;
    }

    public synchronized DeviceSecrets secrets() {
        return secrets;
    }

    public synchronized void updateConfig(ClientConfig next) throws IOException {
        this.config = next;
        configStore.save(next);
    }

    public synchronized DeviceSecrets updateSecrets(UnaryOperator<DeviceSecrets> updater) throws IOException {
        this.secrets = secretStore.updateLocked(updater);
        return this.secrets;
    }

    private synchronized void reloadState() throws IOException {
        this.config = configStore.load();
        this.secrets = secretStore.load();
    }

    public LocalProfile pendingRemoteUpdate() {
        return pendingRemoteUpdate;
    }

    public void clearPendingRemoteUpdate() {
        this.pendingRemoteUpdate = null;
    }

    public boolean hasUndoableAutoSync() {
        return lastAutoSyncBackup != null;
    }

    public void setPassiveToastCallback(Consumer<String> callback) {
        this.passiveToastCallback = callback;
    }

    public DeviceListItem pendingJoinDevice() {
        return pendingJoinDevice;
    }

    public void setPendingDeviceCallback(Consumer<DeviceListItem> callback) {
        this.pendingDeviceCallback = callback;
    }

    public void ignorePendingJoinDevice(String deviceId) {
        if (deviceId != null) {
            ignoredPendingDeviceIds.add(deviceId);
            if (pendingJoinDevice != null && deviceId.equals(pendingJoinDevice.id())) {
                pendingJoinDevice = null;
            }
        }
    }

    public void clearPendingJoinDevice(String deviceId) {
        if (pendingJoinDevice != null && (deviceId == null || deviceId.equals(pendingJoinDevice.id()))) {
            pendingJoinDevice = null;
        }
    }

    public String currentDeviceFingerprint() {
        if (secrets.deviceX25519PublicBase64() == null || secrets.deviceX25519PublicBase64().isBlank()) {
            return "not-generated";
        }
        return VaultCrypto.keyFingerprint(Base64.getDecoder().decode(secrets.deviceX25519PublicBase64()));
    }

    public void startSseIfLinked(Runnable onRemoteProfileUpdated) {
        if (!config.isTrusted() || secrets.deviceToken() == null || sseHandle != null) {
            return;
        }
        String apiUrl = SyncEngine.resolveApiUrl(config);
        if (apiUrl == null) {
            return;
        }
        QloudApiClient api = new QloudApiClient(QloudApiClient.createDefaultHttpClient(), apiUrl);
        sseHandle = api.subscribeEvents(
                secrets.deviceToken(),
                evt -> {
                    if ("profile.updated".equals(evt.type())) {
                        String knownHead = evt.profileId() != null ? config.remoteHeads().get(evt.profileId()) : null;
                        boolean isOwn = evt.snapshotId() != null && (localPushedSnapshotIds.contains(evt.snapshotId())
                                || evt.snapshotId().equals(knownHead));
                        LOGGER.info(
                                "SSE event received: type={} profile={} snapshotId={} decision={}",
                                evt.type(),
                                evt.profileId(),
                                evt.snapshotId(),
                                isOwn ? "ignore-own" : "pull-remote"
                        );
                        if (isOwn) {
                            return;
                        }
                        if (!config.autoSyncEnabled()) {
                            if (evt.snapshotId() != null && !evt.snapshotId().equals(lastCloudUpdateNotified)) {
                                lastCloudUpdateNotified = evt.snapshotId();
                                notifyPassiveToast("New settings in the cloud · press Pull in Options to get them");
                            }
                            return;
                        }
                        pullAndHandleUpdates(!initialSyncReady, onRemoteProfileUpdated);
                    } else if ("device.pending".equals(evt.type())
                            && evt.deviceId() != null
                            && evt.x25519PubB64() != null
                            && !ignoredPendingDeviceIds.contains(evt.deviceId())) {
                        LOGGER.info(
                                "SSE event received: type={} deviceId={} decision=notify-pending",
                                evt.type(),
                                evt.deviceId()
                        );
                        try {
                            String fp = VaultCrypto.keyFingerprint(Base64.getDecoder().decode(evt.x25519PubB64()));
                            DeviceListItem pending = new DeviceListItem(
                                    evt.deviceId(),
                                    evt.deviceName() != null && !evt.deviceName().isBlank() ? evt.deviceName() : "New PC",
                                    evt.x25519PubB64(),
                                    fp,
                                    "pending"
                            );
                            pendingJoinDevice = pending;
                            Consumer<DeviceListItem> cb = pendingDeviceCallback;
                            if (cb != null) {
                                cb.accept(pending);
                            }
                        } catch (IllegalArgumentException ignored) {
                        }
                    }
                },
                err -> LOGGER.debug("SSE background status: {}", err.getMessage())
        );
    }

    /**
     * Runs once at client launch before the TitleScreen opens:
     * 1) applies any reload/restart keys queued mid-game during the previous session,
     * 2) pulls remote updates in startup phase (allowing reload/restart keys immediately).
     */
    public void runStartupSync(Runnable onAskApprovalToast) {
        try {
            Map<String, String> queued = config.queuedLaunchSettings();
            if (!queued.isEmpty()) {
                OptionsDocument current = readCurrentOptions();
                ScopeOverrides overrides = ScopeOverrides.of(config.scopeOverrides());
                PassiveSyncPlanner.PlanResult plan = PassiveSyncPlanner.planRemoteApply(
                        current, queued, keyRegistry, overrides, true
                );
                if (!plan.applyNow().isEmpty()) {
                    applyPlannedChanges(current, plan.applyNow(), plan.nextSyncedGlobal(), "Before applying queued launch settings");
                    notifyPassiveToast("Synced " + plan.applyNow().size() + " queued setting"
                            + (plan.applyNow().size() == 1 ? "" : "s") + " · undo in Options → Qloud Settings");
                }
                updateConfig(config.withQueuedLaunchSettings(Map.of()));
            }
        } catch (IOException e) {
            LOGGER.warn("Failed to apply queued launch settings", e);
        }

        if (config.isTrusted()) {
            lastEtag = null;
            if (config.autoSyncEnabled()) {
                CompletableFuture.runAsync(() -> pullAndHandleUpdates(true, onAskApprovalToast));
            } else {
                LOGGER.info("Auto sync is off: skipping startup pull (use Push / Pull).");
            }
            checkPendingDevicesOnLaunch();
        } else {
            initialSyncReady = true;
        }
    }

    public void checkPendingDevicesOnLaunch() {
        if (!config.isTrusted()) {
            return;
        }
        listDevicesAsync().thenAccept(devices -> {
            for (DeviceListItem d : devices) {
                if ("pending".equals(d.trust()) && !ignoredPendingDeviceIds.contains(d.id())) {
                    pendingJoinDevice = d;
                    Consumer<DeviceListItem> cb = pendingDeviceCallback;
                    if (cb != null) {
                        cb.accept(d);
                    }
                    break;
                }
            }
        }).exceptionally(ignored -> null);
    }

    /**
     * Hooked from {@code OptionsMixin} after {@code Options#save} writes {@code options.txt}.
     * Ignores writes triggered by Qloud itself or startup defaults before initial pull finishes,
     * and persists {@code lastLocalOptionsEditAt} in {@link ClientConfig} for restart-safe 3-way merge.
     */
    public void onGameOptionsSaved() {
        if (applyingRemoteSettings || ownReloadDepth > 0 || !config.isTrusted() || !initialSyncReady) {
            return;
        }
        try {
            // Minecraft saves options.txt every time an Options screen closes, changed or not:
            // only a real difference from the last synced state counts as a local edit.
            OptionsDocument current = readCurrentOptions();
            ScopeOverrides overrides = ScopeOverrides.of(config.scopeOverrides());
            if (!PassiveSyncPlanner.shouldAutoUpload(current, config.lastSyncedGlobalSettings(), keyRegistry, overrides)) {
                return;
            }
            updateConfig(config.withLastLocalOptionsEditAt(Instant.now()));
        } catch (IOException e) {
            LOGGER.debug("Failed to persist lastLocalOptionsEditAt: {}", e.getMessage());
        }
        scheduleDebouncedAutoUpload();
    }

    // Client-thread markers around Qloud's own options reload (the screen refresh it does saves options).
    private void beginOwnReload() {
        ownReloadDepth++;
    }

    private void endOwnReload() {
        ownReloadDepth--;
    }

    /** True while Qloud itself is loading/applying options on the client thread (not a player edit). */
    public boolean isOwnReloadInProgress() {
        return ownReloadDepth > 0 || applyingRemoteSettings;
    }

    private void scheduleDebouncedAutoUpload() {
        if (!config.autoSyncEnabled()) {
            return;
        }
        synchronized (this) {
            if (pendingAutoUpload != null) {
                pendingAutoUpload.cancel(false);
            }
            pendingAutoUpload = autoSaveScheduler.schedule(
                    this::autoUploadIfEdited,
                    AUTO_UPLOAD_DEBOUNCE_MS,
                    TimeUnit.MILLISECONDS
            );
        }
    }

    private void scheduleInitialPullRetry(Runnable onAskApprovalToast) {
        synchronized (this) {
            if (initialSyncReady || pendingInitialPullRetry != null) {
                return;
            }
            int delay = initialPullRetryDelaySec;
            initialPullRetryDelaySec = Math.min(60, initialPullRetryDelaySec * 2);
            pendingInitialPullRetry = autoSaveScheduler.schedule(() -> {
                synchronized (this) {
                    pendingInitialPullRetry = null;
                }
                if (config.isTrusted() && !initialSyncReady) {
                    pullAndHandleUpdates(true, onAskApprovalToast);
                }
            }, delay, TimeUnit.SECONDS);
        }
    }

    private void cancelInitialPullRetry() {
        synchronized (this) {
            if (pendingInitialPullRetry != null) {
                pendingInitialPullRetry.cancel(false);
                pendingInitialPullRetry = null;
            }
            initialPullRetryDelaySec = 10;
        }
    }

    private void autoUploadIfEdited() {
        uploadIfEdited();
    }

    private UploadResult uploadIfEdited() {
        try {
            reloadState();
            if (applyingRemoteSettings || !config.isTrusted() || !initialSyncReady) {
                return UploadResult.NOT_SENT;
            }
            OptionsDocument current = readCurrentOptions();
            ScopeOverrides overrides = ScopeOverrides.of(config.scopeOverrides());
            if (!PassiveSyncPlanner.shouldAutoUpload(current, config.lastSyncedGlobalSettings(), keyRegistry, overrides)) {
                return UploadResult.NOTHING;
            }
            String profileId = (config.activeProfileId() != null && !config.activeProfileId().isBlank())
                    ? config.activeProfileId()
                    : DEFAULT_PROFILE_ID;
            String profileName = profileStore.getProfile(profileId)
                    .map(LocalProfile::name)
                    .orElse(DEFAULT_PROFILE_NAME);

            Map<String, String> globalBeforePush = PassiveSyncPlanner.extractGlobalSettings(current, keyRegistry, overrides);
            int changedKeys = countChangedKeys(config.lastSyncedGlobalSettings(), globalBeforePush);

            LocalProfile saved = captureSnapshotInternal(profileId, profileName, "Passive cloud sync", "Auto-saved from Minecraft Options");
            SyncEngine.PushOutcome outcome = syncEngine.pushOrQueue(
                    config, secrets, configStore, secretStore, profileStore, keyRegistry, saved,
                    localPushedSnapshotIds::add
            );
            reloadState();
            if (outcome.synced() && outcome.headSnapshotId() != null) {
                localPushedSnapshotIds.add(outcome.headSnapshotId());
                updateConfig(config.withLastSyncedGlobalSettings(globalBeforePush)
                        .withActiveProfileId(saved.id())
                        .withLastLocalOptionsEditAt(null));
            }
            LOGGER.info(
                    "Sync push: profile={} snapshotId={} changedKeys={} synced={} conflictsMerged={}",
                    saved.id(),
                    outcome.headSnapshotId(),
                    changedKeys,
                    outcome.synced(),
                    outcome.conflictMergeCount()
            );
            return outcome.synced() ? UploadResult.UPLOADED : UploadResult.NOT_SENT;
        } catch (Exception e) {
            LOGGER.warn("Passive auto-upload skipped/queued: {}", e.getMessage());
            return UploadResult.NOT_SENT;
        }
    }

    /**
     * "Auto sync" checkbox. Off: nothing uploads or downloads by itself; the player uses Push / Pull.
     * Turning it back on catches up right away (pull + merge, then upload local edits).
     */
    public void setAutoSyncEnabled(boolean enabled) throws IOException {
        updateConfig(config.withAutoSyncEnabled(enabled));
        LOGGER.info("Auto sync {}", enabled ? "enabled" : "disabled");
        if (!enabled) {
            synchronized (this) {
                if (pendingAutoUpload != null) {
                    pendingAutoUpload.cancel(false);
                    pendingAutoUpload = null;
                }
            }
            return;
        }
        if (config.isTrusted()) {
            autoSaveScheduler.execute(() -> {
                lastEtag = null;
                if (pullAndHandleUpdates(!initialSyncReady, null) != PullResult.FAILED) {
                    uploadIfEdited();
                }
            });
        }
    }

    /**
     * Manual one-click Push / Pull (Options-screen buttons). Both run on the single passive-upload
     * thread so they never race automatic uploads; extra clicks while one runs return BUSY.
     * <ul>
     *   <li>PULL: fetch the newest cloud snapshot and 3-way merge it in (unsent local edits are kept
     *       and uploaded afterwards, exactly like passive sync).</li>
     *   <li>PUSH: upload this PC's settings now. If this instance hasn't completed its first pull yet,
     *       pull first so fresh defaults can never overwrite the cloud.</li>
     * </ul>
     */
    public CompletableFuture<SyncNowResult> syncNowAsync(SyncAction action, Runnable onAskApprovalToast) {
        if (!config.isTrusted()) {
            return CompletableFuture.completedFuture(SyncNowResult.NOT_LINKED);
        }
        if (!syncNowRunning.compareAndSet(false, true)) {
            return CompletableFuture.completedFuture(SyncNowResult.BUSY);
        }
        CompletableFuture<SyncNowResult> result = new CompletableFuture<>();
        try {
            autoSaveScheduler.execute(() -> {
                try {
                    SyncNowResult out = action == SyncAction.PULL
                            ? runManualPull(onAskApprovalToast)
                            : runManualPush(onAskApprovalToast);
                    LOGGER.info("Manual {}: result={}", action, out);
                    result.complete(out);
                } catch (Throwable t) {
                    LOGGER.warn("Manual {} failed: {}", action, t.getMessage());
                    result.complete(SyncNowResult.OFFLINE);
                } finally {
                    syncNowRunning.set(false);
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException e) {
            syncNowRunning.set(false);
            result.complete(SyncNowResult.OFFLINE);
        }
        return result;
    }

    private SyncNowResult runManualPull(Runnable onAskApprovalToast) {
        // Don't cancel a pending debounced upload here: if nothing new is in the cloud,
        // the player's fresh edits must still go up.
        lastEtag = null;
        PullResult pull = pullAndHandleUpdates(!initialSyncReady, onAskApprovalToast);
        return switch (pull) {
            case FAILED -> SyncNowResult.OFFLINE;
            case HANDLED -> SyncNowResult.DOWNLOADED;
            case NO_CHANGES -> SyncNowResult.UP_TO_DATE;
        };
    }

    private SyncNowResult runManualPush(Runnable onAskApprovalToast) {
        synchronized (this) {
            if (pendingAutoUpload != null) {
                pendingAutoUpload.cancel(false);
                pendingAutoUpload = null;
            }
        }
        if (!initialSyncReady) {
            lastEtag = null;
            if (pullAndHandleUpdates(true, onAskApprovalToast) == PullResult.FAILED) {
                return SyncNowResult.OFFLINE;
            }
        }
        return switch (uploadIfEdited()) {
            case UPLOADED -> SyncNowResult.UPLOADED;
            case NOTHING -> SyncNowResult.UP_TO_DATE;
            case NOT_SENT -> SyncNowResult.OFFLINE;
        };
    }

    private PullResult pullAndHandleUpdates(boolean startupPhase, Runnable onAskApprovalToast) {
        try {
            SyncEngine.PullOutcome outcome = syncEngine.pullUpdates(
                    config, secrets, configStore, secretStore, profileStore, keyRegistry, lastEtag
            );
            if (outcome.etag() != null) {
                lastEtag = outcome.etag();
            }
            reloadState();
            boolean unlockedThisPull = !initialSyncReady;
            initialSyncReady = true;
            initialPullWarned = false;
            cancelInitialPullRetry();
            if (unlockedThisPull) {
                LOGGER.info("Initial sync pull succeeded; passive uploads enabled.");
            }

            if (outcome.updatedProfiles().isEmpty()) {
                LOGGER.info("Sync pull: startup={} updated=0 notModified={}", startupPhase, outcome.notModified());
                return PullResult.NO_CHANGES;
            }
            LocalProfile target = selectTargetProfile(outcome.updatedProfiles());
            String snapshotId = outcome.snapshotIds().get(target.id());
            Instant remoteCreatedAt = outcome.snapshotCreatedAt().getOrDefault(target.id(), target.updatedAt());

            if (snapshotId != null && localPushedSnapshotIds.contains(snapshotId)) {
                LOGGER.info(
                        "Sync pull/apply: profile={} snapshotId={} decision=ignore-own-snapshot",
                        target.id(),
                        snapshotId
                );
                return PullResult.NO_CHANGES;
            }
            if (!startupPhase) {
                // Unsaved edits on an open Options screen must count as local before merging.
                McCompat.saveOptionsBlocking(3_000L);
            }
            boolean changed = applyIncomingPassiveUpdate(target, snapshotId, remoteCreatedAt, startupPhase);
            return changed ? PullResult.HANDLED : PullResult.NO_CHANGES;
        } catch (Exception e) {
            if (startupPhase && !initialSyncReady) {
                if (!initialPullWarned) {
                    initialPullWarned = true;
                    LOGGER.warn("Initial sync pull failed; uploads paused until it succeeds: {}", e.getMessage());
                }
                scheduleInitialPullRetry(onAskApprovalToast);
            } else {
                LOGGER.warn("Passive pull check failed: {}", e.getMessage());
            }
            return PullResult.FAILED;
        }
    }

    private LocalProfile selectTargetProfile(List<LocalProfile> updated) {
        String activeId = config.activeProfileId();
        if (activeId != null && !activeId.isBlank()) {
            for (LocalProfile p : updated) {
                if (p.id().equals(activeId)) {
                    return p;
                }
            }
        }
        for (LocalProfile p : updated) {
            if (DEFAULT_PROFILE_ID.equals(p.id())) {
                return p;
            }
        }
        return updated.get(0);
    }

    private synchronized boolean applyIncomingPassiveUpdate(
            LocalProfile remoteProfile,
            String remoteSnapshotId,
            Instant remoteCreatedAt,
            boolean startupPhase
    ) throws IOException {
        OptionsDocument current = readCurrentOptions();
        ScopeOverrides overrides = ScopeOverrides.of(config.scopeOverrides());
        Map<String, String> remoteGlobal = extractValidGlobal(remoteProfile.settings(), overrides);
        Map<String, String> currentGlobal = PassiveSyncPlanner.extractGlobalSettings(current, keyRegistry, overrides);
        if (remoteGlobal.equals(currentGlobal) && remoteGlobal.equals(config.lastSyncedGlobalSettings())) {
            LOGGER.info(
                    "Sync pull/apply: profile={} snapshotId={} decision=already-synced",
                    remoteProfile.id(),
                    remoteSnapshotId
            );
            return false;
        }

        PassiveSyncPlanner.PlanResult plan = PassiveSyncPlanner.planRemoteApply(
                current,
                config.lastSyncedGlobalSettings(),
                remoteProfile.settings(),
                remoteCreatedAt,
                config.lastLocalOptionsEditAt(),
                keyRegistry,
                overrides,
                startupPhase
        );

        LOGGER.info(
                "Sync pull/apply: profile={} snapshotId={} startup={} applied={} deferred={} keptLocal={} conflicts={} (remoteWon={} localWon={})",
                remoteProfile.id(),
                remoteSnapshotId,
                startupPhase,
                plan.applyNow().size(),
                plan.deferToNextLaunch().size(),
                plan.keptLocalChanges().size(),
                plan.conflictCount(),
                plan.remoteWonConflicts(),
                plan.localWonConflicts()
        );

        if (!plan.applyNow().isEmpty()) {
            applyPlannedChanges(current, plan.applyNow(), plan.nextSyncedGlobal(), "Auto-sync before applying " + remoteProfile.name());
        } else if (!plan.nextSyncedGlobal().equals(config.lastSyncedGlobalSettings())) {
            updateConfig(config.withLastSyncedGlobalSettings(plan.nextSyncedGlobal()));
        }

        if (!plan.deferToNextLaunch().isEmpty()) {
            Map<String, String> mergedQueue = new LinkedHashMap<>(config.queuedLaunchSettings());
            mergedQueue.putAll(plan.deferToNextLaunch());
            updateConfig(config.withQueuedLaunchSettings(mergedQueue));
        }

        if (!remoteProfile.id().equals(config.activeProfileId())) {
            updateConfig(config.withActiveProfileId(remoteProfile.id()));
        }

        if (!plan.keptLocalChanges().isEmpty()) {
            scheduleDebouncedAutoUpload();
        } else if (config.lastLocalOptionsEditAt() != null) {
            updateConfig(config.withLastLocalOptionsEditAt(null));
        }

        int nowCount = plan.applyNow().size();
        int deferredCount = plan.deferToNextLaunch().size();
        if (nowCount > 0) {
            String msg = "Synced " + nowCount + " setting" + (nowCount == 1 ? "" : "s") + " · undo in Options → Qloud Settings";
            if (deferredCount > 0) {
                msg += " (+" + deferredCount + " on next launch)";
            }
            notifyPassiveToast(msg);
        } else if (deferredCount > 0) {
            notifyPassiveToast("Queued " + deferredCount + " setting" + (deferredCount == 1 ? "" : "s") + " for next launch");
        }
        return nowCount + deferredCount > 0;
    }

    private void applyPlannedChanges(
            OptionsDocument current,
            Map<String, String> changesToApply,
            Map<String, String> nextSyncedGlobal,
            String backupReason
    ) throws IOException {
        lastAutoSyncBackup = backupStore.createBackup(backupReason, OptionsWriter.writeToString(current), Map.of());
        OptionsDocument updated = current;
        for (Map.Entry<String, String> e : changesToApply.entrySet()) {
            updated = updated.withSetting(e.getKey(), e.getValue());
        }
        applyingRemoteSettings = true;
        try {
            AtomicFileWriter.writeBytes(McCompat.getOptionsFile(), OptionsWriter.writeToBytes(updated));
            McCompat.reloadOptionsLive(false, this::beginOwnReload, this::endOwnReload);
        } finally {
            applyingRemoteSettings = false;
        }
        updateConfig(config.withLastSyncedGlobalSettings(nextSyncedGlobal));
    }

    public synchronized boolean undoLastAutoSync() throws IOException {
        LocalBackupStore.BackupEntry entry = lastAutoSyncBackup;
        if (entry == null) {
            return false;
        }
        applyingRemoteSettings = true;
        try {
            AtomicFileWriter.writeString(McCompat.getOptionsFile(), entry.optionsTxt());
            McCompat.reloadOptionsLive(false, this::beginOwnReload, this::endOwnReload);
        } finally {
            applyingRemoteSettings = false;
        }
        lastAutoSyncBackup = null;

        OptionsDocument restored = readCurrentOptions();
        ScopeOverrides overrides = ScopeOverrides.of(config.scopeOverrides());
        Map<String, String> globalNow = PassiveSyncPlanner.extractGlobalSettings(restored, keyRegistry, overrides);
        updateConfig(config.withLastSyncedGlobalSettings(globalNow));

        if (config.isTrusted()) {
            String profileId = (config.activeProfileId() != null && !config.activeProfileId().isBlank())
                    ? config.activeProfileId()
                    : DEFAULT_PROFILE_ID;
            String profileName = profileStore.getProfile(profileId).map(LocalProfile::name).orElse(DEFAULT_PROFILE_NAME);
            LocalProfile saved = captureSnapshotInternal(profileId, profileName, "Passive cloud sync", "Undid auto-sync");
            syncEngine.scheduleProfilePush(
                    configStore, secretStore, profileStore, keyRegistry, saved,
                    localPushedSnapshotIds::add,
                    outcome -> {
                        if (outcome.headSnapshotId() != null) {
                            localPushedSnapshotIds.add(outcome.headSnapshotId());
                        }
                        LOGGER.info("Sync push (undo): profile={} snapshotId={} synced={}", saved.id(), outcome.headSnapshotId(), outcome.synced());
                        try {
                            reloadState();
                            if (outcome.synced()) {
                                updateConfig(config.withLastLocalOptionsEditAt(null));
                            }
                        } catch (IOException ignored) {
                        }
                    },
                    err -> LOGGER.warn("Offline queued undo push: {}", err)
            );
        }
        return true;
    }

    private void notifyPassiveToast(String message) {
        Consumer<String> cb = passiveToastCallback;
        if (cb != null) {
            cb.accept(message);
        }
    }

    public OptionsDocument readCurrentOptions() throws IOException {
        Path optionsPath = McCompat.getOptionsFile();
        if (!Files.isRegularFile(optionsPath)) {
            return OptionsDocument.empty();
        }
        return OptionsParser.parse(optionsPath);
    }

    public List<LocalProfile> listProfiles() throws IOException {
        return profileStore.listProfiles();
    }

    public List<LocalBackupStore.BackupEntry> listBackups() throws IOException {
        return backupStore.listBackups();
    }

    public List<ModCompatibilityScanner.DetectedMod> scanInstalledMods() throws IOException {
        return ModCompatibilityScanner.scan(
                gameDir,
                McCompat.getInstalledMods(),
                readCurrentOptions(),
                knownModsRegistry
        );
    }

    public LocalProfile saveCurrentAsProfile(String name, String description) throws IOException {
        LocalProfile saved = captureSnapshotInternal(null, name, description, "Saved from game");
        OptionsDocument current = readCurrentOptions();
        Map<String, String> globalNow = PassiveSyncPlanner.extractGlobalSettings(
                current, keyRegistry, ScopeOverrides.of(config.scopeOverrides())
        );
        updateConfig(config.withActiveProfileId(saved.id()).withLastSyncedGlobalSettings(globalNow));

        if (config.isTrusted()) {
            syncEngine.scheduleProfilePush(
                    configStore,
                    secretStore,
                    profileStore,
                    keyRegistry,
                    saved,
                    localPushedSnapshotIds::add,
                    outcome -> {
                        if (outcome.headSnapshotId() != null) {
                            localPushedSnapshotIds.add(outcome.headSnapshotId());
                        }
                        LOGGER.info(
                                "Sync push (manual): profile={} snapshotId={} synced={} conflictsMerged={}",
                                saved.id(),
                                outcome.headSnapshotId(),
                                outcome.synced(),
                                outcome.conflictMergeCount()
                        );
                        try {
                            reloadState();
                            if (outcome.synced()) {
                                updateConfig(config.withLastLocalOptionsEditAt(null));
                            }
                        } catch (IOException ignored) {
                        }
                    },
                    err -> LOGGER.warn("Offline queued sync for {}: {}", saved.name(), err)
            );
        }
        return saved;
    }

    private LocalProfile captureSnapshotInternal(
            String idOrNull,
            String name,
            String description,
            String summary
    ) throws IOException {
        OptionsDocument current = readCurrentOptions();
        int dataVersion = current.dataVersion().orElse(0);

        Map<String, String> syncableSettings = new LinkedHashMap<>();
        ScopeOverrides overrides = ScopeOverrides.of(config.scopeOverrides());
        for (Map.Entry<String, String> e : current.toMap().entrySet()) {
            SettingScope scope = keyRegistry.effectiveScope(e.getKey(), overrides);
            if (scope != SettingScope.NEVER_SYNC) {
                syncableSettings.put(e.getKey(), e.getValue());
            }
        }

        Map<String, String> modConfigs = new LinkedHashMap<>();
        Map<String, String> modVersions = new LinkedHashMap<>();
        if (config.modConfigSyncEnabled()) {
            List<ModCompatibilityScanner.DetectedMod> detected = scanInstalledMods();
            for (ModCompatibilityScanner.DetectedMod mod : detected) {
                if (!config.enabledModIds().contains(mod.modId())) {
                    continue;
                }
                modVersions.put(mod.modId(), mod.version());
                for (String relPath : mod.configFiles()) {
                    Path file = PathSafety.resolveSafeRelative(
                            gameDir, relPath, knownModsRegistry.blockedPaths(), knownModsRegistry.blockedExtensions()
                    );
                    if (Files.isRegularFile(file)) {
                        byte[] bytes = Files.readAllBytes(file);
                        PathSafety.validatePayloadSize(bytes);
                        String raw = new String(bytes, StandardCharsets.UTF_8);
                        SecretScrubber.ScrubResult scrubbed = SecretScrubber.scrub(
                                relPath, raw, knownModsRegistry, mod.stripKeys()
                        );
                        modConfigs.put(relPath, scrubbed.sanitizedContent());
                    }
                }
            }
        }

        return profileStore.saveSnapshot(
                idOrNull,
                name,
                description,
                dataVersion,
                syncableSettings,
                config.scopeOverrides(),
                modConfigs,
                modVersions,
                summary
        );
    }

    public List<SettingChange> previewApply(LocalProfile profile) throws IOException {
        OptionsDocument current = readCurrentOptions();
        OptionsDocument target = buildTargetOptionsDocument(current, profile);
        return OptionsDiff.diff(
                current,
                target,
                keyRegistry,
                EnumSet.of(SettingScope.GLOBAL, SettingScope.PER_DEVICE, SettingScope.PER_VERSION),
                ScopeOverrides.of(config.scopeOverrides())
        );
    }

    public record ApplyOutcome(int appliedCount, boolean needsReload, boolean needsRestart, List<String> warnings) {
    }

    public ApplyOutcome applyProfile(LocalProfile profile) throws IOException {
        OptionsDocument current = readCurrentOptions();
        String currentRaw = OptionsWriter.writeToString(current);
        backupStore.createBackup("Before applying " + profile.name(), currentRaw, Map.of());

        List<SettingChange> changes = previewApply(profile);
        OptionsDocument updated = current;
        boolean needsReload = false;
        boolean needsRestart = false;
        int count = 0;

        for (SettingChange change : changes) {
            if (change.applyMode() == ApplyMode.NEVER_APPLY) {
                continue;
            }
            if (change.type() == SettingChange.ChangeType.REMOVED) {
                continue;
            }
            if (!keyRegistry.validate(change.key(), change.newValue()).valid()) {
                continue;
            }
            updated = updated.withSetting(change.key(), change.newValue());
            count++;
            if (change.applyMode() == ApplyMode.RESOURCE_RELOAD) {
                needsReload = true;
            } else if (change.applyMode() == ApplyMode.RESTART_REQUIRED) {
                needsRestart = true;
            }
        }

        AtomicFileWriter.writeBytes(McCompat.getOptionsFile(), OptionsWriter.writeToBytes(updated));

        List<String> warnings = new java.util.ArrayList<>();
        if (config.modConfigSyncEnabled() && !profile.modConfigs().isEmpty()) {
            Map<String, String> installedVersions = new LinkedHashMap<>();
            for (var mod : McCompat.getInstalledMods()) {
                installedVersions.put(mod.modId(), mod.version());
            }
            for (var entry : profile.modVersions().entrySet()) {
                ModCompatibilityScanner.checkVersionWarning(
                        entry.getKey(), entry.getValue(), installedVersions.get(entry.getKey())
                ).ifPresent(warnings::add);
            }
            for (Map.Entry<String, String> cfg : profile.modConfigs().entrySet()) {
                String rel = cfg.getKey();
                if (!PathSafety.isAllowedModConfigPath(rel)) {
                    continue;
                }
                byte[] bytes = cfg.getValue().getBytes(StandardCharsets.UTF_8);
                PathSafety.validatePayloadSize(bytes);
                Path dest = PathSafety.resolveSafeRelative(
                        gameDir, rel, knownModsRegistry.blockedPaths(), knownModsRegistry.blockedExtensions()
                );
                AtomicFileWriter.writeBytes(dest, bytes);
                count++;
            }
        }

        if (pendingRemoteUpdate != null && pendingRemoteUpdate.id().equals(profile.id())) {
            pendingRemoteUpdate = null;
        }
        OptionsDocument syncedDoc = readCurrentOptions();
        Map<String, String> globalNow = PassiveSyncPlanner.extractGlobalSettings(
                syncedDoc, keyRegistry, ScopeOverrides.of(config.scopeOverrides())
        );
        updateConfig(config.withActiveProfileId(profile.id()).withLastSyncedGlobalSettings(globalNow));
        applyingRemoteSettings = true;
        try {
            McCompat.reloadOptionsLive(needsReload, this::beginOwnReload, this::endOwnReload);
        } finally {
            applyingRemoteSettings = false;
        }
        return new ApplyOutcome(count, needsReload, needsRestart, List.copyOf(warnings));
    }

    public void restoreBackup(LocalBackupStore.BackupEntry entry) throws IOException {
        OptionsDocument current = readCurrentOptions();
        backupStore.createBackup("Before backup restore", OptionsWriter.writeToString(current), Map.of());
        AtomicFileWriter.writeString(McCompat.getOptionsFile(), entry.optionsTxt());
        McCompat.reloadOptionsLive(false);
    }

    public int countOtherSecretFiles() {
        try {
            return secretStore.listOtherSecretFiles().size();
        } catch (IOException ignored) {
            return 0;
        }
    }

    public int cleanOtherSecretFiles() throws IOException {
        return secretStore.cleanOtherSecretFiles();
    }

    public void toggleModEnabled(String modId) throws IOException {
        Set<String> next = new LinkedHashSet<>(config.enabledModIds());
        if (!next.add(modId)) {
            next.remove(modId);
        }
        updateConfig(config.withEnabledModIds(next));
    }

    public ServiceManifest currentManifestOrFallback() {
        if (config.cachedManifestJson() != null && !config.cachedManifestJson().isBlank()) {
            try {
                return ServiceManifest.fromJson(config.cachedManifestJson());
            } catch (RuntimeException ignored) {
            }
        }
        return new ServiceManifest(
                1,
                1L,
                java.time.Instant.now(),
                java.time.Instant.now().plusSeconds(86400L * 90L),
                List.of("https://qloud-api.q7sa.net"),
                "https://qloud.q7sa.net",
                "ok",
                null,
                "0.1.0",
                "https://ko-fi.com/q7_sa",
                null,
                null,
                null
        );
    }

    public Path defaultRecoveryKeySavePath() {
        String home = System.getProperty("user.home", ".");
        return Path.of(home).toAbsolutePath().normalize().resolve("qloud-recovery-key.txt");
    }

    public static boolean looksLikeCloudSyncedPath(Path path) {
        if (path == null) {
            return false;
        }
        String normalized = path.toAbsolutePath().normalize().toString().toLowerCase(java.util.Locale.ROOT);
        return normalized.contains("onedrive")
                || normalized.contains("dropbox")
                || normalized.contains("icloud")
                || normalized.contains("google drive")
                || normalized.contains("googledrive")
                || normalized.contains("mobile documents");
    }

    public Path saveRecoveryKeyToFile(String recoveryKey, Path destination) throws IOException {
        if (recoveryKey == null || recoveryKey.isBlank()) {
            throw new IllegalArgumentException("No recovery key to save.");
        }
        if (destination == null) {
            throw new IllegalArgumentException("No save destination selected.");
        }
        Path dest = destination.toAbsolutePath().normalize();
        String content = "Qloud Settings Recovery Key (keep offline and private!)\n"
                + "WARNING: Do not keep this file in a cloud-synced folder (OneDrive, Dropbox, Google Drive, iCloud).\n"
                + "Account: " + (config.linkedAccountName() != null ? config.linkedAccountName() : "unknown") + "\n"
                + "Recovery Key: " + recoveryKey.trim() + "\n";
        AtomicFileWriter.writeString(dest, content);
        SecretStore.restrictFilePermissions(dest);
        return dest;
    }

    public CompletableFuture<LinkOutcome> linkAccountAsync() {
        return CompletableFuture.supplyAsync(() -> {
            try {
                var http = QloudApiClient.createDefaultHttpClient();
                if (config.customServerUrl() == null || config.customServerUrl().isBlank()) {
                    ManifestVerifier verifier = ManifestVerifier.defaultVerifier();
                    verifier.fetchLatestFromBootstrap(http, ManifestVerifier.DEFAULT_BOOTSTRAP_URLS, config.lastManifestSerial())
                            .ifPresent(verified -> {
                                try {
                                    updateConfig(config.withCachedManifest(verified.manifest().serial(), verified.rawJson()));
                                } catch (IOException ignored) {
                                }
                            });
                }

                String apiUrl = SyncEngine.resolveApiUrl(config);
                if (apiUrl == null) {
                    throw new IllegalStateException("Official manifest signing keys are not configured; set a Custom Server URL.");
                }
                QloudApiClient api = new QloudApiClient(http, apiUrl);
                String nonce = api.requestChallenge();

                McCompat.UserSessionInfo session = McCompat.getUserSession();
                new MojangSessionClient(http).joinServer(session.accessToken(), session.uuid(), nonce);

                KeyPair x25519 = VaultCrypto.generateX25519KeyPair();
                byte[] rawPub = VaultCrypto.exportRawPublicKey(x25519.getPublic());
                String pubB64 = Base64.getEncoder().encodeToString(rawPub);
                String privB64 = Base64.getEncoder().encodeToString(x25519.getPrivate().getEncoded());
                String fingerprint = VaultCrypto.keyFingerprint(rawPub);

                byte[] tempVaultKey = VaultCrypto.generateVaultKey();
                String verifierB64 = VaultCrypto.recoveryVerifier(tempVaultKey);

                QloudApiClient.AuthTokens tokens = api.verifyChallenge(
                        session.uuid(),
                        session.username(),
                        nonce,
                        config.deviceName(),
                        pubB64,
                        verifierB64
                );

                if (tokens.accountIsNew() && "trusted".equals(tokens.trust())) {
                    String vaultB64 = Base64.getEncoder().encodeToString(tempVaultKey);
                    String recoveryKey = VaultCrypto.encodeRecoveryKey(tempVaultKey);
                updateSecrets(ignored -> new DeviceSecrets(vaultB64, privB64, pubB64, tokens.deviceToken(), tokens.refreshToken())
                        .withIdentity(tokens.deviceId(), config.deviceName(), tokens.uuid(), tokens.username(), "trusted"));
                updateConfig(config.withCloudAccount(
                        true, "trusted", tokens.deviceId(), config.deviceName(), tokens.uuid(), tokens.username()
                ).withActiveProfileId(DEFAULT_PROFILE_ID));

                // Create and upload the default "My Settings" synced set automatically for 1-click setup (§3).
                OptionsDocument current = readCurrentOptions();
                ScopeOverrides overrides = ScopeOverrides.of(config.scopeOverrides());
                Map<String, String> globalNow = PassiveSyncPlanner.extractGlobalSettings(current, keyRegistry, overrides);
                initialSyncReady = true;
                LocalProfile baseline = captureSnapshotInternal(
                        DEFAULT_PROFILE_ID, DEFAULT_PROFILE_NAME, "Passive cloud sync baseline", "Enabled Qloud Sync"
                );
                SyncEngine.PushOutcome outcome = syncEngine.pushOrQueue(
                        config, secrets, configStore, secretStore, profileStore, keyRegistry, baseline,
                        localPushedSnapshotIds::add
                );
                reloadState();
                if (outcome.headSnapshotId() != null) {
                    localPushedSnapshotIds.add(outcome.headSnapshotId());
                }
                LOGGER.info(
                        "Sync push (initial): profile={} snapshotId={} keys={} synced={}",
                        baseline.id(),
                        outcome.headSnapshotId(),
                        globalNow.size(),
                        outcome.synced()
                );
                updateConfig(config.withLastSyncedGlobalSettings(globalNow)
                        .withActiveProfileId(baseline.id())
                        .withLastLocalOptionsEditAt(null));
                return new LinkOutcome(false, recoveryKey, fingerprint);
                }

                // Existing account -> pending approval (discard temporary vault key)
                initialSyncReady = false;
                updateSecrets(ignored -> new DeviceSecrets(null, privB64, pubB64, tokens.deviceToken(), tokens.refreshToken())
                        .withIdentity(tokens.deviceId(), config.deviceName(), tokens.uuid(), tokens.username(), "pending"));
                updateConfig(config.withCloudAccount(
                        true, "pending", tokens.deviceId(), config.deviceName(), tokens.uuid(), tokens.username()
                ));
                return new LinkOutcome(true, null, fingerprint);
            } catch (Exception e) {
                throw new RuntimeException(e.getMessage(), e);
            }
        });
    }

    public CompletableFuture<Boolean> checkPendingApprovalAsync() {
        return CompletableFuture.supplyAsync(() -> {
            try {
                if (!config.isPendingApproval() || secrets.deviceToken() == null) {
                    return config.isTrusted();
                }
                String apiUrl = SyncEngine.resolveApiUrl(config);
                if (apiUrl == null) {
                    return false;
                }
                QloudApiClient api = new QloudApiClient(QloudApiClient.createDefaultHttpClient(), apiUrl);
                QloudApiClient.SelfDeviceInfo self = syncEngine.callWithRefresh(
                        api, secrets, secretStore, QloudApiClient::getSelfDevice
                );
                reloadState();
                if ("trusted".equals(self.trust())) {
                    if (self.wrappedVaultKey() != null && secrets.deviceX25519PrivateBase64() != null) {
                        PrivateKey priv = VaultCrypto.importPkcs8X25519PrivateKey(
                                Base64.getDecoder().decode(secrets.deviceX25519PrivateBase64())
                        );
                        byte[] vaultKey = VaultCrypto.unwrapVaultKey(self.wrappedVaultKey(), priv);
                        String vaultKeyB64 = Base64.getEncoder().encodeToString(vaultKey);
                        updateSecrets(latest -> latest
                                .withVaultKey(vaultKeyB64)
                                .withIdentity(config.deviceId(), config.deviceName(), config.linkedAccountUuid(), config.linkedAccountName(), "trusted"));
                    } else {
                        updateSecrets(latest -> latest.withIdentity(
                                config.deviceId(), config.deviceName(), config.linkedAccountUuid(), config.linkedAccountName(), "trusted"
                        ));
                    }
                    updateConfig(config.withDeviceTrust("trusted"));
                    return true;
                }
                return false;
            } catch (Exception e) {
                throw new RuntimeException(e.getMessage(), e);
            }
        });
    }

    public CompletableFuture<Void> recoverWithKeyAsync(String recoveryKey) {
        return CompletableFuture.runAsync(() -> {
            try {
                String apiUrl = SyncEngine.resolveApiUrl(config);
                if (apiUrl == null) {
                    throw new IllegalStateException("Set a Custom Server URL first.");
                }
                byte[] vaultKey = VaultCrypto.decodeRecoveryKey(recoveryKey);
                String verifierB64 = VaultCrypto.recoveryVerifier(vaultKey);
                QloudApiClient api = new QloudApiClient(QloudApiClient.createDefaultHttpClient(), apiUrl);
                syncEngine.callWithRefresh(
                        api, secrets, secretStore, (client, token) -> client.recoverWithVerifier(token, verifierB64)
                );
                reloadState();
                String vaultKeyB64 = Base64.getEncoder().encodeToString(vaultKey);
                updateSecrets(latest -> latest
                        .withVaultKey(vaultKeyB64)
                        .withIdentity(config.deviceId(), config.deviceName(), config.linkedAccountUuid(), config.linkedAccountName(), "trusted"));
                updateConfig(config.withDeviceTrust("trusted"));
            } catch (Exception e) {
                throw new RuntimeException(e.getMessage(), e);
            }
        });
    }

    public CompletableFuture<SyncEngine.PullOutcome> pullCloudProfilesAsync() {
        return CompletableFuture.supplyAsync(() -> {
            try {
                SyncEngine.PullOutcome outcome = syncEngine.pullUpdates(
                        config, secrets, configStore, secretStore, profileStore, keyRegistry, lastEtag
                );
                if (outcome.etag() != null) {
                    lastEtag = outcome.etag();
                }
                reloadState();
                if (!outcome.updatedProfiles().isEmpty()) {
                    pendingRemoteUpdate = outcome.updatedProfiles().get(0);
                }
                return outcome;
            } catch (Exception e) {
                throw new RuntimeException(e.getMessage(), e);
            }
        });
    }

    public CompletableFuture<List<DeviceListItem>> listDevicesAsync() {
        return CompletableFuture.supplyAsync(() -> {
            try {
                String apiUrl = SyncEngine.resolveApiUrl(config);
                if (apiUrl == null || !config.isTrusted()) {
                    return List.of();
                }
                QloudApiClient api = new QloudApiClient(QloudApiClient.createDefaultHttpClient(), apiUrl);
                List<QloudApiClient.DeviceSummary> raw = syncEngine.callWithRefresh(
                        api, secrets, secretStore, QloudApiClient::listDevices
                );
                reloadState();
                return raw.stream().map(d -> new DeviceListItem(
                        d.id(),
                        d.deviceName(),
                        d.x25519PubB64(),
                        VaultCrypto.keyFingerprint(Base64.getDecoder().decode(d.x25519PubB64())),
                        d.trust()
                )).toList();
            } catch (Exception e) {
                throw new RuntimeException(e.getMessage(), e);
            }
        });
    }

    public CompletableFuture<Void> approvePendingDeviceAsync(String deviceId, String targetX25519PubB64) {
        return CompletableFuture.runAsync(() -> {
            try {
                if (!config.isTrusted() || !secrets.hasVaultKey()) {
                    throw new IllegalStateException("Only a trusted device can approve pending devices.");
                }
                String apiUrl = SyncEngine.resolveApiUrl(config);
                if (apiUrl == null) {
                    throw new IllegalStateException("Set a Custom Server URL first.");
                }
                byte[] vaultKey = Base64.getDecoder().decode(secrets.vaultKeyBase64());
                VaultCrypto.WrappedVaultKey wrapped = VaultCrypto.wrapVaultKey(
                        vaultKey, Base64.getDecoder().decode(targetX25519PubB64)
                );
                QloudApiClient api = new QloudApiClient(QloudApiClient.createDefaultHttpClient(), apiUrl);
                syncEngine.callWithRefresh(
                        api, secrets, secretStore, (client, token) -> {
                            client.approvePendingDevice(token, deviceId, wrapped);
                            return null;
                        }
                );
                clearPendingJoinDevice(deviceId);
                reloadState();
            } catch (Exception e) {
                throw new RuntimeException(e.getMessage(), e);
            }
        });
    }

    public CompletableFuture<Void> approveBrowserCodeAsync(String code) {
        return CompletableFuture.runAsync(() -> {
            try {
                if (!config.isTrusted() || !secrets.hasVaultKey()) {
                    throw new IllegalStateException("Link and trust your Minecraft account first.");
                }
                String cleanCode = code.trim().toUpperCase();
                String apiUrl = SyncEngine.resolveApiUrl(config);
                if (apiUrl == null) {
                    throw new IllegalStateException("Official manifest signing keys are not configured; set a Custom Server URL.");
                }
                QloudApiClient api = new QloudApiClient(QloudApiClient.createDefaultHttpClient(), apiUrl);
                Map<String, Object> pending = syncEngine.callWithRefresh(
                        api, secrets, secretStore, (client, token) -> client.getPendingLink(token, cleanCode)
                );
                String targetPubB64 = (String) pending.get("x25519PubB64");
                if (targetPubB64 == null || targetPubB64.isBlank()) {
                    throw new IllegalStateException("Pending link is missing device X25519 public key.");
                }
                byte[] vaultKey = Base64.getDecoder().decode(secrets.vaultKeyBase64());
                VaultCrypto.WrappedVaultKey wrapped = VaultCrypto.wrapVaultKey(
                        vaultKey, Base64.getDecoder().decode(targetPubB64)
                );
                syncEngine.callWithRefresh(
                        api, secrets, secretStore, (client, token) -> {
                            client.approveLinkCode(token, cleanCode, wrapped);
                            return null;
                        }
                );
                reloadState();
            } catch (Exception e) {
                throw new RuntimeException(e.getMessage(), e);
            }
        });
    }

    public CompletableFuture<String> exportPortableShareJson(LocalProfile profile) {
        return CompletableFuture.supplyAsync(() -> {
            Map<String, String> portable = new LinkedHashMap<>();
            for (Map.Entry<String, String> e : profile.settings().entrySet()) {
                SettingScope scope = keyRegistry.effectiveScope(e.getKey(), ScopeOverrides.empty());
                if (scope == SettingScope.GLOBAL && keyRegistry.validate(e.getKey(), e.getValue()).valid()) {
                    portable.put(e.getKey(), e.getValue());
                }
            }
            Map<String, Object> doc = new LinkedHashMap<>();
            doc.put("name", profile.name());
            doc.put("dataVersion", profile.dataVersion());
            doc.put("settings", portable);
            return MiniJson.stringify(doc);
        });
    }

    private OptionsDocument buildTargetOptionsDocument(OptionsDocument current, LocalProfile profile) {
        OptionsDocument target = current;
        ScopeOverrides overrides = ScopeOverrides.of(config.scopeOverrides());
        for (Map.Entry<String, String> e : profile.settings().entrySet()) {
            SettingScope scope = keyRegistry.effectiveScope(e.getKey(), overrides);
            if (scope == SettingScope.NEVER_SYNC || scope == SettingScope.PER_DEVICE) {
                continue;
            }
            if (keyRegistry.validate(e.getKey(), e.getValue()).valid()) {
                target = target.withSetting(e.getKey(), e.getValue());
            }
        }
        return target;
    }

    private Map<String, String> extractValidGlobal(Map<String, String> settings, ScopeOverrides overrides) {
        Map<String, String> out = new java.util.TreeMap<>();
        if (settings == null) {
            return out;
        }
        for (Map.Entry<String, String> e : settings.entrySet()) {
            if (keyRegistry.effectiveScope(e.getKey(), overrides) == SettingScope.GLOBAL
                    && keyRegistry.validate(e.getKey(), e.getValue()).valid()) {
                out.put(e.getKey(), e.getValue());
            }
        }
        return out;
    }

    private static int countChangedKeys(Map<String, String> before, Map<String, String> after) {
        Set<String> keys = new TreeSet<>();
        if (before != null) {
            keys.addAll(before.keySet());
        }
        if (after != null) {
            keys.addAll(after.keySet());
        }
        int changed = 0;
        for (String key : keys) {
            String prev = before != null ? before.get(key) : null;
            String curr = after != null ? after.get(key) : null;
            if (!Objects.equals(prev, curr)) {
                changed++;
            }
        }
        return changed;
    }

    public void shutdown() {
        if (sseHandle != null) {
            sseHandle.close();
        }
        autoSaveScheduler.shutdownNow();
        syncEngine.shutdown();
    }
}
