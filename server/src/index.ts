import { buildApp } from './app.js';
import { loadConfig } from './config.js';
import { MemoryStorage } from './storage/memory.js';
import { PostgresStorage } from './storage/postgres.js';

async function main() {
  const config = loadConfig();
  let storage;
  if (config.databaseUrl) {
    const pgStorage = new PostgresStorage(config.databaseUrl);
    await pgStorage.migrate();
    storage = pgStorage;
  } else {
    console.warn('DATABASE_URL not set; starting with in-memory storage (dev only)');
    storage = new MemoryStorage();
  }

  const app = await buildApp({ config, storage });
  await app.listen({ port: config.port, host: '0.0.0.0' });
  console.log(`Qloud Settings API listening on :${config.port}`);
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
