# Self-Hosting Guide

Anyone can run their own private Qloud Settings server using Docker Compose.

## 1. Start the Server
```bash
git clone https://github.com/Q7Sa/qloud-settings.git
cd qloud-settings/server
cp .env.example .env
# Edit .env and set strong POSTGRES_PASSWORD and TOKEN_SECRET (32+ chars)
docker compose up -d --build
```

Verify health:
```bash
curl http://127.0.0.1:3000/healthz
curl http://127.0.0.1:3000/readyz
```

## 2. Point the Mod to Your Server
1. Open **Qloud Settings** in Minecraft (`K` or via Options -> *Qloud Settings...*).
2. Go to the **Cloud & Support** tab.
3. Paste your server's HTTPS URL (e.g. `https://sync.yourdomain.com`) into the URL box and click **Save Custom URL**.
4. Click **Link Minecraft Account** to authenticate via Mojang `hasJoined` and generate your local E2E vault key.

## 3. Host the Web Dashboard
Because the public `qloud.q7sa.net` Content-Security-Policy (`connect-src`) restricts browser connections to `qloud-api.q7sa.net`, self-hosters must build and serve their own copy of `web/` configured for their own API domain.
