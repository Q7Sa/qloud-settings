import { createHash, createHmac, randomBytes, timingSafeEqual } from 'node:crypto';

export type MojangVerifier = (username: string, serverId: string) => Promise<{ id: string; name: string } | null>;

export const defaultMojangVerifier: MojangVerifier = async (username, serverId) => {
  const url = new URL('https://sessionserver.mojang.com/session/minecraft/hasJoined');
  url.searchParams.set('username', username);
  url.searchParams.set('serverId', serverId);

  const res = await fetch(url, { signal: AbortSignal.timeout(8000) });
  if (res.status === 204 || !res.ok) return null;
  const body = (await res.json()) as { id?: string; name?: string };
  if (!body.id || !body.name) return null;
  return { id: body.id.replace(/-/g, ''), name: body.name };
};

export interface AccessTokenClaims {
  sub: string;
  dev: string;
  exp: number;
}

export function issueAccessToken(secret: string, accountUuid: string, deviceId: string, ttlSeconds = 3600): string {
  const claims: AccessTokenClaims = {
    sub: accountUuid,
    dev: deviceId,
    exp: Math.floor(Date.now() / 1000) + ttlSeconds
  };
  const payload = Buffer.from(JSON.stringify(claims), 'utf8').toString('base64url');
  const sig = createHmac('sha256', secret).update(payload).digest('base64url');
  return `${payload}.${sig}`;
}

export function verifyAccessToken(secret: string, token: string): AccessTokenClaims | null {
  const dot = token.indexOf('.');
  if (dot <= 0) return null;
  const payload = token.slice(0, dot);
  const sig = token.slice(dot + 1);
  const expected = createHmac('sha256', secret).update(payload).digest('base64url');
  const a = Buffer.from(sig);
  const b = Buffer.from(expected);
  if (a.length !== b.length || !timingSafeEqual(a, b)) return null;
  try {
    const claims = JSON.parse(Buffer.from(payload, 'base64url').toString('utf8')) as AccessTokenClaims;
    if (!claims.sub || !claims.dev || claims.exp < Math.floor(Date.now() / 1000)) return null;
    return claims;
  } catch {
    return null;
  }
}

export function generateRefreshToken(): string {
  return randomBytes(32).toString('base64url');
}

export function hashToken(token: string): string {
  return createHash('sha256').update(token).digest('hex');
}
