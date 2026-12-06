export type WrappedVaultKey = { ephemeralPubB64: string; nonceB64: string; ciphertextB64: string };
export type DeviceTrust = 'trusted' | 'pending';

export interface AccountRecord {
  uuid: string;
  username: string;
  /** sha256 hex of the recovery verifier (contract §4); null only for legacy rows. */
  recoveryVerifierHash: string | null;
  createdAt: string;
}

export interface DeviceRecord {
  id: string;
  accountUuid: string;
  deviceName: string;
  x25519PubB64: string;
  refreshTokenHash: string;
  trust: DeviceTrust;
  /** Vault key wrapped to this device by the approving device; null for first devices and recovery. */
  wrappedVaultKey: WrappedVaultKey | null;
  revoked: boolean;
  createdAt: string;
  lastSeenAt: string;
}

export interface DeviceLinkRecord {
  linkId: string;
  code: string;
  deviceName: string;
  x25519PubB64: string;
  pollSecretHash: string;
  status: 'pending' | 'approved' | 'consumed';
  accountUuid: string | null;
  wrappedVaultKey: WrappedVaultKey | null;
  expiresAt: string;
}

export interface ProfileRecord {
  accountUuid: string;
  profileId: string;
  profileName: string;
  headSnapshotId: string | null;
  etag: string;
  updatedAt: string;
}

export interface SnapshotMeta {
  snapshotId: string;
  accountUuid: string;
  profileId: string;
  baseSnapshotId: string | null;
  kind: 'full' | 'delta';
  dataVersion: number;
  byteSize: number;
  sourceDeviceId: string;
  createdAt: string;
}

export interface SnapshotWithCiphertext extends SnapshotMeta {
  nonceB64: string;
  ciphertext: Buffer;
}

export interface PublicShareRecord {
  shareId: string;
  accountUuid: string | null;
  name: string;
  dataVersion: number;
  settings: Record<string, string>;
  createdAt: string;
}

export interface PutSnapshotParams {
  accountUuid: string;
  profileId: string;
  profileName: string;
  snapshotId: string;
  baseSnapshotId: string | null;
  kind: 'full' | 'delta';
  dataVersion: number;
  nonceB64: string;
  ciphertext: Buffer;
  sourceDeviceId: string;
  maxSnapshotsPerProfile: number;
  /** Checked inside the write transaction so concurrent uploads can't overshoot it. */
  maxAccountBytes: number;
}

export type PutSnapshotResult =
  | { status: 'ok'; snapshot: SnapshotMeta; profile: ProfileRecord }
  | { status: 'conflict'; currentHeadSnapshotId: string | null }
  | { status: 'duplicate' }
  | { status: 'quota_exceeded' };

export interface StorageBackend {
  ping(): Promise<void>;

  getAccount(uuid: string): Promise<AccountRecord | null>;
  /** Creates the account only if absent. Returns created=false if it already existed (username is refreshed). */
  createAccountIfAbsent(uuid: string, username: string, recoveryVerifierHash: string | null): Promise<{ created: boolean }>;

  createDevice(device: DeviceRecord): Promise<void>;
  getDevice(deviceId: string): Promise<DeviceRecord | null>;
  findDeviceByRefreshHash(hash: string): Promise<DeviceRecord | null>;
  /** Atomically replaces the refresh hash if it still equals oldHash and the device isn't revoked. */
  rotateRefreshToken(deviceId: string, oldHash: string, newHash: string): Promise<boolean>;
  listDevices(accountUuid: string): Promise<DeviceRecord[]>;
  renameDevice(accountUuid: string, deviceId: string, deviceName: string): Promise<boolean>;
  revokeDevice(accountUuid: string, deviceId: string): Promise<boolean>;
  /** Pending → trusted. Returns false if the device isn't a pending, unrevoked device of this account. */
  trustDevice(accountUuid: string, deviceId: string, wrappedVaultKey: WrappedVaultKey | null): Promise<boolean>;
  touchDevice(deviceId: string): Promise<void>;

  /** Single-use challenge nonces (shared across replicas). */
  putNonce(nonce: string, expiresAt: Date): Promise<void>;
  consumeNonce(nonce: string): Promise<boolean>;

  createLinkRequest(link: DeviceLinkRecord): Promise<void>;
  getLinkByCode(code: string): Promise<DeviceLinkRecord | null>;
  approveLink(code: string, accountUuid: string, wrappedVaultKey: WrappedVaultKey): Promise<boolean>;
  /**
   * If the link exists, its poll secret matches and it is approved (and unexpired), marks it consumed
   * and returns it. Returns 'consumed' if it was already consumed, 'pending' if not yet approved, null otherwise.
   */
  consumeLink(linkId: string, pollSecretHash: string): Promise<DeviceLinkRecord | 'consumed' | 'pending' | null>;

  listProfiles(accountUuid: string): Promise<ProfileRecord[]>;
  getAccountUsageBytes(accountUuid: string): Promise<number>;
  putSnapshot(params: PutSnapshotParams): Promise<PutSnapshotResult>;
  listSnapshots(accountUuid: string, profileId: string): Promise<SnapshotMeta[]>;
  getSnapshot(accountUuid: string, profileId: string, snapshotId: string): Promise<SnapshotWithCiphertext | null>;

  createPublicShare(share: PublicShareRecord): Promise<void>;
  getPublicShare(shareId: string): Promise<PublicShareRecord | null>;

  exportAccountData(accountUuid: string): Promise<{
    account: AccountRecord | null;
    devices: DeviceRecord[];
    profiles: ProfileRecord[];
    snapshots: SnapshotWithCiphertext[];
  }>;
  deleteAccount(accountUuid: string): Promise<void>;
}
