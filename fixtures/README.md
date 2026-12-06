# Shared Test Fixtures

Cross-language test vectors consumed by:
- Java `:core` unit tests (`mod/core/src/test/java`)
- TypeScript `/shared` tests (Phase 3+)

## Contents

- `options/` — Representative `options.txt` files across Minecraft `1.19.2` – `26.3`, including Windows CRLF (`1.20.1.txt`) and `edge-cases.txt` (colons inside values, unknown modded keys, blank/malformed lines).
- `diff-cases.json` — Expected scoped diff outputs between two `options.txt` inputs.
- `merge-cases.json` — Expected per-key 3-way merge outputs (`base`, `local`, `remote`) and conflict detection vectors.

Both Java and TypeScript implementations must produce identical results on every vector in this directory.
