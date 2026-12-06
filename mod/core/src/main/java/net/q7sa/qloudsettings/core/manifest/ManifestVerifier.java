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

    public static final String KEYS_RESOURCE = "/net/q7sa/qloudsettings/core/manifest/public-keys.properties";

    private static final byte[] ED25519_SPKI_PREFIX = new byte[]{
            0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00
    };

    private final List<PublicKey> trustedKeys;

    public ManifestVerifier(List<PublicKey> trustedKeys) {
        if (trustedKeys == null || trustedKeys.isEmpty()) {
            throw new IllegalArgumentException("At least one trusted public key is required");
        }
        this.trustedKeys = List.copyOf(trustedKeys);
    }

    public static boolean hasConfiguredKeys() {
        return !loadConfiguredKeys().isEmpty();
    }

    public static ManifestVerifier defaultVerifier() {
        List<PublicKey> keys = loadConfiguredKeys();
        if (keys.isEmpty()) {
            throw new IllegalStateException(
                    "Official manifest signing keys are not configured in this build. "
                            + "Set a Custom Server URL for self-hosting/testing or build with real manifest public keys."
            );
        }
        return new ManifestVerifier(keys);
    }

    private static List<PublicKey> loadConfiguredKeys() {
        try (var in = ManifestVerifier.class.getResourceAsStream(KEYS_RESOURCE)) {
            if (in == null) {
                return List.of();
            }
            var props = new java.util.Properties();
            props.load(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
            List<PublicKey> keys = new ArrayList<>();
            for (String propName : List.of("primary", "backup")) {
                String b64 = props.getProperty(propName, "").trim();
                if (!b64.isEmpty()) {
                    keys.add(parseEd25519PublicKey(b64));
                }
            }
            return List.copyOf(keys);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to read configured manifest public keys", e);
        }
    }

    public static PublicKey parseEd25519PublicKey(String b64) {
        byte[] decoded = Base64.getDecoder().decode(Objects.requireNonNull(b64, "b64").trim());
        byte[] raw32;
        if (decoded.length == 32) {
            raw32 = decoded;
        } else if (decoded.length == 44
                && java.util.Arrays.equals(decoded, 0, ED25519_SPKI_PREFIX.length, ED25519_SPKI_PREFIX, 0, ED25519_SPKI_PREFIX.length)) {
            raw32 = java.util.Arrays.copyOfRange(decoded, ED25519_SPKI_PREFIX.length, decoded.length);
        } else {
            throw new IllegalArgumentException(
                    "Manifest public key must be Base64 of 32 raw bytes or 44-byte Ed25519 SPKI DER (got "
                            + decoded.length + " bytes)"
            );
        }
        return VaultCrypto.importRawEd25519PublicKey(raw32);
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
