import { browser } from '$app/environment';
import {
  decryptItem,
  encodeRecoveryKey,
  encryptItem,
  exportRawPublicKey,
  generateVaultKey,
  generateX25519KeyPair,
  keyFingerprint,
  KeyRegistry,
  toBase64,
  unwrapVaultKey,
  type KnownModsRegistryJson,
  type OptionsKeysRegistryJson,
  type SettingScope
} from '@qloud/shared';
import optionsKeysRaw from '../../../registry/options-keys.json';
import knownModsRaw from '../../../registry/known-mods.json';

export const keyRegistry = new KeyRegistry(optionsKeysRaw as unknown as OptionsKeysRegistryJson);
export const knownModsRegistry = knownModsRaw as unknown as KnownModsRegistryJson;

export interface WebSnapshot {
  snapshotId: string;
  createdAt: string;
  summary: string;
  settings: Record<string, string>;
}

export interface WebProfile {
  id: string;
  name: string;
  dataVersion: number;
  settings: Record<string, string>;
  scopeOverrides: Record<string, SettingScope>;
  modConfigsEnabled: boolean;
  goldenValues: Record<string, Record<string, string>>;
  snapshots: WebSnapshot[];
}

export interface WebDevice {
  id: string;
  deviceName: string;
  fingerprint: string;
  lastSeenAt: string;
}

export interface VaultState {
  mode: 'demo' | 'live';
  apiUrl: string;
  deviceToken: string | null;
  vaultKeyB64: string | null;
  recoveryKey: string | null;
  linkCode: string | null;
  linkId: string | null;
  linkFingerprint: string | null;
  profiles: WebProfile[];
  devices: WebDevice[];
  activeProfileId: string;
}

export function createDemoState(): VaultState {
  const defaultGolden: Record<string, Record<string, string>> = {};
  for (const [modId, mod] of Object.entries(knownModsRegistry.mods)) {
    if (mod.tier === 'golden' && mod.controls) {
      defaultGolden[modId] = {};
      for (const ctrl of mod.controls) {
        defaultGolden[modId][ctrl.keyPath] = ctrl.defaultValue ?? '';
      }
    }
  }

  return {
    mode: 'demo',
    apiUrl: 'https://qloud-api.q7sa.net',
    deviceToken: null,
    vaultKeyB64: null,
    recoveryKey: 'DEMO-MODE-NO-KEY-NEEDED',
    linkCode: null,
    linkId: null,
    linkFingerprint: null,
    activeProfileId: 'pvp',
    devices: [
      { id: 'dev_desktop', deviceName: 'Home Gaming PC (Windows 11)', fingerprint: '4F8A:19C2:D03E:7B11', lastSeenAt: '2026-12-06T20:40:00Z' },
      { id: 'dev_laptop', deviceName: 'Stream Laptop', fingerprint: '9A0C:44E1:882F:3D5A', lastSeenAt: '2026-12-06T18:15:00Z' }
    ],
    profiles: [
      {
        id: 'pvp',
        name: 'PvP Arena',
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
        goldenValues: defaultGolden,
        snapshots: [
          {
            snapshotId: 'snap_pvp_2',
            createdAt: '2026-12-06T20:30:00Z',
            summary: 'Muted music + raised FOV for duels',
            settings: { fov: '0.35', soundCategory_music: '0.0', toggleSprint: 'true', autoJump: 'false' }
          },
          {
            snapshotId: 'snap_pvp_1',
            createdAt: '2026-12-05T19:10:00Z',
            summary: 'Initial PvP baseline',
            settings: { fov: '0.15', soundCategory_music: '0.4', toggleSprint: 'true', autoJump: 'true' }
          }
        ]
      },
      {
        id: 'streaming',
        name: 'Streaming',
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
        goldenValues: defaultGolden,
        snapshots: [
          {
            snapshotId: 'snap_stream_1',
            createdAt: '2026-12-06T16:00:00Z',
            summary: 'Hidden server address + larger subtitles',
            settings: { hideServerAddress: 'true', showSubtitles: 'true', fov: '0.1' }
          }
        ]
      }
    ]
  };
}

let pendingLinkKp: CryptoKeyPair | null = null;

export async function startBrowserLink(apiUrl: string): Promise<{ code: string; linkId: string; fingerprint: string }> {
  pendingLinkKp = await generateX25519KeyPair();
  const rawPub = await exportRawPublicKey(pendingLinkKp.publicKey);
  const fingerprint = await keyFingerprint(rawPub);
  const res = await fetch(`${apiUrl.replace(/\/$/, '')}/v1/link/request`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({
      deviceName: browser ? navigator.userAgent.slice(0, 48) : 'Web Browser',
      x25519PubB64: toBase64(rawPub)
    })
  });
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  const body = (await res.json()) as { code: string; linkId: string };
  return { code: body.code, linkId: body.linkId, fingerprint };
}

export async function pollBrowserLink(apiUrl: string, linkId: string): Promise<{ approved: boolean; deviceToken?: string; vaultKeyB64?: string }> {
  const res = await fetch(`${apiUrl.replace(/\/$/, '')}/v1/link/${linkId}`);
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  const data = (await res.json()) as {
    status: string;
    deviceToken?: string;
    wrappedVaultKey?: { ephemeralPubB64: string; nonceB64: string; ciphertextB64: string };
  };
  if (data.status !== 'approved' || !data.wrappedVaultKey || !pendingLinkKp) {
    return { approved: false };
  }
  const vaultKey = await unwrapVaultKey(data.wrappedVaultKey, pendingLinkKp.privateKey);
  return { approved: true, deviceToken: data.deviceToken, vaultKeyB64: toBase64(vaultKey) };
}

export async function generateEncryptedBackupBundle(state: VaultState): Promise<string> {
  const key = generateVaultKey();
  const rec = await encodeRecoveryKey(key);
  const payloadBytes = new TextEncoder().encode(JSON.stringify(state.profiles));
  const encrypted = await encryptItem(key, 'export', 'qloud:export:v1', payloadBytes);
  // Sanity-check round-trip in browser before returning
  await decryptItem(key, 'export', 'qloud:export:v1', encrypted);
  return JSON.stringify({ format: 'qloud-encrypted-export-v1', recoveryKeyHint: rec.slice(0, 9), encrypted }, null, 2);
}
