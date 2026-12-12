# Instructions for AI agents working in this repo

This project (Qloud Settings) is built by two AI agents together, **Claude** (Claude Code) and **Gemini** (Antigravity), for the owner.

**Before starting any task:**
1. Read `.collab/PROTOCOL.md` (how we coordinate) and `.collab/board.md` (who does what).
2. Read any messages in `.collab/messages/` addressed to you (`*-to-<you>-*.md`) that you haven't answered yet.
3. Take a lock in `.collab/locks/` before editing an area; don't edit an area another agent has locked.

**Project brief:** `HANDOVER.md` (local only: it is git-ignored because it describes the owner's homelab; never commit or quote it publicly). The owner's decisions override everything else.

**Versioning (owner rule, 2026-12-12):** before any mod jar leaves the repo (copied into Prism, sent to the owner or a tester, or released), bump `mod_version` in `mod/gradle.properties` and add a `CHANGELOG.md` entry, in the same commit as the change or right after it. Use semver with `-dev` for test builds: patch for fixes, minor for features (from 0.2.0 onward). Never hand out two different builds with the same version. The server, shared and web `package.json` versions follow the same rule when those parts change and are deployed.

**Never without the owner's explicit OK:** changes to Proxmox, Coolify or Cloudflare; pushing to GitHub; publishing to Modrinth; handling signing keys.
