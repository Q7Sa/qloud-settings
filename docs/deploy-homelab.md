# Homelab Deployment Guide (Proxmox · Coolify · Cloudflare)

## 1. Proxmox Dedicated VM
- Create a dedicated **Debian QEMU VM** (`qloud-api`, 2 vCPU, 4 GB RAM, 40 GB disk) — do **not** run inside privileged `CT101`.
- Enable Proxmox firewall on the VM: **zero inbound ports from the internet**, SSH only from your admin LAN/VPN.
- Schedule regular `vzdump` backups to `Storage-4TB`.

## 2. Protect Admin Panels First
- Put your Coolify dashboard hostname (and Proxmox web UI if exposed) behind **Cloudflare Access (Zero Trust)** before public launch.

## 3. Coolify Stack
- Add the new VM to your existing Coolify dashboard as a managed server over SSH.
- Create a `qloud-settings` project with `staging` and `production` environments pointing to `/server/docker-compose.yml`.
- Configure secret environment variables in Coolify (see `/server/.env.example`): `POSTGRES_PASSWORD`, `TOKEN_SECRET` (32+ random chars), `CORS_ORIGINS=https://app.qloud.q7sa.net`, `PUBLIC_BASE_URL=https://api.qloud.q7sa.net`.
- Enable Coolify scheduled PostgreSQL backups to Cloudflare R2 + optional WAL-G continuous PITR.

## 4. Cloudflare Tunnel & Pages
- Run a dedicated `cloudflared` tunnel inside the VM using `/infra/cloudflared/config.example.yml` routing `api.qloud.q7sa.net -> http://127.0.0.1:3000`.
- Deploy `/web` to **Cloudflare Pages** (`app.qloud.q7sa.net`, build command `cd shared && npm ci && npm run build && cd ../web && npm ci && npm run build`, output `web/build`).
