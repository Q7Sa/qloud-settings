# Mod Compatibility Tiers (Golden / Silver / Dirt)

Qloud Settings classifies installed Fabric mods into three clear tiers so players always know how each mod is supported.

## Golden Tier (Curated Deep Integration)
Manually chosen and curated by Q7 in `/registry/known-mods.json`.
- Provides **custom tailored controls** (sliders, toggles, enum selectors grouped by section) both in-game (`QloudGoldenModScreen`) and on the Web Dashboard.
- Automatically configures safe config paths and per-mod secret-stripping rules (`stripKeys`).
- **Currently curated Golden mods:** Sodium, Iris Shaders, Mod Menu, Simple Voice Chat, Zoomify, AppleSkin.

### Adding a New Golden Mod
Add an entry under `mods` in `/registry/known-mods.json` with `"tier": "golden"`, `"configPath"`, `"format"` (`json`, `properties`, or `json5`), optional `"stripKeys"`, and `"controls": [...]`. Both the Java mod and the TypeScript web dashboard pick up the new Golden controls automatically from that single file.

## Silver Tier (Standard Automatic Support)
Any mod not explicitly marked Golden or Dirt that uses standard conventions:
- Keybinds under `key_*` in `options.txt`, and/or
- Safe text config files under `config/` (`.json`, `.json5`, `.toml`, `.properties`, `.yaml`, `.yml`, `.cfg`, `.txt` up to 512 KB).
- Subject to automatic client-side `SecretScrubber` filtering before encryption.

## Dirt Tier (Incompatible / Excluded)
Mods explicitly listed as `"tier": "dirt"` (e.g. `kubejs`, `crafttweaker`, `optifabric`) or mods whose configuration cannot be safely detected via standard `options.txt` / text config conventions. Dirt-tier mods are locked from automatic sync for safety and stability.
