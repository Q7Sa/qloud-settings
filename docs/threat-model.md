# Qloud Settings Threat Model

## What We Protect Against (In Scope)
1. **Compromised Server or Hijacked Domain:** All profiles, deltas, and mod configs are compressed and encrypted client-side with AES-256-GCM under keys derived from the user's random 256-bit vault key. The server never receives plaintext vault items or Minecraft/Microsoft tokens.
2. **Compromised Server Redirecting Clients:** Service discovery relies on an Ed25519-signed `manifest.json` verified against two offline public keys baked into the mod, with monotonic `serial` rollback protection.
3. **Malicious Remote Payloads / Path Traversal:** The mod treats even its own server as untrusted: every `options.txt` value is validated against `KeyRegistry` bounds/enums before writing, and every mod config path is canonicalized under `<gameDir>/config/` rejecting `..`, symlinks, executables, and files over 512 KB.
4. **Secret Leakage in Mod Configs:** `SecretScrubber` strips API keys, passwords, tokens, and webhooks client-side before encryption.
5. **Stolen Device Token:** Each device receives its own short-lived access token + revocable refresh token (`DELETE /v1/devices/:id`).

## Out of Scope (Honest Limitations)
- **Malicious local mods or a compromised OS:** Another mod running in the same JVM can inspect memory or `options.txt` directly.
- **Loss of all devices AND recovery key:** Because encryption is strictly end-to-end with zero server escrow, neither Q7 nor anyone else can recover lost keys.
- **Forward secrecy after device revocation:** Revoking a device blocks API access immediately; rotating the vault key requires re-encrypting snapshots from a trusted device.
