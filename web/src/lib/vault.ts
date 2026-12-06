import { browser } from '$app/environment';
import {
  decodeRecoveryKey,
  decryptItem,
  encodeRecoveryKey,
  encryptItem,
  exportRawPublicKey,
  fromBase64,
  generateVaultKey,
  generateX25519KeyPair,
  importVaultKey,
  keyFingerprint,
  KeyRegistry,
  newSnapshotId,
  parseOptions,
  snapshotAad,
  threeWayMerge,
  toBase64,
  unwrapVaultKey,
  wrapVaultKey,
  type KnownModsRegistryJson,
  type OptionsKeysRegistryJson,
  type SettingScope
} from '@qloud/shared';
import optionsKeysRaw from '../../../registry/options-keys.json';
import knownModsRaw from '../../../registry/known-mods.json';
import { clearVaultCryptoKey, loadVaultCryptoKey, saveVaultCryptoKey } from './keyStore';
import {
  approveDevice,
  createShare,
  deleteAccount,
  exportAccount,
  getSnapshot,
  listDevices,
  listProfiles,
  listSnapshots,
  normalizeApiUrl,
  pollLink,
  putSnapshot,
  renameDevice,
  requestLink,
  revokeDevice,
  withAutoRefresh,
  type RemoteDevice,
  type RemoteProfileSummary,
  type RemoteSnapshotMeta,
  type SessionTokens
} from './api';

export const DEFAULT_API_URL = 'https://qloud-api.q7sa.net';
const SESSION_STORAGE_KEY = 'qloud_live_session_v1';

export const keyRegistry = new KeyRegistry(optionsKeysRaw as unknown as OptionsKeysRegistryJson);
export const knownModsRegistry = knownModsRaw as unknown as KnownModsRegistryJson;

export interface WebSnapshot {
  snapshotId: string;
  baseSnapshotId: string | null;
  createdAt: string;
  summary: string;
  kind?: 'full' | 'delta';
  dataVersion: number;
  byteSize?: number;
  sourceDeviceId?: string;
  settings: Record<string, string>;
  scopeOverrides?: Record<string, SettingScope>;
  modConfigs?: Record<string, string>;
  modVersions?: Record<string, string>;
  decrypted: boolean;
}

export interface WebProfile {
  id: string;
  name: string;
  headSnapshotId: string | null;
  updatedAt?: string;
  dataVersion: number;
  settings: Record<string, string>;
  scopeOverrides: Record<string, SettingScope>;
  modConfigsEnabled: boolean;
  modConfigs: Record<string, string>;
  modVersions: Record<string, string>;
  goldenValues: Record<string, Record<string, string>>;
  snapshots: WebSnapshot[];
}

export interface WebDevice {
  id: string;
  deviceName: string;
  fingerprint: string;
  trust: 'trusted' | 'pending';
  x25519PubB64?: string;
  createdAt?: string;
  lastSeenAt: string;
}

export interface VaultState {
  mode: 'demo' | 'live';
  apiUrl: string;
  deviceId: string | null;
  deviceToken: string | null;
  refreshToken: string | null;
  vaultUnlocked: boolean;
  recoveryKey: string | null;
  linkCode: string | null;
  linkId: string | null;
  linkPollSecret: string | null;
  linkExpiresAt: string | null;
  linkFingerprint: string | null;
  profilesEtag: string | null;
  profiles: WebProfile[];
  devices: WebDevice[];
  activeProfileId: string;
  syncing: boolean;
  lastSyncError: string | null;
  sseConnected: boolean;
}

interface PersistedSession {
  apiUrl: string;
  deviceId: string;
  deviceToken: string;
  refreshToken: string;
}

function defaultGoldenMap(): Record<string, Record<string, string>> {
  const out: Record<string, Record<string, string>> = {};
  for (const [modId, mod] of Object.entries(knownModsRegistry.mods)) {
    if (mod.tier === 'golden' && mod.controls) {
      out[modId] = {};
      for (const ctrl of mod.controls) {
        out[modId][ctrl.keyPath] = ctrl.defaultValue ?? '';
      }
    }
  }
  return out;
}

function readNestedJsonValue(obj: Record<string, unknown>, keyPath: string): unknown {
  const parts = keyPath.split('.');
  let curr: unknown = obj;
  for (const part of parts) {
    if (curr === null || typeof curr !== 'object' || Array.isArray(curr)) {
      return undefined;
    }
    curr = (curr as Record<string, unknown>)[part];
  }
  return curr;
}

function writeNestedJsonValue(obj: Record<string, unknown>, keyPath: string, value: unknown): void {
  const parts = keyPath.split('.');
  let curr: Record<string, unknown> = obj;
  for (let i = 0; i < parts.length - 1; i++) {
    const part = parts[i];
    const next = curr[part];
    if (next === null || typeof next !== 'object' || Array.isArray(next)) {
      curr[part] = {};
    }
    curr = curr[part] as Record<string, unknown>;
  }
  curr[parts[parts.length - 1]] = value;
}

export function extractGoldenValues(modConfigs: Record<string, string>): Record<string, Record<string, string>> {
  const result = defaultGoldenMap();
  for (const [modId, mod] of Object.entries(knownModsRegistry.mods)) {
    if (mod.tier !== 'golden' || !mod.controls || !mod.configPath) continue;
    const rawJson = modConfigs[mod.configPath];
    if (!rawJson) continue;
    try {
      const parsed = JSON.parse(rawJson) as Record<string, unknown>;
      for (const ctrl of mod.controls) {
        const val = readNestedJsonValue(parsed, ctrl.keyPath);
        if (val !== undefined && val !== null) {
          result[modId][ctrl.keyPath] = String(val);
        }
      }
    } catch {
      // Ignore malformed mod config JSON and keep defaults
    }
  }
  return result;
}

function applyGoldenValuesToModConfigs(
  existingModConfigs: Record<string, string>,
  goldenValues: Record<string, Record<string, string>>
): Record<string, string> {
  const updated = { ...existingModConfigs };
  for (const [modId, mod] of Object.entries(knownModsRegistry.mods)) {
    if (mod.tier !== 'golden' || !mod.controls || !mod.configPath) continue;
    const values = goldenValues[modId];
    if (!values) continue;

    const existingRaw = updated[mod.configPath];
    const hasChangedControl = mod.controls.some((c) => values[c.keyPath] !== undefined && values[c.keyPath] !== (c.defaultValue ?? ''));
    if (!existingRaw && !hasChangedControl) continue;

    let parsed: Record<string, unknown> = {};
    if (existingRaw) {
      try {
        parsed = JSON.parse(existingRaw) as Record<string, unknown>;
      } catch {
        parsed = {};
      }
    }
    for (const ctrl of mod.controls) {
      const rawVal = values[ctrl.keyPath];
      if (rawVal === undefined || rawVal === '') continue;
      let typedVal: unknown = rawVal;
      if (ctrl.type === 'toggle') {
        typedVal = rawVal === 'true';
      } else if (ctrl.type === 'slider' || ctrl.type === 'number') {
        const n = Number(rawVal);
        if (!Number.isNaN(n)) typedVal = n;
      }
      writeNestedJsonValue(parsed, ctrl.keyPath, typedVal);
    }
    updated[mod.configPath] = JSON.stringify(parsed, null, 2);
  }
  return updated;
}

function restorePersistedSession(): PersistedSession | null {
  if (!browser) return null;
  try {
    const raw = window.sessionStorage.getItem(SESSION_STORAGE_KEY);
    if (!raw) return null;
    const parsed = JSON.parse(raw) as Partial<PersistedSession>;
    if (
      typeof parsed.apiUrl === 'string' &&
      typeof parsed.deviceId === 'string' &&
      typeof parsed.deviceToken === 'string' &&
      typeof parsed.refreshToken === 'string'
    ) {
      return parsed as PersistedSession;
    }
  } catch {
    // Ignore storage read errors
  }
  return null;
}

export function persistLiveSession(state: VaultState): void {
  if (!browser) return;
  if (
    state.mode !== 'live' ||
    !state.deviceId ||
    !state.deviceToken ||
    !state.refreshToken ||
    !state.vaultUnlocked
  ) {
    return;
  }
  const payload: PersistedSession = {
    apiUrl: normalizeApiUrl(state.apiUrl) || DEFAULT_API_URL,
    deviceId: state.deviceId,
    deviceToken: state.deviceToken,
    refreshToken: state.refreshToken
  };
  try {
    window.sessionStorage.setItem(SESSION_STORAGE_KEY, JSON.stringify(payload));
  } catch {
    // Ignore quota/privacy-mode errors
  }
}

export function clearLiveSession(): void {
  if (!browser) return;
  try {
    window.sessionStorage.removeItem(SESSION_STORAGE_KEY);
  } catch {
    // Ignore storage errors
  }
}

export function createInitialState(): VaultState {
  const restored = restorePersistedSession();
  return {
    mode: 'live',
    apiUrl: restored?.apiUrl ?? DEFAULT_API_URL,
    deviceId: restored?.deviceId ?? null,
    deviceToken: restored?.deviceToken ?? null,
    refreshToken: restored?.refreshToken ?? null,
    vaultUnlocked: false,
    recoveryKey: null,
    linkCode: null,
    linkId: null,
    linkPollSecret: null,
    linkExpiresAt: null,
    linkFingerprint: null,
    profilesEtag: null,
    profiles: [],
    devices: [],
    activeProfileId: '',
    syncing: false,
    lastSyncError: null,
    sseConnected: false
  };
}

export function createDemoState(): VaultState {
  const defaultGolden = defaultGoldenMap();

  return {
    mode: 'demo',
    apiUrl: DEFAULT_API_URL,
    deviceId: 'dev_desktop',
    deviceToken: null,
    refreshToken: null,
    vaultUnlocked: false,
    recoveryKey: 'DEMO-MODE-NO-KEY-NEEDED',
    linkCode: null,
    linkId: null,
    linkPollSecret: null,
    linkExpiresAt: null,
    linkFingerprint: null,
    profilesEtag: null,
    activeProfileId: 'pvp',
    syncing: false,
    lastSyncError: null,
    sseConnected: false,
    devices: [
      {
        id: 'dev_desktop',
        deviceName: 'Home Gaming PC (Windows 11)',
        fingerprint: '4F8A:19C2:D03E:7B11',
        trust: 'trusted',
        lastSeenAt: '2026-12-06T20:40:00Z'
      },
      {
        id: 'dev_laptop',
        deviceName: 'Stream Laptop',
        fingerprint: '9A0C:44E1:882F:3D5A',
        trust: 'trusted',
        lastSeenAt: '2026-12-06T18:15:00Z'
      }
    ],
    profiles: [
      {
        id: 'pvp',
        name: 'PvP Arena',
        headSnapshotId: 'snap_demo_pvp_2',
        dataVersion: 4850,
        settings: {
          fov: '0.35',
          mouseSensitivity: '0.42',
          autoJump: 'false',
          toggleSprint: 'true',
          showSubtitles: 'false',
          guiScale: '3',
          'key_key.sprint': 'key.keyboard.r',
          soundCategory_master: '0.85',
          soundCategory_music: '0.0',
          renderDistance: '12'
        },
        scopeOverrides: {},
        modConfigsEnabled: true,
        modConfigs: {},
        modVersions: {},
        goldenValues: defaultGolden,
        snapshots: [
          {
            snapshotId: 'snap_demo_pvp_2',
            baseSnapshotId: 'snap_demo_pvp_1',
            createdAt: '2026-12-06T20:30:00Z',
            summary: 'Muted music + raised FOV for duels',
            dataVersion: 4850,
            settings: { fov: '0.35', soundCategory_music: '0.0', toggleSprint: 'true', autoJump: 'false' },
            decrypted: true
          },
          {
            snapshotId: 'snap_demo_pvp_1',
            baseSnapshotId: null,
            createdAt: '2026-12-05T19:10:00Z',
            summary: 'Initial PvP baseline',
            dataVersion: 4850,
            settings: { fov: '0.15', soundCategory_music: '0.4', toggleSprint: 'true', autoJump: 'true' },
            decrypted: true
          }
        ]
      },
      {
        id: 'streaming',
        name: 'Streaming',
        headSnapshotId: 'snap_demo_stream_1',
        dataVersion: 4850,
        settings: {
          fov: '0.1',
          mouseSensitivity: '0.5',
          autoJump: 'false',
          toggleSprint: 'true',
          showSubtitles: 'true',
          guiScale: '2',
          hideServerAddress: 'true',
          soundCategory_master: '0.7',
          soundCategory_music: '0.2'
        },
        scopeOverrides: { guiScale: 'per_device' },
        modConfigsEnabled: true,
        modConfigs: {},
        modVersions: {},
        goldenValues: defaultGoldenMap(),
        snapshots: [
          {
            snapshotId: 'snap_demo_stream_1',
            baseSnapshotId: null,
            createdAt: '2026-12-06T16:00:00Z',
            summary: 'Hidden server address + larger subtitles',
            dataVersion: 4850,
            settings: { hideServerAddress: 'true', showSubtitles: 'true', fov: '0.1' },
            decrypted: true
          }
        ]
      }
    ]
  };
}

let pendingLinkKp: CryptoKeyPair | null = null;
let activeVaultKey: CryptoKey | null = null;

export async function restoreVaultKeyFromIndexedDb(): Promise<boolean> {
  const loaded = await loadVaultCryptoKey();
  activeVaultKey = loaded;
  return Boolean(loaded);
}

export async function lockBrowserVault(): Promise<void> {
  activeVaultKey = null;
  pendingLinkKp = null;
  clearLiveSession();
  await clearVaultCryptoKey();
}

function browserLabel(): string {
  if (!browser) return 'Web Browser';
  const ua = navigator.userAgent;
  if (ua.includes('Edg/')) return 'Microsoft Edge (Web)';
  if (ua.includes('Firefox/')) return 'Mozilla Firefox (Web)';
  if (ua.includes('Chrome/')) return 'Chromium Browser (Web)';
  if (ua.includes('Safari/')) return 'Safari Browser (Web)';
  return 'Web Dashboard';
}

export async function startBrowserLink(apiUrl: string): Promise<{
  code: string;
  linkId: string;
  pollSecret: string;
  expiresAt: string;
  fingerprint: string;
}> {
  pendingLinkKp = await generateX25519KeyPair();
  const rawPub = await exportRawPublicKey(pendingLinkKp.publicKey);
  const fingerprint = await keyFingerprint(rawPub);
  const res = await requestLink(apiUrl, browserLabel(), toBase64(rawPub));
  return { ...res, fingerprint };
}

export async function pollBrowserLink(
  apiUrl: string,
  linkId: string,
  pollSecret: string
): Promise<{
  approved: boolean;
  deviceId?: string;
  deviceToken?: string;
  refreshToken?: string;
}> {
  const data = await pollLink(apiUrl, linkId, pollSecret);
  if (data.status !== 'approved' || !data.wrappedVaultKey || !pendingLinkKp) {
    return { approved: false };
  }
  const rawVaultKey = await unwrapVaultKey(data.wrappedVaultKey, pendingLinkKp.privateKey);
  try {
    const cryptoKey = await importVaultKey(rawVaultKey);
    await saveVaultCryptoKey(cryptoKey);
    activeVaultKey = cryptoKey;
  } finally {
    rawVaultKey.fill(0);
    pendingLinkKp = null;
  }
  return {
    approved: true,
    deviceId: data.deviceId,
    deviceToken: data.deviceToken,
    refreshToken: data.refreshToken
  };
}

interface DecryptedSnapshotBody {
  name?: string;
  dataVersion: number;
  settings: Record<string, string>;
  scopeOverrides: Record<string, SettingScope>;
  modConfigs: Record<string, string>;
  modVersions: Record<string, string>;
}

const VALID_SCOPES = new Set<SettingScope>(['global', 'per_device', 'per_version', 'never_sync']);

async function decryptSnapshotRemote(
  apiUrl: string,
  tokens: SessionTokens,
  onRotated: (next: SessionTokens) => void,
  vaultKey: CryptoKey,
  profileId: string,
  snapshotId: string
): Promise<{ snap: WebSnapshot; body: DecryptedSnapshotBody }> {
  const payload = await withAutoRefresh(apiUrl, tokens, onRotated, (tok) =>
    getSnapshot(apiUrl, tok, profileId, snapshotId)
  );
  const aad = snapshotAad({
    profileId,
    snapshotId: payload.snapshotId,
    baseSnapshotId: payload.baseSnapshotId,
    dataVersion: payload.dataVersion
  });
  const plainBytes = await decryptItem(vaultKey, `profile:${profileId}`, aad, {
    nonceB64: payload.nonceB64,
    ciphertextB64: payload.ciphertextB64
  });
  const parsed = JSON.parse(new TextDecoder().decode(plainBytes)) as {
    name?: string;
    dataVersion?: number;
    settings?: Record<string, unknown>;
    scopeOverrides?: Record<string, unknown>;
    modConfigs?: Record<string, unknown>;
    modVersions?: Record<string, unknown>;
  };

  const validatedSettings: Record<string, string> = {};
  for (const [k, rawV] of Object.entries(parsed.settings ?? {})) {
    const v = String(rawV);
    if (keyRegistry.validate(k, v).valid) {
      validatedSettings[k] = v;
    }
  }

  const scopeOverrides: Record<string, SettingScope> = {};
  for (const [k, rawScope] of Object.entries(parsed.scopeOverrides ?? {})) {
    if (typeof rawScope === 'string' && VALID_SCOPES.has(rawScope as SettingScope)) {
      scopeOverrides[k] = rawScope as SettingScope;
    }
  }

  const modConfigs: Record<string, string> = {};
  for (const [k, v] of Object.entries(parsed.modConfigs ?? {})) {
    modConfigs[k] = String(v);
  }

  const modVersions: Record<string, string> = {};
  for (const [k, v] of Object.entries(parsed.modVersions ?? {})) {
    modVersions[k] = String(v);
  }

  const dataVersion = typeof parsed.dataVersion === 'number' ? parsed.dataVersion : payload.dataVersion;
  const body: DecryptedSnapshotBody = {
    name: parsed.name,
    dataVersion,
    settings: validatedSettings,
    scopeOverrides,
    modConfigs,
    modVersions
  };

  return {
    snap: {
      snapshotId: payload.snapshotId,
      baseSnapshotId: payload.baseSnapshotId,
      createdAt: payload.createdAt,
      summary: `${payload.kind === 'delta' ? 'Delta' : 'Full'} snapshot (${Object.keys(validatedSettings).length} keys)`,
      kind: payload.kind,
      dataVersion,
      byteSize: payload.byteSize,
      sourceDeviceId: payload.sourceDeviceId,
      settings: validatedSettings,
      scopeOverrides,
      modConfigs,
      modVersions,
      decrypted: true
    },
    body
  };
}

function getTokensOrThrow(state: VaultState): SessionTokens {
  if (!state.deviceToken || !state.refreshToken) {
    throw new Error('Browser session is not linked');
  }
  return { deviceToken: state.deviceToken, refreshToken: state.refreshToken };
}

function getVaultKeyOrThrow(state: VaultState): CryptoKey {
  if (!state.vaultUnlocked || !activeVaultKey) {
    throw new Error('Vault key is unavailable in this session');
  }
  return activeVaultKey;
}

async function mapRemoteDevices(devices: RemoteDevice[]): Promise<WebDevice[]> {
  return Promise.all(
    devices.map(async (d) => ({
      id: d.id,
      deviceName: d.deviceName,
      fingerprint: await keyFingerprint(fromBase64(d.x25519PubB64)),
      trust: d.trust,
      x25519PubB64: d.x25519PubB64,
      createdAt: d.createdAt,
      lastSeenAt: d.lastSeenAt
    }))
  );
}

function metaToUndecryptedSnapshot(meta: RemoteSnapshotMeta): WebSnapshot {
  return {
    snapshotId: meta.snapshotId,
    baseSnapshotId: meta.baseSnapshotId,
    createdAt: meta.createdAt,
    summary: `${meta.kind === 'delta' ? 'Delta' : 'Full'} snapshot (${Math.max(1, Math.round(meta.byteSize / 1024))} KB encrypted)`,
    kind: meta.kind,
    dataVersion: meta.dataVersion,
    byteSize: meta.byteSize,
    sourceDeviceId: meta.sourceDeviceId,
    settings: {},
    decrypted: false
  };
}

export async function syncFromCloud(
  state: VaultState,
  onRotated: (next: SessionTokens) => void,
  force = false
): Promise<{
  notModified: boolean;
  etag: string | null;
  profiles: WebProfile[];
  devices: WebDevice[];
}> {
  let tokens = getTokensOrThrow(state);
  const trackTokens = (next: SessionTokens) => {
    tokens = next;
    onRotated(next);
  };
  const vaultKey = getVaultKeyOrThrow(state);

  const [profilesRes, rawDevices] = await Promise.all([
    withAutoRefresh(state.apiUrl, tokens, trackTokens, (tok) =>
      listProfiles(state.apiUrl, tok, force ? null : state.profilesEtag)
    ),
    withAutoRefresh(state.apiUrl, tokens, trackTokens, (tok) => listDevices(state.apiUrl, tok))
  ]);

  const devices = await mapRemoteDevices(rawDevices);

  if (profilesRes.notModified && state.profiles.length > 0) {
    return {
      notModified: true,
      etag: profilesRes.etag,
      profiles: state.profiles,
      devices
    };
  }

  const existingById = new Map(state.profiles.map((p) => [p.id, p]));
  const profiles: WebProfile[] = [];

  for (const remote of profilesRes.profiles) {
    const existing = existingById.get(remote.profileId);
    const cachedSnaps = new Map((existing?.snapshots ?? []).map((s) => [s.snapshotId, s]));
    const metas = await withAutoRefresh(state.apiUrl, tokens, trackTokens, (tok) =>
      listSnapshots(state.apiUrl, tok, remote.profileId)
    );

    const snapshots: WebSnapshot[] = metas.map((meta) => {
      const cached = cachedSnaps.get(meta.snapshotId);
      if (cached?.decrypted) {
        return { ...metaToUndecryptedSnapshot(meta), ...cached, decrypted: true };
      }
      return metaToUndecryptedSnapshot(meta);
    });

    let profileName = remote.profileName;
    let dataVersion = existing?.dataVersion ?? 4850;
    let settings = existing?.settings ?? {};
    let scopeOverrides = existing?.scopeOverrides ?? {};
    let modConfigs = existing?.modConfigs ?? {};
    let modVersions = existing?.modVersions ?? {};

    if (remote.headSnapshotId) {
      const headIdx = snapshots.findIndex((s) => s.snapshotId === remote.headSnapshotId);
      const cachedHead = headIdx >= 0 ? snapshots[headIdx] : undefined;
      if (cachedHead?.decrypted) {
        settings = cachedHead.settings;
        scopeOverrides = cachedHead.scopeOverrides ?? scopeOverrides;
        modConfigs = cachedHead.modConfigs ?? modConfigs;
        modVersions = cachedHead.modVersions ?? modVersions;
        dataVersion = cachedHead.dataVersion;
      } else {
        const { snap, body } = await decryptSnapshotRemote(
          state.apiUrl,
          tokens,
          trackTokens,
          vaultKey,
          remote.profileId,
          remote.headSnapshotId
        );
        if (body.name && body.name.trim()) profileName = body.name;
        dataVersion = body.dataVersion;
        settings = body.settings;
        scopeOverrides = body.scopeOverrides;
        modConfigs = body.modConfigs;
        modVersions = body.modVersions;
        if (headIdx >= 0) {
          snapshots[headIdx] = snap;
        } else {
          snapshots.unshift(snap);
        }
      }
    }

    profiles.push({
      id: remote.profileId,
      name: profileName,
      headSnapshotId: remote.headSnapshotId,
      updatedAt: remote.updatedAt,
      dataVersion,
      settings,
      scopeOverrides,
      modConfigsEnabled: true,
      modConfigs,
      modVersions,
      goldenValues: extractGoldenValues(modConfigs),
      snapshots
    });
  }

  return {
    notModified: false,
    etag: profilesRes.etag,
    profiles,
    devices
  };
}

export async function ensureSnapshotDecrypted(
  state: VaultState,
  profile: WebProfile,
  snapshotId: string,
  onRotated: (next: SessionTokens) => void
): Promise<WebSnapshot> {
  const existing = profile.snapshots.find((s) => s.snapshotId === snapshotId);
  if (existing?.decrypted) return existing;

  const tokens = getTokensOrThrow(state);
  const vaultKey = getVaultKeyOrThrow(state);
  const { snap } = await decryptSnapshotRemote(state.apiUrl, tokens, onRotated, vaultKey, profile.id, snapshotId);
  return snap;
}

function mapToOptionsDoc(settings: Record<string, string>) {
  const entries = Object.entries(settings);
  if (entries.length === 0) return parseOptions('');
  return parseOptions(entries.map(([k, v]) => `${k}:${v}`).join('\n') + '\n');
}

export async function pushProfileLive(
  state: VaultState,
  profile: WebProfile,
  onRotated: (next: SessionTokens) => void
): Promise<{
  snapshot: WebSnapshot;
  profileSummary: RemoteProfileSummary;
  mergedSettings: Record<string, string>;
  conflictsMerged: number;
}> {
  let tokens = getTokensOrThrow(state);
  const trackTokens = (next: SessionTokens) => {
    tokens = next;
    onRotated(next);
  };
  const vaultKey = getVaultKeyOrThrow(state);

  let baseId: string | null = profile.headSnapshotId;
  let currentSettings = { ...profile.settings };
  let currentModConfigs = applyGoldenValuesToModConfigs(profile.modConfigs, profile.goldenValues);
  let currentModVersions = { ...profile.modVersions };
  let currentScopeOverrides = { ...profile.scopeOverrides };
  let dataVersion = profile.dataVersion;
  let conflictsMerged = 0;

  for (let attempt = 0; attempt < 2; attempt++) {
    const snapshotId = newSnapshotId();
    const plaintextObj = {
      id: profile.id,
      name: profile.name,
      dataVersion,
      settings: currentSettings,
      scopeOverrides: currentScopeOverrides,
      modConfigs: profile.modConfigsEnabled ? currentModConfigs : {},
      modVersions: currentModVersions
    };
    const plaintextBytes = new TextEncoder().encode(JSON.stringify(plaintextObj));
    const aad = snapshotAad({
      profileId: profile.id,
      snapshotId,
      baseSnapshotId: baseId,
      dataVersion
    });
    const enc = await encryptItem(vaultKey, `profile:${profile.id}`, aad, plaintextBytes);

    const result = await withAutoRefresh(state.apiUrl, tokens, trackTokens, (tok) =>
      putSnapshot(state.apiUrl, tok, profile.id, {
        snapshotId,
        baseSnapshotId: baseId,
        kind: 'full',
        dataVersion,
        nonceB64: enc.nonceB64,
        ciphertextB64: enc.ciphertextB64,
        profileName: profile.name
      })
    );

    if (!result.conflict) {
      return {
        snapshot: {
          snapshotId: result.snapshot.snapshotId,
          baseSnapshotId: result.snapshot.baseSnapshotId,
          createdAt: result.snapshot.createdAt,
          summary: `Pushed from Web (${Object.keys(currentSettings).length} keys)`,
          kind: result.snapshot.kind,
          dataVersion: result.snapshot.dataVersion,
          byteSize: result.snapshot.byteSize,
          sourceDeviceId: result.snapshot.sourceDeviceId,
          settings: currentSettings,
          scopeOverrides: currentScopeOverrides,
          modConfigs: currentModConfigs,
          modVersions: currentModVersions,
          decrypted: true
        },
        profileSummary: result.profile,
        mergedSettings: currentSettings,
        conflictsMerged
      };
    }

    if (!result.currentHeadSnapshotId || attempt === 1) {
      throw new Error('Could not resolve snapshot conflict with remote head');
    }

    const baseSnap = baseId ? profile.snapshots.find((s) => s.snapshotId === baseId && s.decrypted) : undefined;
    const remote = await decryptSnapshotRemote(
      state.apiUrl,
      tokens,
      trackTokens,
      vaultKey,
      profile.id,
      result.currentHeadSnapshotId
    );
    const merge = threeWayMerge(
      mapToOptionsDoc(baseSnap?.settings ?? {}),
      mapToOptionsDoc(currentSettings),
      mapToOptionsDoc(remote.body.settings),
      keyRegistry,
      ['global', 'per_device', 'per_version'],
      currentScopeOverrides
    );
    conflictsMerged = merge.conflicts.length;
    currentSettings = { ...merge.mergedDocument.valuesByKey };
    currentModConfigs = { ...remote.body.modConfigs, ...currentModConfigs };
    currentModVersions = { ...remote.body.modVersions, ...currentModVersions };
    currentScopeOverrides = { ...remote.body.scopeOverrides, ...currentScopeOverrides };
    dataVersion = Math.max(dataVersion, remote.body.dataVersion);
    baseId = result.currentHeadSnapshotId;
  }

  throw new Error('Exhausted snapshot conflict retries');
}

export async function approvePendingDeviceLive(
  state: VaultState,
  device: WebDevice,
  recoveryKey: string,
  onRotated: (next: SessionTokens) => void
): Promise<void> {
  if (!device.x25519PubB64) {
    throw new Error('Device is missing its X25519 public key');
  }
  const tokens = getTokensOrThrow(state);
  const rawVaultKey = await decodeRecoveryKey(recoveryKey);
  try {
    const wrapped = await wrapVaultKey(rawVaultKey, fromBase64(device.x25519PubB64));
    await withAutoRefresh(state.apiUrl, tokens, onRotated, (tok) =>
      approveDevice(state.apiUrl, tok, device.id, wrapped)
    );
  } finally {
    rawVaultKey.fill(0);
  }
}

export async function renameDeviceLive(
  state: VaultState,
  deviceId: string,
  newName: string,
  onRotated: (next: SessionTokens) => void
): Promise<void> {
  const tokens = getTokensOrThrow(state);
  await withAutoRefresh(state.apiUrl, tokens, onRotated, (tok) =>
    renameDevice(state.apiUrl, tok, deviceId, newName)
  );
}

export async function revokeDeviceLive(
  state: VaultState,
  deviceId: string,
  onRotated: (next: SessionTokens) => void
): Promise<void> {
  const tokens = getTokensOrThrow(state);
  await withAutoRefresh(state.apiUrl, tokens, onRotated, (tok) =>
    revokeDevice(state.apiUrl, tok, deviceId)
  );
}

export function extractPortableShareSettings(profile: WebProfile): Record<string, string> {
  const portable: Record<string, string> = {};
  for (const [k, v] of Object.entries(profile.settings)) {
    if (keyRegistry.effectiveScope(k) === 'global' && keyRegistry.validate(k, v).valid) {
      portable[k] = v;
    }
  }
  return portable;
}

export async function createPublicShareLive(
  state: VaultState,
  profile: WebProfile,
  shareName: string,
  onRotated: (next: SessionTokens) => void
): Promise<{ shareId: string; apiShareUrl: string }> {
  const tokens = getTokensOrThrow(state);
  const portable = extractPortableShareSettings(profile);
  const res = await withAutoRefresh(state.apiUrl, tokens, onRotated, (tok) =>
    createShare(state.apiUrl, tok, {
      name: shareName.trim() || profile.name,
      dataVersion: profile.dataVersion,
      settings: portable
    })
  );
  return { shareId: res.shareId, apiShareUrl: res.url };
}

export async function exportServerDataLive(
  state: VaultState,
  onRotated: (next: SessionTokens) => void
): Promise<string> {
  const tokens = getTokensOrThrow(state);
  const data = await withAutoRefresh(state.apiUrl, tokens, onRotated, (tok) =>
    exportAccount(state.apiUrl, tok)
  );
  return JSON.stringify(data, null, 2);
}

export async function deleteAccountLive(
  state: VaultState,
  onRotated: (next: SessionTokens) => void
): Promise<void> {
  const tokens = getTokensOrThrow(state);
  await withAutoRefresh(state.apiUrl, tokens, onRotated, (tok) => deleteAccount(state.apiUrl, tok));
}

export async function generateEncryptedBackupBundle(vaultState: VaultState): Promise<string> {
  const usesExisting = vaultState.vaultUnlocked && activeVaultKey !== null;
  const ephemeralRaw = usesExisting ? null : generateVaultKey();
  const key = usesExisting ? activeVaultKey! : ephemeralRaw!;
  const rec = ephemeralRaw ? await encodeRecoveryKey(ephemeralRaw) : null;
  const payloadBytes = new TextEncoder().encode(JSON.stringify(vaultState.profiles));
  const encrypted = await encryptItem(key, 'export', 'qloud:export:v1', payloadBytes);
  // Sanity-check round-trip in browser before returning
  await decryptItem(key, 'export', 'qloud:export:v1', encrypted);
  return JSON.stringify(
    {
      format: 'qloud-encrypted-export-v1',
      usesAccountVaultKey: usesExisting,
      recoveryKeyHint: usesExisting ? 'existing-vault-key' : rec!.slice(0, 9),
      encrypted
    },
    null,
    2
  );
}
