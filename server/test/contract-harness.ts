/**
 * TEST-ONLY harness: runs the real API (in-memory storage) with a stubbed Mojang check so the mod's
 * Java client can be tested against the actual server. Never use this for deployment.
 *   npx tsx test/contract-harness.ts 3999
 * then in mod/:  QLOUD_REAL_API=http://127.0.0.1:3999 ./gradlew :core:test --tests '*RealServerContractTest*'
 */
import { buildApp } from '../src/app.js';
import { loadConfig } from '../src/config.js';
import { MemoryStorage } from '../src/storage/memory.js';

const port = Number(process.argv[2] ?? 3999);
const app = await buildApp({
  config: { ...loadConfig({ TOKEN_SECRET: 'contract-harness-secret-not-for-production!!' }), port },
  storage: new MemoryStorage(),
  enableRateLimit: false,
  mojangVerifier: async (username) => ({ id: '0123456789abcdef0123456789abcdef', name: username })
});
await app.listen({ port, host: '127.0.0.1' });
console.log(`contract harness listening on http://127.0.0.1:${port}`);
