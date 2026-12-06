# Cloudflare Edge Security & Pages Notes

## 1. Hostnames
- `app.qloud.q7sa.net` -> **Cloudflare Pages** (static build of `/web`, deploying `/web/static/_headers` with strict CSP).
- `qloud.q7sa.net/manifest.json` -> Cloudflare Pages bootstrap mirror #1.
- `api.qloud.q7sa.net` -> **Cloudflare Tunnel** (`cloudflared` on dedicated Proxmox VM).

## 2. Cloudflare Access (Zero Trust)
- **ENABLE** Access on your Coolify dashboard hostname, Proxmox UI, and any admin tools.
- **DO NOT** put Cloudflare Access in front of `api.qloud.q7sa.net` (the Fabric mod authenticates via Mojang `hasJoined` + per-device Bearer tokens).

## 3. Caching & SSE
- Create a Cache Rule: **Bypass cache** for `api.qloud.q7sa.net/v1/*`.
- Cloudflare drops idle HTTP responses around ~100s, so the Fastify SSE hub emits `: heartbeat\n\n` every **30 seconds**.
- Set `TRUST_PROXY=true` in `/server/.env` so Fastify reads `X-Forwarded-For` / `CF-Connecting-IP` safely (only reachable via the tunnel).

## 4. WAF & Rate Limiting (Free Plan)
- Rate-limit `/v1/auth/*` and `/v1/link/*` aggressively at the edge (e.g. 20 req / 10s per IP).
- Cap request body size to 1 MB at Cloudflare edge (server caps blobs at 512 KB).
