# Qloud Settings

Public, open-source Fabric mod, Fastify/PostgreSQL API, and static SvelteKit web dashboard for **end-to-end encrypted, per-key scoped** Minecraft settings sync (`1.19.2` – `26.3`).

## Highlights

- **Per-Key Scoped Sync:** Syncs `options.txt` keys individually (`global`, `per_device`, `per_version`, `never_sync`) instead of overwriting machine-specific graphics settings.
- **Zero-Trust End-to-End Encryption:** Random 256-bit vault key, X25519 device wrapping, HKDF-SHA256, raw DEFLATE + AES-256-GCM, and a one-time Base32 recovery key. No passwords; Mojang `hasJoined` proves account ownership without ever sending Microsoft tokens to the server.
- **Offline-First & Crash-Safe:** Zero network requests until you link an account, atomic writes, automatic 10-backup rotation, and visual diff previews before applying.
- **Three-Tier Mod Compatibility:**
  - **Golden:** Owner-curated deep integration with custom animated controls (Sodium, Iris, Mod Menu, Simple Voice Chat, Zoomify, AppleSkin).
  - **Silver:** Standard automatic support for mod keybinds and safe text configs (opt-in, off by default, client-side secret stripping).
  - **Dirt:** Incompatible or unsafe formats excluded automatically.
- **Server & Domain Portability:** Clients locate the API via an Ed25519-signed `manifest.json` (with `qloud.q7sa.net` initially, migratable to any new host or dedicated domain without updating the mod).

## Monorepo Layout

- `mod/` — Stonecutter `0.10.1` multi-version Fabric mod (`core` plain Java 17 library + animated UI across `1.19.2` – `26.3`)
- `registry/` — Canonical [options-keys.json](registry/options-keys.json) and three-tier [known-mods.json](registry/known-mods.json)
- `fixtures/` — Shared `options.txt` samples and diff/merge vectors verified by both Java and TypeScript tests
- `shared/` — `@qloud/shared` browser/Node TypeScript schemas, WebCrypto E2E primitives, and `options.txt` engine
- `server/` — `@qloud/server` Fastify + Postgres API, migrations, SSE heartbeat hub, Dockerfile, and `docker-compose.yml`
- `web/` — `@qloud/web` static SvelteKit dashboard for Cloudflare Pages with strict CSP
- `manifest/` — Signed service manifest template and offline Ed25519 signing guide
- `infra/` — `cloudflared` and Cloudflare edge WAF/rate-limit notes
- `docs/` — [Threat Model](docs/threat-model.md), [Privacy Policy](docs/privacy-policy.md), [Homelab Deploy](docs/deploy-homelab.md), [Migration Runbook](docs/migration-runbook.md), [Self-Hosting](docs/self-hosting.md), and [Mod Tiers](docs/mod-compatibility-tiers.md)

## Quick Start (Build & Test Everything)

```powershell
# 1. Java core tests, registry diff, and all 6 Fabric version jars (1.19.2 - 26.3)
cd mod
.\gradlew.bat :core:test :core:diffRegistry chiseledBuild

# 2. Shared TypeScript library
cd ..\shared
npm install; npm test; npm run build

# 3. API server
cd ..\server
npm install; npm test; npm run build

# 4. Static web dashboard (output in web/build/)
cd ..\web
npm install; npm run build
```

## License

[MIT](LICENSE)
