package net.q7sa.qloudsettings.core.manifest;

import net.q7sa.qloudsettings.core.crypto.VaultCrypto;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.util.Base64;

/**
 * Offline CLI tool for generating Ed25519 manifest keypairs (for USB storage)
 * and signing {@code manifest.json} payloads.
 */
public final class ManifestSignerCli {
    private ManifestSignerCli() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length == 2 && "--keygen".equals(args[0])) {
            Path outDir = Path.of(args[1]);
            Files.createDirectories(outDir);
            KeyPair kp = VaultCrypto.generateEd25519KeyPair();
            String pubRawB64 = Base64.getEncoder().encodeToString(VaultCrypto.exportRawPublicKey(kp.getPublic()));
            String privPkcs8B64 = Base64.getEncoder().encodeToString(kp.getPrivate().getEncoded());
            Files.writeString(outDir.resolve("manifest.pub.b64"), pubRawB64 + "\n", StandardCharsets.UTF_8);
            Files.writeString(outDir.resolve("manifest.key.b64"), privPkcs8B64 + "\n", StandardCharsets.UTF_8);
            System.out.println("Generated Ed25519 manifest keypair in " + outDir.toAbsolutePath());
            return;
        }

        if (args.length == 4 && "--sign".equals(args[0])) {
            byte[] manifestBytes = Files.readAllBytes(Path.of(args[1]));
            String privB64 = Files.readString(Path.of(args[2]), StandardCharsets.UTF_8).trim();
            PrivateKey priv = VaultCrypto.importPkcs8Ed25519PrivateKey(Base64.getDecoder().decode(privB64));
            byte[] sig = VaultCrypto.signEd25519(priv, manifestBytes);
            String sigB64 = Base64.getEncoder().encodeToString(sig);
            Files.writeString(Path.of(args[3]), sigB64 + "\n", StandardCharsets.UTF_8);
            System.out.println("Wrote Ed25519 signature to " + args[3]);
            return;
        }

        System.err.println("Usage:");
        System.err.println("  --keygen <outDir>");
        System.err.println("  --sign <manifest.json> <manifest.key.b64> <manifest.json.sig>");
        System.exit(1);
    }
}
