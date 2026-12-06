import type {
  AccountRecord,
  DeviceLinkRecord,
  DeviceRecord,
  ProfileRecord,
  PublicShareRecord,
  PutSnapshotParams,
  PutSnapshotResult,
  SnapshotMeta,
  SnapshotWithCiphertext,
  StorageBackend,
  WrappedVaultKey
} from './types.js';

/** In-memory backend for tests and local dev. Mirrors PostgresStorage semantics. */
export class MemoryStorage implements StorageBackend {
  private readonly accounts = new Map<string, AccountRecord>();
  private readonly devices = new Map<string, DeviceRecord>();
  private readonly nonces = new Map<string, number>();
  private readonly linksById = new Map<string, DeviceLinkRecord>();
  private readonly linkIdByCode = new Map<string, string>();
  private readonly profiles = new Map<string, ProfileRecord>();
  /** Newest first, per account:profile. */
  private readonly snapshots = new Map<string, SnapshotWithCiphertext[]>();
  private readonly shares = new Map<string, PublicShareRecord>();

  async ping(): Promise<void> {}

  async getAccount(uuid: string): Promise<AccountRecord | null> {
    return this.accounts.get(uuid) ?? null;
  }

  async createAccountIfAbsent(uuid: string, username: string, recoveryVerifierHash: string | null) {
    const existing = this.accounts.get(uuid);
    if (existing) {
      this.accounts.set(uuid, { ...existing, username });
      return { created: false };
    }
    this.accounts.set(uuid, { uuid, username, recoveryVerifierHash, createdAt: new Date().toISOString() });
    return { created: true };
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

  async rotateRefreshToken(deviceId: string, oldHash: string, newHash: string): Promise<boolean> {
    const d = this.devices.get(deviceId);
    if (!d || d.revoked || d.refreshTokenHash !== oldHash) return false;
    this.devices.set(deviceId, { ...d, refreshTokenHash: newHash });
    return true;
  }

  async listDevices(accountUuid: string): Promise<DeviceRecord[]> {
    return Array.from(this.devices.values())
      .filter((d) => d.accountUuid === accountUuid && !d.revoked)
      .sort((a, b) => b.createdAt.localeCompare(a.createdAt));
  }

  async renameDevice(accountUuid: string, deviceId: string, deviceName: string): Promise<boolean> {
    const d = this.devices.get(deviceId);
    if (!d || d.accountUuid !== accountUuid || d.revoked) return false;
    this.devices.set(deviceId, { ...d, deviceName });
    return true;
  }

  async revokeDevice(accountUuid: string, deviceId: string): Promise<boolean> {
    const d = this.devices.get(deviceId);
    if (!d || d.accountUuid !== accountUuid || d.revoked) return false;
    this.devices.set(deviceId, { ...d, revoked: true });
    return true;
  }

  async trustDevice(accountUuid: string, deviceId: string, wrappedVaultKey: WrappedVaultKey | null): Promise<boolean> {
    const d = this.devices.get(deviceId);
    if (!d || d.accountUuid !== accountUuid || d.revoked || d.trust !== 'pending') return false;
    this.devices.set(deviceId, { ...d, trust: 'trusted', wrappedVaultKey });
    return true;
  }

  async touchDevice(deviceId: string): Promise<void> {
    const d = this.devices.get(deviceId);
    if (d) this.devices.set(deviceId, { ...d, lastSeenAt: new Date().toISOString() });
  }

  async putNonce(nonce: string, expiresAt: Date): Promise<void> {
    const now = Date.now();
    for (const [n, exp] of this.nonces) if (exp <= now) this.nonces.delete(n);
    this.nonces.set(nonce, expiresAt.getTime());
  }

  async consumeNonce(nonce: string): Promise<boolean> {
    const exp = this.nonces.get(nonce);
    this.nonces.delete(nonce);
    return exp !== undefined && exp > Date.now();
  }

  async createLinkRequest(link: DeviceLinkRecord): Promise<void> {
    const now = Date.now();
    for (const [id, l] of this.linksById) {
      if (new Date(l.expiresAt).getTime() <= now) {
        this.linksById.delete(id);
        this.linkIdByCode.delete(l.code);
      }
    }
    this.linksById.set(link.linkId, link);
    this.linkIdByCode.set(link.code, link.linkId);
  }

  async getLinkByCode(code: string): Promise<DeviceLinkRecord | null> {
    const id = this.linkIdByCode.get(code);
    return id ? this.linksById.get(id) ?? null : null;
  }

  async approveLink(code: string, accountUuid: string, wrappedVaultKey: WrappedVaultKey): Promise<boolean> {
    const id = this.linkIdByCode.get(code);
    const link = id ? this.linksById.get(id) : undefined;
    if (!link || link.status !== 'pending' || new Date(link.expiresAt).getTime() < Date.now()) return false;
    this.linksById.set(link.linkId, { ...link, status: 'approved', accountUuid, wrappedVaultKey });
    return true;
  }

  async consumeLink(linkId: string, pollSecretHash: string) {
    const link = this.linksById.get(linkId);
    if (!link || link.pollSecretHash !== pollSecretHash) return null;
    if (link.status === 'consumed') return 'consumed' as const;
    if (new Date(link.expiresAt).getTime() < Date.now()) return null;
    if (link.status !== 'approved') return 'pending' as const;
    this.linksById.set(linkId, { ...link, status: 'consumed' });
    return link;
  }

  private profileKey(accountUuid: string, profileId: string): string {
    return `${accountUuid}:${profileId}`;
  }

  async listProfiles(accountUuid: string): Promise<ProfileRecord[]> {
    return Array.from(this.profiles.values())
      .filter((p) => p.accountUuid === accountUuid)
      .sort((a, b) => b.updatedAt.localeCompare(a.updatedAt));
  }

  async getAccountUsageBytes(accountUuid: string): Promise<number> {
    let total = 0;
    for (const [key, list] of this.snapshots) {
      if (key.startsWith(`${accountUuid}:`)) for (const s of list) total += s.byteSize;
    }
    return total;
  }

  async putSnapshot(p: PutSnapshotParams): Promise<PutSnapshotResult> {
    for (const [key, list] of this.snapshots) {
      if (key.startsWith(`${p.accountUuid}:`) && list.some((s) => s.snapshotId === p.snapshotId)) {
        return { status: 'duplicate' };
      }
    }
    if ((await this.getAccountUsageBytes(p.accountUuid)) + p.ciphertext.length > p.maxAccountBytes) {
      return { status: 'quota_exceeded' };
    }
    const pKey = this.profileKey(p.accountUuid, p.profileId);
    const currentHead = this.profiles.get(pKey)?.headSnapshotId ?? null;
    if (currentHead !== p.baseSnapshotId) {
      return { status: 'conflict', currentHeadSnapshotId: currentHead };
    }

    const now = new Date().toISOString();
    const snap: SnapshotWithCiphertext = {
      snapshotId: p.snapshotId,
      accountUuid: p.accountUuid,
      profileId: p.profileId,
      baseSnapshotId: p.baseSnapshotId,
      kind: p.kind,
      dataVersion: p.dataVersion,
      byteSize: p.ciphertext.length,
      sourceDeviceId: p.sourceDeviceId,
      createdAt: now,
      nonceB64: p.nonceB64,
      ciphertext: p.ciphertext
    };
    const list = this.snapshots.get(pKey) ?? [];
    list.unshift(snap);
    if (list.length > p.maxSnapshotsPerProfile) list.length = p.maxSnapshotsPerProfile;
    this.snapshots.set(pKey, list);

    const profile: ProfileRecord = {
      accountUuid: p.accountUuid,
      profileId: p.profileId,
      profileName: p.profileName,
      headSnapshotId: p.snapshotId,
      etag: `"${p.snapshotId}"`,
      updatedAt: now
    };
    this.profiles.set(pKey, profile);
    return { status: 'ok', snapshot: toMeta(snap), profile };
  }

  async listSnapshots(accountUuid: string, profileId: string): Promise<SnapshotMeta[]> {
    return (this.snapshots.get(this.profileKey(accountUuid, profileId)) ?? []).map(toMeta);
  }

  async getSnapshot(accountUuid: string, profileId: string, snapshotId: string) {
    return (this.snapshots.get(this.profileKey(accountUuid, profileId)) ?? []).find((s) => s.snapshotId === snapshotId) ?? null;
  }

  async createPublicShare(share: PublicShareRecord): Promise<void> {
    this.shares.set(share.shareId, share);
  }

  async getPublicShare(shareId: string): Promise<PublicShareRecord | null> {
    return this.shares.get(shareId) ?? null;
  }

  async exportAccountData(accountUuid: string) {
    const snapshots: SnapshotWithCiphertext[] = [];
    for (const [k, list] of this.snapshots) if (k.startsWith(`${accountUuid}:`)) snapshots.push(...list);
    return {
      account: this.accounts.get(accountUuid) ?? null,
      devices: await this.listDevices(accountUuid),
      profiles: await this.listProfiles(accountUuid),
      snapshots
    };
  }

  async deleteAccount(accountUuid: string): Promise<void> {
    this.accounts.delete(accountUuid);
    for (const [id, d] of this.devices) if (d.accountUuid === accountUuid) this.devices.delete(id);
    for (const [id, l] of this.linksById) {
      if (l.accountUuid === accountUuid) {
        this.linksById.delete(id);
        this.linkIdByCode.delete(l.code);
      }
    }
    for (const key of Array.from(this.profiles.keys())) if (key.startsWith(`${accountUuid}:`)) this.profiles.delete(key);
    for (const key of Array.from(this.snapshots.keys())) if (key.startsWith(`${accountUuid}:`)) this.snapshots.delete(key);
    for (const [id, s] of this.shares) if (s.accountUuid === accountUuid) this.shares.delete(id);
  }
}

function toMeta(s: SnapshotWithCiphertext): SnapshotMeta {
  const { nonceB64: _n, ciphertext: _c, ...meta } = s;
  return meta;
}
