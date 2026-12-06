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
import java.util.Base64;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Coordinates local profiles, automatic backups, Golden/Silver/Dirt mod scanning,
 * OS-private secret storage, and opt-in end-to-end encrypted cloud sync (API v1.1).
 * Zero network traffic occurs until the user explicitly links an account.
 */
public final class QloudService {
    private static final Logger LOGGER = LoggerFactory.getLogger("qloudsettings");

    private final Path gameDir;
    private final KeyRegistry keyRegistry;
    private final KnownModsRegistry knownModsRegistry;
    private final ClientConfigStore configStore;
    private final SecretStore secretStore;
    private final LocalProfileStore profileStore;
    private final LocalBackupStore backupStore;
    private final OfflineSyncQueue syncQueue;
    private final SyncEngine syncEngine;

    private ClientConfig config;
    private DeviceSecrets secrets;
    private QloudApiClient.SseHandle sseHandle;
    private volatile String lastEtag;
    private volatile LocalProfile pendingRemoteUpdate;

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
            this.secrets = this.secrets.withIdentity(
                    this.config.deviceId(),
                    this.config.deviceName(),
                    this.config.linkedAccountUuid(),
                    this.config.linkedAccountName(),
                    "trusted"
            );
            this.secretStore.save(this.secrets);
        }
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

    public synchronized void updateSecrets(DeviceSecrets next) throws IOException {
        this.secrets = next;
        secretStore.save(next);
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
                        if (config.deviceId() != null && config.deviceId().equals(evt.sourceDeviceId())) {
                            return;
                        }
                        pullCloudProfilesAsync().thenAccept(outcome -> {
                            if (!outcome.updatedProfiles().isEmpty()) {
                                pendingRemoteUpdate = outcome.updatedProfiles().get(0);
                                if (onRemoteProfileUpdated != null) {
                                    onRemoteProfileUpdated.run();
                                }
                            }
                        });
                    }
                },
                err -> LOGGER.debug("SSE background status: {}", err.getMessage())
        );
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

        LocalProfile saved = profileStore.saveSnapshot(
                null,
                name,
                description,
                dataVersion,
                syncableSettings,
                config.scopeOverrides(),
                modConfigs,
                modVersions,
                "Saved from game"
        );
        updateConfig(config.withActiveProfileId(saved.id()));

        if (config.isTrusted()) {
            syncEngine.scheduleProfilePush(
                    configStore,
                    secretStore,
                    profileStore,
                    keyRegistry,
                    saved,
                    outcome -> {
                        try {
                            reloadState();
                        } catch (IOException ignored) {
                        }
                    },
                    err -> LOGGER.warn("Offline queued sync for {}: {}", saved.name(), err)
            );
        }
        return saved;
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
        updateConfig(config.withActiveProfileId(profile.id()));
        McCompat.reloadOptionsLive(needsReload);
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
                "https://ko-fi.com/q7sa",
                null,
                null,
                null
        );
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
                    updateSecrets(new DeviceSecrets(vaultB64, privB64, pubB64, tokens.deviceToken(), tokens.refreshToken())
                            .withIdentity(tokens.deviceId(), config.deviceName(), tokens.uuid(), tokens.username(), "trusted"));
                    updateConfig(config.withCloudAccount(
                            true, "trusted", tokens.deviceId(), config.deviceName(), tokens.uuid(), tokens.username()
                    ));
                    return new LinkOutcome(false, recoveryKey, fingerprint);
                }

                // Existing account -> pending approval (discard temporary vault key)
                updateSecrets(new DeviceSecrets(null, privB64, pubB64, tokens.deviceToken(), tokens.refreshToken())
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
                        DeviceSecrets fresh = secretStore.load();
                        updateSecrets(fresh
                                .withVaultKey(Base64.getEncoder().encodeToString(vaultKey))
                                .withIdentity(config.deviceId(), config.deviceName(), config.linkedAccountUuid(), config.linkedAccountName(), "trusted"));
                    } else {
                        DeviceSecrets fresh = secretStore.load();
                        updateSecrets(fresh.withIdentity(config.deviceId(), config.deviceName(), config.linkedAccountUuid(), config.linkedAccountName(), "trusted"));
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
                updateSecrets(secretStore.load()
                        .withVaultKey(Base64.getEncoder().encodeToString(vaultKey))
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

    public void shutdown() {
        if (sseHandle != null) {
            sseHandle.close();
        }
        syncEngine.shutdown();
    }
}
