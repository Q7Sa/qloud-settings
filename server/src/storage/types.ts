export interface AccountRecord {
  uuid: string;
  username: string;
  createdAt: string;
}

export interface DeviceRecord {
  id: string;
  accountUuid: string;
  deviceName: string;
  x25519PubB64: string;
  refreshTokenHash: string;
  revoked: boolean;
  createdAt: string;
  lastSeenAt: string;
}

export interface DeviceLinkRecord {
  linkId: string;
  code: string;
  deviceName: string;
  x25519PubB64: string;
  status: 'pending' | 'approved';
  accountUuid: string | null;
  wrappedVaultKey: { ephemeralPubB64: string; nonceB64: string; ciphertextB64: string } | null;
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

export interface SnapshotRecord {
  snapshotId: string;
  accountUuid: string;
  profileId: string;
  baseSnapshotId: string | null;
  kind: 'full' | 'delta';
  nonceB64: string;
  aad: string;
  contentHash: string;
  byteSize: number;
  createdAt: string;
}

export interface PublicShareRecord {
  shareId: string;
  accountUuid: string | null;
  name: string;
  dataVersion: number;
  settings: Record<string, string>;
  createdAt: string;
}

export interface StorageBackend {
  ping(): Promise<void>;
  upsertAccount(uuid: string, username: string): Promise<AccountRecord>;
  createDevice(device: DeviceRecord): Promise<void>;
  getDevice(deviceId: string): Promise<DeviceRecord | null>;
  findDeviceByRefreshHash(hash: string): Promise<DeviceRecord | null>;
  listDevices(accountUuid: string): Promise<DeviceRecord[]>;
  renameDevice(accountUuid: string, deviceId: string, deviceName: string): Promise<boolean>;
  revokeDevice(accountUuid: string, deviceId: string): Promise<boolean>;
  touchDevice(deviceId: string): Promise<void>;

  createLinkRequest(link: DeviceLinkRecord): Promise<void>;
  getLinkById(linkId: string): Promise<DeviceLinkRecord | null>;
  getLinkByCode(code: string): Promise<DeviceLinkRecord | null>;
  approveLink(
    code: string,
    accountUuid: string,
    wrappedVaultKey: { ephemeralPubB64: string; nonceB64: string; ciphertextB64: string }
  ): Promise<boolean>;

  listProfiles(accountUuid: string): Promise<ProfileRecord[]>;
  getProfile(accountUuid: string, profileId: string): Promise<ProfileRecord | null>;
  getAccountUsageBytes(accountUuid: string): Promise<number>;
  putSnapshot(params: {
    accountUuid: string;
    profileId: string;
    profileName: string;
    baseSnapshotId: string | null;
    kind: 'full' | 'delta';
    nonceB64: string;
    aad: string;
    contentHash: string;
    ciphertextBytes: Buffer;
    maxSnapshotsPerProfile: number;
  }): Promise<{ conflict: boolean; snapshot?: SnapshotRecord; profile?: ProfileRecord }>;
  listSnapshots(accountUuid: string, profileId: string): Promise<SnapshotRecord[]>;
  getBlob(contentHash: string): Promise<Buffer | null>;

  createPublicShare(share: PublicShareRecord): Promise<void>;
  getPublicShare(shareId: string): Promise<PublicShareRecord | null>;

  exportAccountData(accountUuid: string): Promise<{
    account: AccountRecord | null;
    devices: DeviceRecord[];
    profiles: ProfileRecord[];
    snapshots: SnapshotRecord[];
  }>;
  deleteAccount(accountUuid: string): Promise<void>;
}
