import { randomUUID } from 'node:crypto';
import type {
  AccountRecord,
  DeviceLinkRecord,
  DeviceRecord,
  ProfileRecord,
  PublicShareRecord,
  SnapshotRecord,
  StorageBackend
} from './types.js';

export class MemoryStorage implements StorageBackend {
  private readonly accounts = new Map<string, AccountRecord>();
  private readonly devices = new Map<string, DeviceRecord>();
  private readonly linksById = new Map<string, DeviceLinkRecord>();
  private readonly linkIdByCode = new Map<string, string>();
  private readonly blobs = new Map<string, Buffer>();
  private readonly profiles = new Map<string, ProfileRecord>();
  private readonly snapshots = new Map<string, SnapshotRecord[]>();
  private readonly shares = new Map<string, PublicShareRecord>();

  async ping(): Promise<void> {}

  async upsertAccount(uuid: string, username: string): Promise<AccountRecord> {
    const existing = this.accounts.get(uuid);
    const rec: AccountRecord = {
      uuid,
      username,
      createdAt: existing?.createdAt ?? new Date().toISOString()
    };
    this.accounts.set(uuid, rec);
    return rec;
  }

  async createDevice(device: DeviceRecord): Promise<void> {
    this.devices.set(device.id, device);
  }

  async getDevice(deviceId: string): Promise<DeviceRecord | null> {
    return this.devices.get(deviceId) ?? null;
  }

  async findDeviceByRefreshHash(hash: string): Promise<DeviceRecord | null> {
    for (const d of this.devices.values()) {
      if (d.refreshTokenHash === hash && !d.revoked) return d;
    }
    return null;
  }

  async listDevices(accountUuid: string): Promise<DeviceRecord[]> {
    return Array.from(this.devices.values()).filter((d) => d.accountUuid === accountUuid && !d.revoked);
  }

  async renameDevice(accountUuid: string, deviceId: string, deviceName: string): Promise<boolean> {
    const d = this.devices.get(deviceId);
    if (!d || d.accountUuid !== accountUuid || d.revoked) return false;
    this.devices.set(deviceId, { ...d, deviceName });
    return true;
  }

  async revokeDevice(accountUuid: string, deviceId: string): Promise<boolean> {
    const d = this.devices.get(deviceId);
    if (!d || d.accountUuid !== accountUuid) return false;
    this.devices.set(deviceId, { ...d, revoked: true });
    return true;
  }

  async touchDevice(deviceId: string): Promise<void> {
    const d = this.devices.get(deviceId);
    if (d) this.devices.set(deviceId, { ...d, lastSeenAt: new Date().toISOString() });
  }

  async createLinkRequest(link: DeviceLinkRecord): Promise<void> {
    this.linksById.set(link.linkId, link);
    this.linkIdByCode.set(link.code, link.linkId);
  }

  async getLinkById(linkId: string): Promise<DeviceLinkRecord | null> {
    return this.linksById.get(linkId) ?? null;
  }

  async getLinkByCode(code: string): Promise<DeviceLinkRecord | null> {
    const id = this.linkIdByCode.get(code);
    return id ? this.linksById.get(id) ?? null : null;
  }

  async approveLink(
    code: string,
    accountUuid: string,
    wrappedVaultKey: { ephemeralPubB64: string; nonceB64: string; ciphertextB64: string }
  ): Promise<boolean> {
    const id = this.linkIdByCode.get(code);
    if (!id) return false;
    const link = this.linksById.get(id);
    if (!link || new Date(link.expiresAt).getTime() < Date.now()) return false;
    this.linksById.set(id, { ...link, status: 'approved', accountUuid, wrappedVaultKey });
    return true;
  }

  private profileKey(accountUuid: string, profileId: string): string {
    return `${accountUuid}:${profileId}`;
  }

  async listProfiles(accountUuid: string): Promise<ProfileRecord[]> {
    return Array.from(this.profiles.values()).filter((p) => p.accountUuid === accountUuid);
  }

  async getProfile(accountUuid: string, profileId: string): Promise<ProfileRecord | null> {
    return this.profiles.get(this.profileKey(accountUuid, profileId)) ?? null;
  }

  async getAccountUsageBytes(accountUuid: string): Promise<number> {
    let total = 0;
    for (const [key, list] of this.snapshots.entries()) {
      if (key.startsWith(`${accountUuid}:`)) {
        for (const s of list) total += s.byteSize;
      }
    }
    return total;
  }

  async putSnapshot(params: {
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
  }): Promise<{ conflict: boolean; snapshot?: SnapshotRecord; profile?: ProfileRecord }> {
    const pKey = this.profileKey(params.accountUuid, params.profileId);
    const existing = this.profiles.get(pKey);
    const currentHead = existing?.headSnapshotId ?? null;
    if (currentHead !== params.baseSnapshotId) {
      return { conflict: true, profile: existing };
    }

    if (!this.blobs.has(params.contentHash)) {
      this.blobs.set(params.contentHash, params.ciphertextBytes);
    }

    const now = new Date().toISOString();
    const snapshot: SnapshotRecord = {
      snapshotId: `snap_${randomUUID().replace(/-/g, '')}`,
      accountUuid: params.accountUuid,
      profileId: params.profileId,
      baseSnapshotId: params.baseSnapshotId,
      kind: params.kind,
      nonceB64: params.nonceB64,
      aad: params.aad,
      contentHash: params.contentHash,
      byteSize: params.ciphertextBytes.length,
      createdAt: now
    };

    const list = this.snapshots.get(pKey) ?? [];
    list.unshift(snapshot);
    if (list.length > params.maxSnapshotsPerProfile) {
      list.length = params.maxSnapshotsPerProfile;
    }
    this.snapshots.set(pKey, list);

    const profile: ProfileRecord = {
      accountUuid: params.accountUuid,
      profileId: params.profileId,
      profileName: params.profileName,
      headSnapshotId: snapshot.snapshotId,
      etag: `"${snapshot.snapshotId}"`,
      updatedAt: now
    };
    this.profiles.set(pKey, profile);
    return { conflict: false, snapshot, profile };
  }

  async listSnapshots(accountUuid: string, profileId: string): Promise<SnapshotRecord[]> {
    return this.snapshots.get(this.profileKey(accountUuid, profileId)) ?? [];
  }

  async getBlob(contentHash: string): Promise<Buffer | null> {
    return this.blobs.get(contentHash) ?? null;
  }

  async createPublicShare(share: PublicShareRecord): Promise<void> {
    this.shares.set(share.shareId, share);
  }

  async getPublicShare(shareId: string): Promise<PublicShareRecord | null> {
    return this.shares.get(shareId) ?? null;
  }

  async exportAccountData(accountUuid: string) {
    const snapshots: SnapshotRecord[] = [];
    for (const [k, list] of this.snapshots.entries()) {
      if (k.startsWith(`${accountUuid}:`)) snapshots.push(...list);
    }
    return {
      account: this.accounts.get(accountUuid) ?? null,
      devices: await this.listDevices(accountUuid),
      profiles: await this.listProfiles(accountUuid),
      snapshots
    };
  }

  async deleteAccount(accountUuid: string): Promise<void> {
    this.accounts.delete(accountUuid);
    for (const [id, d] of this.devices.entries()) {
      if (d.accountUuid === accountUuid) this.devices.delete(id);
    }
    for (const key of Array.from(this.profiles.keys())) {
      if (key.startsWith(`${accountUuid}:`)) this.profiles.delete(key);
    }
    for (const key of Array.from(this.snapshots.keys())) {
      if (key.startsWith(`${accountUuid}:`)) this.snapshots.delete(key);
    }
  }
}
