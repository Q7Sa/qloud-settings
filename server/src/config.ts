export interface ServerConfig {
  port: number;
  databaseUrl: string;
  tokenSecret: string;
  corsOrigins: string[];
  publicBaseUrl: string;
  trustProxy: boolean;
  /** Use Cloudflare's CF-Connecting-IP as the client IP. Only safe when the API is reachable solely through Cloudflare (tunnel). */
  trustCloudflare: boolean;
  quotaMaxAccountBytes: number;
  quotaMaxBlobBytes: number;
  maxSnapshotsPerProfile: number;
}

export function loadConfig(env: NodeJS.ProcessEnv = process.env): ServerConfig {
  const tokenSecret = env.TOKEN_SECRET ?? 'dev-only-insecure-secret-change-me-32chars';
  if (env.NODE_ENV === 'production' && tokenSecret.length < 32) {
    throw new Error('TOKEN_SECRET must be at least 32 characters in production');
  }
  return {
    port: Number(env.PORT ?? 3000),
    databaseUrl: env.DATABASE_URL ?? '',
    tokenSecret,
    corsOrigins: (env.CORS_ORIGINS ?? 'https://app.qloud.q7sa.net,http://localhost:5173')
      .split(',')
      .map((s) => s.trim())
      .filter(Boolean),
    publicBaseUrl: (env.PUBLIC_BASE_URL ?? 'https://api.qloud.q7sa.net').replace(/\/$/, ''),
    trustProxy: (env.TRUST_PROXY ?? 'false') === 'true',
    trustCloudflare: (env.TRUST_CLOUDFLARE ?? 'false') === 'true',
    quotaMaxAccountBytes: Number(env.QUOTA_MAX_ACCOUNT_BYTES ?? 5 * 1024 * 1024),
    quotaMaxBlobBytes: Number(env.QUOTA_MAX_BLOB_BYTES ?? 512 * 1024),
    maxSnapshotsPerProfile: Number(env.MAX_SNAPSHOTS_PER_PROFILE ?? 50)
  };
}
