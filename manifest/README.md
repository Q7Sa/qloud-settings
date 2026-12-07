# Signed service manifest

The mod never hard-codes the API server address. It downloads `manifest.json` + `manifest.json.sig` from built-in bootstrap locations (`qloud.q7sa.net`, this GitHub repo, Cloudflare Pages), checks the Ed25519 signature against the public keys in `public-keys.properties`, and uses the server address inside. That is how the server can move to a new host or domain **without players updating the mod**.

- `public-keys.properties`: the official public keys (primary + backup). Public, built into the mod.
- `manifest.json`: the current signed note. **Never edit it without re-signing.** Git treats it as binary (see `.gitattributes`) because the signature covers its exact bytes.
- `manifest.json.sig`: the signature.
- The private keys are kept offline by the owner and are never committed, uploaded, or pasted anywhere.

## When to re-sign

Only when the note changes: moving the server/domain, changing the donation link, posting a status message, raising `minModVersion`, or renewing before `expires` (notes last one year). Mod releases, server deploys and known-mods list changes do **not** need a new signature.

## Re-signing (about a minute)

1. Edit `manifest.json`: change what you need and **increase `serial` by 1** (clients reject a serial lower than the newest they've seen). Keep it valid JSON; update `issued`/`expires` when renewing.
2. With the USB key plugged in (replace `E:`), from the repo root:

```powershell
java -cp mod\core\build\classes\java\main net.q7sa.qloudsettings.core.manifest.ManifestSignerCli --sign manifest\manifest.json E:\qloud-keys\primary\manifest.key.b64 manifest\manifest.json.sig
```

3. Run `.\gradlew.bat :core:test` in `mod/` (`ManifestVerifierTest` verifies the published signature), then commit and push both files.

If the primary key is lost, sign with `E:\qloud-keys\backup\manifest.key.b64`; the mod trusts both.

## Generating keys (done once, 2026-12-07)

```powershell
java -cp mod\core\build\classes\java\main net.q7sa.qloudsettings.core.manifest.ManifestSignerCli --keygen E:\qloud-keys\primary
```
