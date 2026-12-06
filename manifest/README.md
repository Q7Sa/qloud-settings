# Signed Service Manifest

The mod never hard-codes the API server URL. Instead, it fetches `manifest.json` + `manifest.json.sig` from bootstrap URLs (`qloud.q7sa.net`, GitHub raw, Cloudflare Pages) and verifies the Ed25519 signature using baked-in public keys.

## Generating an Offline USB Keypair

```powershell
cd mod
.\gradlew.bat :core:run --main=net.q7sa.qloudsettings.core.manifest.ManifestSignerCli --args="--keygen C:\usb-backup\qloud-keys"
```

Keep `manifest.key.b64` **offline on a USB drive**. Bake `manifest.pub.b64` into `ManifestVerifier` (primary + backup).

## Signing a Manifest Update (Server or Domain Migration)

1. Increment `serial` (e.g. `1` -> `2`) and update `api` / `web` (e.g. from `qloud.q7sa.net` to a dedicated domain).
2. Sign the exact file bytes:

```powershell
java -cp mod/core/build/libs/qloudsettings-core-0.1.0-dev.jar `
  net.q7sa.qloudsettings.core.manifest.ManifestSignerCli `
  --sign manifest/manifest.json C:\usb-backup\qloud-keys\manifest.key.b64 manifest/manifest.json.sig
```

3. Publish `manifest.json` + `manifest.json.sig` to all bootstrap mirrors.
