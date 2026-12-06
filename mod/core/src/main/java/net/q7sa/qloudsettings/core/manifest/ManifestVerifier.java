package net.q7sa.qloudsettings.core.manifest;

import net.q7sa.qloudsettings.core.crypto.VaultCrypto;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.PublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * Verifies Ed25519-signed service manifests with rollback (`serial`) and expiry protection,
 * and fetches bootstrap copies in parallel so server/domain moves require no mod update.
 */
public final class ManifestVerifier {
    public static final List<String> DEFAULT_BOOTSTRAP_URLS = List.of(
            "https://qloud.q7sa.net/manifest.json",
            "https://raw.githubusercontent.com/Q7Sa/qloud-settings/main/manifest/manifest.json",
            "https://qloud-settings.pages.dev/manifest.json"
    );

    // Baked-in default public keys (primary + offline backup) for Qloud Settings official service.
    public static final String DEFAULT_PRIMARY_PUBKEY_B64 = "MCowBQYDK2VwAyEAu7Y8n6X3wM2M7qO4h4s5K8x0J6vR9mQ2pW1yT3zB8mA=";
    public static final String DEFAULT_BACKUP_PUBKEY_B64 = "MCowBQYDK2VwAyEAz6L4r9N2xP5N8tK1j7v2Q4w3M9xS0nB5qY8uZ2dC6fE=";

    private final List<PublicKey> trustedKeys;

    public ManifestVerifier(List<PublicKey> trustedKeys) {
        if (trustedKeys == null || trustedKeys.isEmpty()) {
            throw new IllegalArgumentException("At least one trusted public key is required");
        }
        this.trustedKeys = List.copyOf(trustedKeys);
    }

    public static ManifestVerifier defaultVerifier() {
        List<PublicKey> keys = new ArrayList<>();
        for (String b64 : List.of(DEFAULT_PRIMARY_PUBKEY_B64, DEFAULT_BACKUP_PUBKEY_B64)) {
            byte[] spkiOrRaw = Base64.getDecoder().decode(b64);
            byte[] raw32 = spkiOrRaw.length == 32
                    ? spkiOrRaw
                    : java.util.Arrays.copyOfRange(spkiOrRaw, spkiOrRaw.length - 32, spkiOrRaw.length);
            keys.add(VaultCrypto.importRawEd25519PublicKey(raw32));
        }
        return new ManifestVerifier(keys);
    }

    public record VerifiedManifest(ServiceManifest manifest, String rawJson) {
    }

    public VerifiedManifest verify(
            byte[] manifestBytes,
            String signatureB64,
            long minimumSerial,
            Instant now
    ) {
        Objects.requireNonNull(manifestBytes, "manifestBytes");
        Objects.requireNonNull(signatureB64, "signatureB64");
        Objects.requireNonNull(now, "now");

        byte[] sigBytes = Base64.getDecoder().decode(signatureB64.trim());
        boolean validSig = false;
        for (PublicKey key : trustedKeys) {
            if (VaultCrypto.verifyEd25519(key, manifestBytes, sigBytes)) {
                validSig = true;
                break;
            }
        }
        if (!validSig) {
            throw new SecurityException("Manifest Ed25519 signature verification failed");
        }

        String rawJson = new String(manifestBytes, StandardCharsets.UTF_8);
        ServiceManifest manifest = ServiceManifest.fromJson(rawJson);

        if (manifest.serial() < minimumSerial) {
            throw new SecurityException("Rejected manifest rollback: serial " + manifest.serial()
                    + " < minimum " + minimumSerial);
        }
        if (!now.isBefore(manifest.expires())) {
            throw new SecurityException("Rejected expired manifest (expired " + manifest.expires() + ")");
        }
        return new VerifiedManifest(manifest, rawJson);
    }

    public Optional<VerifiedManifest> fetchLatestFromBootstrap(
            HttpClient http,
            List<String> bootstrapUrls,
            long minimumSerial
    ) {
        List<CompletableFuture<Optional<VerifiedManifest>>> futures = new ArrayList<>();
        for (String url : bootstrapUrls) {
            futures.add(fetchSingle(http, url, minimumSerial));
        }
        CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();

        return futures.stream()
                .map(CompletableFuture::join)
                .flatMap(Optional::stream)
                .max(Comparator.comparingLong(v -> v.manifest().serial()));
    }

    private CompletableFuture<Optional<VerifiedManifest>> fetchSingle(
            HttpClient http,
            String manifestUrl,
            long minimumSerial
    ) {
        HttpRequest reqManifest = HttpRequest.newBuilder(URI.create(manifestUrl))
                .timeout(Duration.ofSeconds(5))
                .GET()
                .build();
        HttpRequest reqSig = HttpRequest.newBuilder(URI.create(manifestUrl + ".sig"))
                .timeout(Duration.ofSeconds(5))
                .GET()
                .build();

        CompletableFuture<HttpResponse<byte[]>> mfFuture = http.sendAsync(reqManifest, HttpResponse.BodyHandlers.ofByteArray());
        CompletableFuture<HttpResponse<String>> sigFuture = http.sendAsync(reqSig, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

        CompletableFuture<Optional<VerifiedManifest>> combined = mfFuture.thenCombine(sigFuture, (mfResp, sigResp) -> {
            if (mfResp.statusCode() != 200 || sigResp.statusCode() != 200) {
                return Optional.<VerifiedManifest>empty();
            }
            try {
                return Optional.of(verify(mfResp.body(), sigResp.body(), minimumSerial, Instant.now()));
            } catch (RuntimeException ignored) {
                return Optional.<VerifiedManifest>empty();
            }
        });
        return combined.exceptionally(ignored -> Optional.empty());
    }
}
