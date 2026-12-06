import type { WrappedVaultKey } from '@qloud/shared';

export class ApiError extends Error {
  readonly status: number;
  readonly code: string;
  readonly currentHeadSnapshotId: string | null;

  constructor(status: number, code: string, message: string, currentHeadSnapshotId: string | null = null) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
    this.code = code;
    this.currentHeadSnapshotId = currentHeadSnapshotId;
  }
}

export function normalizeApiUrl(raw: string): string {
  let trimmed = raw.trim().replace(/\/+$/, '');
  if (trimmed.endsWith('/v1')) {
    trimmed = trimmed.slice(0, -3).replace(/\/+$/, '');
  }
  return trimmed;
}

export interface SessionTokens {
  deviceToken: string;
  refreshToken: string;
}

export interface LinkRequestResult {
  linkId: string;
  code: string;
  pollSecret: string;
  expiresAt: string;
}

export interface LinkPollResult {
  status: 'pending' | 'approved';
  deviceId?: string;
  deviceToken?: string;
  refreshToken?: string;
  wrappedVaultKey?: WrappedVaultKey;
}

export interface RefreshTokensResult {
  deviceToken: string;
  refreshToken: string;
}

export interface RemoteDevice {
  id: string;
  deviceName: string;
  x25519PubB64: string;
  trust: 'trusted' | 'pending';
  createdAt: string;
  lastSeenAt: string;
}

export interface RemoteProfileSummary {
  profileId: string;
  profileName: string;
  headSnapshotId: string | null;
  updatedAt: string;
}

export interface RemoteSnapshotMeta {
  snapshotId: string;
  profileId: string;
  baseSnapshotId: string | null;
  kind: 'full' | 'delta';
  dataVersion: number;
  byteSize: number;
  sourceDeviceId: string;
  createdAt: string;
}

export interface RemoteSnapshotPayload extends RemoteSnapshotMeta {
  nonceB64: string;
  ciphertextB64: string;
}

export interface PutSnapshotBody {
  snapshotId: string;
  baseSnapshotId: string | null;
  kind: 'full' | 'delta';
  dataVersion: number;
  nonceB64: string;
  ciphertextB64: string;
  profileName?: string;
}

export type PutSnapshotResult =
  | {
      conflict: false;
      snapshot: RemoteSnapshotMeta;
      profile: RemoteProfileSummary;
    }
  | {
      conflict: true;
      currentHeadSnapshotId: string | null;
    };

export interface PublicShare {
  shareId: string;
  name: string;
  dataVersion: number;
  settings: Record<string, string>;
  createdAt: string;
}

export interface SseEvent {
  type: 'profile.updated' | 'device.approved' | string;
  data: Record<string, unknown>;
}

async function parseError(res: Response): Promise<ApiError> {
  let code = `http_${res.status}`;
  let message = `HTTP ${res.status}`;
  let currentHeadSnapshotId: string | null = null;
  try {
    const body = (await res.json()) as {
      error?: string;
      message?: string;
      currentHeadSnapshotId?: string | null;
    };
    if (body.error) code = body.error;
    if (body.message) message = body.message;
    else if (body.error) message = body.error;
    if (typeof body.currentHeadSnapshotId === 'string') {
      currentHeadSnapshotId = body.currentHeadSnapshotId;
    }
  } catch {
    // Response was not JSON
  }
  return new ApiError(res.status, code, message, currentHeadSnapshotId);
}

async function requestJson<T>(
  apiUrl: string,
  path: string,
  init: RequestInit = {},
  token?: string
): Promise<T> {
  const base = normalizeApiUrl(apiUrl);
  const headers = new Headers(init.headers ?? {});
  if (init.body !== undefined && !headers.has('Content-Type')) {
    headers.set('Content-Type', 'application/json');
  }
  if (token) {
    headers.set('Authorization', `Bearer ${token}`);
  }
  const res = await fetch(`${base}${path}`, { ...init, headers });
  if (!res.ok) {
    throw await parseError(res);
  }
  return (await res.json()) as T;
}

export async function requestLink(
  apiUrl: string,
  deviceName: string,
  x25519PubB64: string
): Promise<LinkRequestResult> {
  return requestJson<LinkRequestResult>(apiUrl, '/v1/link/request', {
    method: 'POST',
    body: JSON.stringify({ deviceName, x25519PubB64 })
  });
}

export async function pollLink(
  apiUrl: string,
  linkId: string,
  pollSecret: string
): Promise<LinkPollResult> {
  return requestJson<LinkPollResult>(apiUrl, `/v1/link/${encodeURIComponent(linkId)}`, {
    method: 'GET',
    headers: { 'X-Link-Secret': pollSecret }
  });
}

export async function refreshTokens(
  apiUrl: string,
  refreshToken: string
): Promise<RefreshTokensResult> {
  return requestJson<RefreshTokensResult>(apiUrl, '/v1/auth/refresh', {
    method: 'POST',
    body: JSON.stringify({ refreshToken })
  });
}

export async function withAutoRefresh<T>(
  apiUrl: string,
  tokens: SessionTokens,
  onRotated: (next: SessionTokens) => void,
  fn: (accessToken: string) => Promise<T>
): Promise<T> {
  try {
    return await fn(tokens.deviceToken);
  } catch (err) {
    if (err instanceof ApiError && err.status === 401 && tokens.refreshToken) {
      const next = await refreshTokens(apiUrl, tokens.refreshToken);
      onRotated(next);
      return await fn(next.deviceToken);
    }
    throw err;
  }
}

export async function listProfiles(
  apiUrl: string,
  token: string,
  ifNoneMatch?: string | null
): Promise<{ notModified: boolean; etag: string | null; profiles: RemoteProfileSummary[] }> {
  const base = normalizeApiUrl(apiUrl);
  const headers: Record<string, string> = {
    Authorization: `Bearer ${token}`
  };
  if (ifNoneMatch) {
    headers['If-None-Match'] = ifNoneMatch;
  }
  const res = await fetch(`${base}/v1/profiles`, { method: 'GET', headers });
  if (res.status === 304) {
    return { notModified: true, etag: res.headers.get('ETag') ?? ifNoneMatch ?? null, profiles: [] };
  }
  if (!res.ok) {
    throw await parseError(res);
  }
  const body = (await res.json()) as { profiles: RemoteProfileSummary[] };
  return {
    notModified: false,
    etag: res.headers.get('ETag'),
    profiles: body.profiles ?? []
  };
}

export async function listSnapshots(
  apiUrl: string,
  token: string,
  profileId: string
): Promise<RemoteSnapshotMeta[]> {
  const data = await requestJson<{ snapshots: RemoteSnapshotMeta[] }>(
    apiUrl,
    `/v1/profiles/${encodeURIComponent(profileId)}/snapshots`,
    { method: 'GET' },
    token
  );
  return data.snapshots ?? [];
}

export async function getSnapshot(
  apiUrl: string,
  token: string,
  profileId: string,
  snapshotId: string
): Promise<RemoteSnapshotPayload> {
  return requestJson<RemoteSnapshotPayload>(
    apiUrl,
    `/v1/profiles/${encodeURIComponent(profileId)}/snapshots/${encodeURIComponent(snapshotId)}`,
    { method: 'GET' },
    token
  );
}

export async function putSnapshot(
  apiUrl: string,
  token: string,
  profileId: string,
  body: PutSnapshotBody
): Promise<PutSnapshotResult> {
  const base = normalizeApiUrl(apiUrl);
  const res = await fetch(`${base}/v1/profiles/${encodeURIComponent(profileId)}/snapshots`, {
    method: 'PUT',
    headers: {
      'Content-Type': 'application/json',
      Authorization: `Bearer ${token}`
    },
    body: JSON.stringify(body)
  });

  if (res.status === 409) {
    const err = await parseError(res);
    if (err.code === 'conflict') {
      return { conflict: true, currentHeadSnapshotId: err.currentHeadSnapshotId };
    }
    throw err;
  }
  if (!res.ok) {
    throw await parseError(res);
  }
  const data = (await res.json()) as { snapshot: RemoteSnapshotMeta; profile: RemoteProfileSummary };
  return { conflict: false, snapshot: data.snapshot, profile: data.profile };
}

export async function listDevices(apiUrl: string, token: string): Promise<RemoteDevice[]> {
  const data = await requestJson<{ devices: RemoteDevice[] }>(apiUrl, '/v1/devices', { method: 'GET' }, token);
  return data.devices ?? [];
}

export async function approveDevice(
  apiUrl: string,
  token: string,
  deviceId: string,
  wrappedVaultKey: WrappedVaultKey
): Promise<void> {
  await requestJson<{ ok: boolean }>(
    apiUrl,
    `/v1/devices/${encodeURIComponent(deviceId)}/approve`,
    {
      method: 'POST',
      body: JSON.stringify({ wrappedVaultKey })
    },
    token
  );
}

export async function renameDevice(
  apiUrl: string,
  token: string,
  deviceId: string,
  deviceName: string
): Promise<void> {
  await requestJson<{ ok: boolean }>(
    apiUrl,
    `/v1/devices/${encodeURIComponent(deviceId)}`,
    {
      method: 'PATCH',
      body: JSON.stringify({ deviceName })
    },
    token
  );
}

export async function revokeDevice(apiUrl: string, token: string, deviceId: string): Promise<void> {
  await requestJson<{ ok: boolean }>(
    apiUrl,
    `/v1/devices/${encodeURIComponent(deviceId)}`,
    { method: 'DELETE' },
    token
  );
}

export async function createShare(
  apiUrl: string,
  token: string,
  body: { name: string; dataVersion: number; settings: Record<string, string> }
): Promise<{ shareId: string; url: string }> {
  return requestJson<{ shareId: string; url: string }>(
    apiUrl,
    '/v1/shares',
    {
      method: 'POST',
      body: JSON.stringify(body)
    },
    token
  );
}

export async function getShare(apiUrl: string, shareId: string): Promise<PublicShare> {
  return requestJson<PublicShare>(apiUrl, `/v1/shares/${encodeURIComponent(shareId)}`, { method: 'GET' });
}

export async function exportAccount(apiUrl: string, token: string): Promise<unknown> {
  return requestJson<unknown>(apiUrl, '/v1/export', { method: 'GET' }, token);
}

export async function deleteAccount(apiUrl: string, token: string): Promise<void> {
  await requestJson<{ ok: boolean }>(apiUrl, '/v1/account', { method: 'DELETE' }, token);
}

export async function subscribeEvents(
  apiUrl: string,
  token: string,
  onEvent: (event: SseEvent) => void,
  signal: AbortSignal,
  onStatus?: (connected: boolean) => void
): Promise<void> {
  const base = normalizeApiUrl(apiUrl);
  const res = await fetch(`${base}/v1/events`, {
    method: 'GET',
    headers: {
      Authorization: `Bearer ${token}`,
      Accept: 'text/event-stream'
    },
    signal
  });
  if (!res.ok) {
    throw await parseError(res);
  }
  if (!res.body) {
    throw new Error('Streaming SSE body unavailable in this browser');
  }
  onStatus?.(true);

  const reader = res.body.getReader();
  const decoder = new TextDecoder();
  let buffer = '';
  let eventType = 'message';
  let dataLines: string[] = [];

  try {
    while (!signal.aborted) {
      const { value, done } = await reader.read();
      if (done) break;
      buffer += decoder.decode(value, { stream: true });

      let newlineIdx: number;
      while ((newlineIdx = buffer.indexOf('\n')) !== -1) {
        const rawLine = buffer.slice(0, newlineIdx);
        buffer = buffer.slice(newlineIdx + 1);
        const line = rawLine.endsWith('\r') ? rawLine.slice(0, -1) : rawLine;

        if (line === '') {
          if (dataLines.length > 0) {
            const payload = dataLines.join('\n');
            try {
              const parsed = JSON.parse(payload) as Record<string, unknown>;
              onEvent({
                type: typeof parsed.type === 'string' ? parsed.type : eventType,
                data: parsed
              });
            } catch {
              // Ignore malformed SSE JSON payload
            }
          }
          eventType = 'message';
          dataLines = [];
        } else if (line.startsWith(':')) {
          // Heartbeat / comment
        } else if (line.startsWith('event:')) {
          eventType = line.slice(6).trim();
        } else if (line.startsWith('data:')) {
          dataLines.push(line.slice(5).trimStart());
        }
      }
    }
  } finally {
    onStatus?.(false);
    try {
      await reader.cancel();
    } catch {
      // Ignore cancel errors
    }
  }
}
