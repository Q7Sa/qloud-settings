# Server & Domain Migration Runbook

Use this runbook to move Qloud Settings to a new VPS/homelab host **or** migrate from `qloud.q7sa.net` to a dedicated domain without requiring users to update the mod.

## Steps
1. **Provision & Restore Database on New Host:**
   - Start `/server/docker-compose.yml` on the new host with a fresh `TOKEN_SECRET` and `POSTGRES_PASSWORD`.
   - Restore the latest PostgreSQL backup (`pg_restore` or WAL-G point-in-time recovery) and verify `/readyz` returns `{"ok":true}`.
2. **Sign New Service Manifest (`serial + 1`):**
   - Edit `manifest/manifest.json` with incremented `serial`, updated `api` URL(s), updated `web` URL (if domain changed), and fresh `expires`.
   - Plug in your offline signing USB key and run `ManifestSignerCli --sign` to produce `manifest.json.sig`.
3. **Publish Manifest Mirrors:**
   - Upload `manifest.json` + `manifest.json.sig` to the GitHub repository (`manifest/`), Cloudflare Pages, and the project domain.
4. **Verify Client Rollover:**
   - Clients pick up the higher-serial signed manifest automatically on startup or refresh.
   - Keep the old host in `read-only` or redirecting during the manifest cache TTL window, then decommission.
