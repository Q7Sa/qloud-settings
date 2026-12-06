package net.q7sa.qloudsettings.core.sync;

import net.q7sa.qloudsettings.core.crypto.VaultCrypto;
import net.q7sa.qloudsettings.core.json.MiniJson;
import net.q7sa.qloudsettings.core.storage.ClientConfig;
import net.q7sa.qloudsettings.core.storage.DeviceSecrets;
import net.q7sa.qloudsettings.core.storage.LocalProfile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Coordinates debounced background encrypted uploads and offline queueing.
 * Never initiates network activity unless {@link ClientConfig#cloudLinked()} is true.
 */
public final class SyncEngine {
    public static final int FULL_SNAPSHOT_INTERVAL = 20;

    private final OfflineSyncQueue queue;
    private final ScheduledExecutorService scheduler;
    private ScheduledFuture<?> pendingDebounce;
    private int saveCounter;

    public SyncEngine(OfflineSyncQueue queue) {
        this.queue = Objects.requireNonNull(queue, "queue");
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "qloud-sync");
            t.setDaemon(true);
            return t;
        });
    }

    public synchronized void scheduleProfilePush(
            ClientConfig config,
            DeviceSecrets secrets,
            LocalProfile profile,
            String baseSnapshotId,
            Runnable onSynced,
            java.util.function.Consumer<String> onOfflineQueued
    ) {
        if (!config.cloudLinked() || !secrets.hasVaultKey() || secrets.deviceToken() == null) {
            return;
        }
        if (pendingDebounce != null) {
            pendingDebounce.cancel(false);
        }
        pendingDebounce = scheduler.schedule(() -> {
            try {
                pushOrQueue(config, secrets, profile, baseSnapshotId);
                if (onSynced != null) {
                    onSynced.run();
                }
            } catch (Exception e) {
                if (onOfflineQueued != null) {
                    onOfflineQueued.accept(e.getMessage());
                }
            }
        }, 1200L, TimeUnit.MILLISECONDS);
    }

    public CompletableFuture<Void> pushOrQueueAsync(ClientConfig config, DeviceSecrets secrets, LocalProfile profile, String baseSnapshotId) {
        return CompletableFuture.runAsync(() -> {
            try {
                pushOrQueue(config, secrets, profile, baseSnapshotId);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }, scheduler);
    }

    public void pushOrQueue(ClientConfig config, DeviceSecrets secrets, LocalProfile profile, String baseSnapshotId) throws IOException {
        if (!config.cloudLinked() || !secrets.hasVaultKey()) {
            return;
        }
        byte[] vaultKey = Base64.getDecoder().decode(secrets.vaultKeyBase64());
        boolean fullSnapshot = (saveCounter % FULL_SNAPSHOT_INTERVAL) == 0;
        saveCounter++;

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", profile.id());
        body.put("name", profile.name());
        body.put("dataVersion", profile.dataVersion());
        body.put("settings", profile.settings());
        body.put("modConfigs", config.modConfigSyncEnabled() ? profile.modConfigs() : Map.of());
        body.put("modVersions", profile.modVersions());
        byte[] plaintext = MiniJson.stringify(body).getBytes(StandardCharsets.UTF_8);

        String aad = profile.id() + ":" + (baseSnapshotId == null ? "root" : baseSnapshotId) + ":" + profile.dataVersion();
        VaultCrypto.EncryptedPayload encrypted = VaultCrypto.encryptItem(vaultKey, "profile:" + profile.id(), aad, plaintext);
        String contentHash = VaultCrypto.contentHash(vaultKey, plaintext);

        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("baseSnapshotId", baseSnapshotId);
        envelope.put("kind", fullSnapshot ? "full" : "delta");
        envelope.put("nonceB64", encrypted.nonceB64());
        envelope.put("ciphertextB64", encrypted.ciphertextB64());
        envelope.put("aad", aad);
        envelope.put("contentHash", contentHash);
        envelope.put("size", encrypted.ciphertextB64().length());
        envelope.put("profileName", profile.name());

        String apiUrl = resolveApiUrl(config);
        if (apiUrl == null || secrets.deviceToken() == null) {
            queue.enqueue(new OfflineSyncQueue.QueuedUpload(
                    profile.id(),
                    baseSnapshotId,
                    fullSnapshot,
                    MiniJson.stringify(envelope),
                    Instant.now()
            ));
            return;
        }

        QloudApiClient api = new QloudApiClient(QloudApiClient.createDefaultHttpClient(), apiUrl);
        try {
            api.putSnapshot(secrets.deviceToken(), profile.id(), envelope);
        } catch (Exception e) {
            queue.enqueue(new OfflineSyncQueue.QueuedUpload(
                    profile.id(),
                    baseSnapshotId,
                    fullSnapshot,
                    MiniJson.stringify(envelope),
                    Instant.now()
            ));
            throw new IOException("Queued offline: " + e.getMessage(), e);
        }
    }

    public static String resolveApiUrl(ClientConfig config) {
        if (config.customServerUrl() != null && !config.customServerUrl().isBlank()) {
            return config.customServerUrl().trim();
        }
        if (!net.q7sa.qloudsettings.core.manifest.ManifestVerifier.hasConfiguredKeys()) {
            return null;
        }
        if (config.cachedManifestJson() != null && !config.cachedManifestJson().isBlank()) {
            try {
                return net.q7sa.qloudsettings.core.manifest.ServiceManifest.fromJson(config.cachedManifestJson())
                        .api().get(0);
            } catch (RuntimeException ignored) {
                return "https://qloud-api.q7sa.net";
            }
        }
        return "https://qloud-api.q7sa.net";
    }

    public void shutdown() {
        scheduler.shutdownNow();
    }
}
