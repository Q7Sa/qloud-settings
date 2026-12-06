import { randomUUID } from 'node:crypto';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import pg from 'pg';
import type {
  AccountRecord,
  DeviceLinkRecord,
  DeviceRecord,
  ProfileRecord,
  PublicShareRecord,
  SnapshotRecord,
  StorageBackend
} from './types.js';

export class PostgresStorage implements StorageBackend {
  private readonly pool: pg.Pool;

  constructor(databaseUrl: string) {
    this.pool = new pg.Pool({ connectionString: databaseUrl });
  }

  async migrate(): Promise<void> {
    const here = path.dirname(fileURLToPath(import.meta.url));
    const sqlPath = path.resolve(here, '../../migrations/001_init.sql');
    const sql = readFileSync(sqlPath, 'utf8');
    await this.pool.query(sql);
  }

  async ping(): Promise<void> {
    await this.pool.query('SELECT 1');
  }

  async close(): Promise<void> {
    await this.pool.end();
  }

  async upsertAccount(uuid: string, username: string): Promise<AccountRecord> {
    const res = await this.pool.query(
      `INSERT INTO accounts (uuid, username) VALUES ($1, $2)
       ON CONFLICT (uuid) DO UPDATE SET username = EXCLUDED.username, updated_at = NOW()
       RETURNING uuid, username, created_at`,
      [uuid, username]
    );
    const r = res.rows[0];
    return { uuid: r.uuid, username: r.username, createdAt: new Date(r.created_at).toISOString() };
  }

  async createDevice(device: DeviceRecord): Promise<void> {
    await this.pool.query(
      `INSERT INTO devices (id, account_uuid, device_name, x25519_pub_b64, refresh_token_hash, revoked)
       VALUES ($1, $2, $3, $4, $5, $6)`,
      [device.id, device.accountUuid, device.deviceName, device.x25519PubB64, device.refreshTokenHash, device.revoked]
    );
  }

  async getDevice(deviceId: string): Promise<DeviceRecord | null> {
    const res = await this.pool.query('SELECT * FROM devices WHERE id = $1', [deviceId]);
    return res.rows[0] ? mapDevice(res.rows[0]) : null;
  }

  async findDeviceByRefreshHash(hash: string): Promise<DeviceRecord | null> {
    const res = await this.pool.query('SELECT * FROM devices WHERE refresh_token_hash = $1 AND revoked = FALSE', [hash]);
    return res.rows[0] ? mapDevice(res.rows[0]) : null;
  }

  async listDevices(accountUuid: string): Promise<DeviceRecord[]> {
    const res = await this.pool.query(
      'SELECT * FROM devices WHERE account_uuid = $1 AND revoked = FALSE ORDER BY created_at DESC',
      [accountUuid]
    );
    return res.rows.map(mapDevice);
  }

  async renameDevice(accountUuid: string, deviceId: string, deviceName: string): Promise<boolean> {
    const res = await this.pool.query(
      'UPDATE devices SET device_name = $3 WHERE id = $1 AND account_uuid = $2 AND revoked = FALSE',
      [deviceId, accountUuid, deviceName]
    );
    return (res.rowCount ?? 0) > 0;
  }

  async revokeDevice(accountUuid: string, deviceId: string): Promise<boolean> {
    const res = await this.pool.query(
      'UPDATE devices SET revoked = TRUE WHERE id = $1 AND account_uuid = $2',
      [deviceId, accountUuid]
    );
    return (res.rowCount ?? 0) > 0;
  }

  async touchDevice(deviceId: string): Promise<void> {
    await this.pool.query('UPDATE devices SET last_seen_at = NOW() WHERE id = $1', [deviceId]);
  }

  async createLinkRequest(link: DeviceLinkRecord): Promise<void> {
    await this.pool.query(
      `INSERT INTO device_links (link_id, code, device_name, x25519_pub_b64, status, expires_at)
       VALUES ($1, $2, $3, $4, $5, $6)`,
      [link.linkId, link.code, link.deviceName, link.x25519PubB64, link.status, link.expiresAt]
    );
  }

  async getLinkById(linkId: string): Promise<DeviceLinkRecord | null> {
    const res = await this.pool.query('SELECT * FROM device_links WHERE link_id = $1', [linkId]);
    return res.rows[0] ? mapLink(res.rows[0]) : null;
  }

  async getLinkByCode(code: string): Promise<DeviceLinkRecord | null> {
    const res = await this.pool.query('SELECT * FROM device_links WHERE code = $1', [code]);
    return res.rows[0] ? mapLink(res.rows[0]) : null;
  }

  async approveLink(
    code: string,
    accountUuid: string,
    wrappedVaultKey: { ephemeralPubB64: string; nonceB64: string; ciphertextB64: string }
  ): Promise<boolean> {
    const res = await this.pool.query(
      `UPDATE device_links
       SET status = 'approved', account_uuid = $2, wrapped_vault_key = $3::jsonb
       WHERE code = $1 AND expires_at > NOW()`,
      [code, accountUuid, JSON.stringify(wrappedVaultKey)]
    );
    return (res.rowCount ?? 0) > 0;
  }

  async listProfiles(accountUuid: string): Promise<ProfileRecord[]> {
    const res = await this.pool.query(
      'SELECT * FROM profiles WHERE account_uuid = $1 ORDER BY updated_at DESC',
      [accountUuid]
    );
    return res.rows.map(mapProfile);
  }

  async getProfile(accountUuid: string, profileId: string): Promise<ProfileRecord | null> {
    const res = await this.pool.query(
      'SELECT * FROM profiles WHERE account_uuid = $1 AND profile_id = $2',
      [accountUuid, profileId]
    );
    return res.rows[0] ? mapProfile(res.rows[0]) : null;
  }

  async getAccountUsageBytes(accountUuid: string): Promise<number> {
    const res = await this.pool.query(
      'SELECT COALESCE(SUM(byte_size), 0)::bigint AS total FROM snapshots WHERE account_uuid = $1',
      [accountUuid]
    );
    return Number(res.rows[0].total);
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
    const client = await this.pool.connect();
    try {
      await client.query('BEGIN');
      const existingRes = await client.query(
        'SELECT * FROM profiles WHERE account_uuid = $1 AND profile_id = $2 FOR UPDATE',
        [params.accountUuid, params.profileId]
      );
      const existing = existingRes.rows[0] ? mapProfile(existingRes.rows[0]) : undefined;
      const currentHead = existing?.headSnapshotId ?? null;
      if (currentHead !== params.baseSnapshotId) {
        await client.query('ROLLBACK');
        return { conflict: true, profile: existing };
      }

      await client.query(
        `INSERT INTO blobs (content_hash, ciphertext, byte_size) VALUES ($1, $2, $3)
         ON CONFLICT (content_hash) DO NOTHING`,
        [params.contentHash, params.ciphertextBytes, params.ciphertextBytes.length]
      );

      const snapshotId = `snap_${randomUUID().replace(/-/g, '')}`;
      const snapRes = await client.query(
        `INSERT INTO snapshots (snapshot_id, account_uuid, profile_id, base_snapshot_id, kind, nonce_b64, aad, content_hash, byte_size)
         VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9)
         RETURNING *`,
        [
          snapshotId,
          params.accountUuid,
          params.profileId,
          params.baseSnapshotId,
          params.kind,
          params.nonceB64,
          params.aad,
          params.contentHash,
          params.ciphertextBytes.length
        ]
      );

      const etag = `"${snapshotId}"`;
      const profRes = await client.query(
        `INSERT INTO profiles (account_uuid, profile_id, profile_name, head_snapshot_id, etag, updated_at)
         VALUES ($1, $2, $3, $4, $5, NOW())
         ON CONFLICT (account_uuid, profile_id)
         DO UPDATE SET profile_name = EXCLUDED.profile_name, head_snapshot_id = EXCLUDED.head_snapshot_id, etag = EXCLUDED.etag, updated_at = NOW()
         RETURNING *`,
        [params.accountUuid, params.profileId, params.profileName, snapshotId, etag]
      );

      await client.query(
        `DELETE FROM snapshots WHERE snapshot_id IN (
           SELECT snapshot_id FROM snapshots
           WHERE account_uuid = $1 AND profile_id = $2
           ORDER BY created_at DESC
           OFFSET $3
         )`,
        [params.accountUuid, params.profileId, params.maxSnapshotsPerProfile]
      );

      await client.query('COMMIT');
      return {
        conflict: false,
        snapshot: mapSnapshot(snapRes.rows[0]),
        profile: mapProfile(profRes.rows[0])
      };
    } catch (e) {
      await client.query('ROLLBACK');
      throw e;
    } finally {
      client.release();
    }
  }

  async listSnapshots(accountUuid: string, profileId: string): Promise<SnapshotRecord[]> {
    const res = await this.pool.query(
      'SELECT * FROM snapshots WHERE account_uuid = $1 AND profile_id = $2 ORDER BY created_at DESC',
      [accountUuid, profileId]
    );
    return res.rows.map(mapSnapshot);
  }

  async getBlob(contentHash: string): Promise<Buffer | null> {
    const res = await this.pool.query('SELECT ciphertext FROM blobs WHERE content_hash = $1', [contentHash]);
    return res.rows[0] ? (res.rows[0].ciphertext as Buffer) : null;
  }

  async createPublicShare(share: PublicShareRecord): Promise<void> {
    await this.pool.query(
      'INSERT INTO public_shares (share_id, account_uuid, name, data_version, settings) VALUES ($1, $2, $3, $4, $5::jsonb)',
      [share.shareId, share.accountUuid, share.name, share.dataVersion, JSON.stringify(share.settings)]
    );
  }

  async getPublicShare(shareId: string): Promise<PublicShareRecord | null> {
    const res = await this.pool.query('SELECT * FROM public_shares WHERE share_id = $1', [shareId]);
    if (!res.rows[0]) return null;
    const r = res.rows[0];
    return {
      shareId: r.share_id,
      accountUuid: r.account_uuid,
      name: r.name,
      dataVersion: Number(r.data_version),
      settings: r.settings,
      createdAt: new Date(r.created_at).toISOString()
    };
  }

  async exportAccountData(accountUuid: string) {
    const accRes = await this.pool.query('SELECT * FROM accounts WHERE uuid = $1', [accountUuid]);
    const snapsRes = await this.pool.query('SELECT * FROM snapshots WHERE account_uuid = $1 ORDER BY created_at DESC', [accountUuid]);
    const r = accRes.rows[0];
    return {
      account: r ? { uuid: r.uuid, username: r.username, createdAt: new Date(r.created_at).toISOString() } : null,
      devices: await this.listDevices(accountUuid),
      profiles: await this.listProfiles(accountUuid),
      snapshots: snapsRes.rows.map(mapSnapshot)
    };
  }

  async deleteAccount(accountUuid: string): Promise<void> {
    await this.pool.query('DELETE FROM accounts WHERE uuid = $1', [accountUuid]);
  }
}

function mapDevice(r: Record<string, unknown>): DeviceRecord {
  return {
    id: String(r.id),
    accountUuid: String(r.account_uuid),
    deviceName: String(r.device_name),
    x25519PubB64: String(r.x25519_pub_b64),
    refreshTokenHash: String(r.refresh_token_hash),
    revoked: Boolean(r.revoked),
    createdAt: new Date(String(r.created_at)).toISOString(),
    lastSeenAt: new Date(String(r.last_seen_at)).toISOString()
  };
}

function mapLink(r: Record<string, unknown>): DeviceLinkRecord {
  return {
    linkId: String(r.link_id),
    code: String(r.code),
    deviceName: String(r.device_name),
    x25519PubB64: String(r.x25519_pub_b64),
    status: r.status === 'approved' ? 'approved' : 'pending',
    accountUuid: r.account_uuid ? String(r.account_uuid) : null,
    wrappedVaultKey: (r.wrapped_vault_key as DeviceLinkRecord['wrappedVaultKey']) ?? null,
    expiresAt: new Date(String(r.expires_at)).toISOString()
  };
}

function mapProfile(r: Record<string, unknown>): ProfileRecord {
  return {
    accountUuid: String(r.account_uuid),
    profileId: String(r.profile_id),
    profileName: String(r.profile_name),
    headSnapshotId: r.head_snapshot_id ? String(r.head_snapshot_id) : null,
    etag: String(r.etag),
    updatedAt: new Date(String(r.updated_at)).toISOString()
  };
}

function mapSnapshot(r: Record<string, unknown>): SnapshotRecord {
  return {
    snapshotId: String(r.snapshot_id),
    accountUuid: String(r.account_uuid),
    profileId: String(r.profile_id),
    baseSnapshotId: r.base_snapshot_id ? String(r.base_snapshot_id) : null,
    kind: r.kind === 'delta' ? 'delta' : 'full',
    nonceB64: String(r.nonce_b64),
    aad: String(r.aad),
    contentHash: String(r.content_hash),
    byteSize: Number(r.byte_size),
    createdAt: new Date(String(r.created_at)).toISOString()
  };
}
