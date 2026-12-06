import { readFileSync, readdirSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import pg from 'pg';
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

const SNAPSHOT_META_COLUMNS =
  'account_uuid, snapshot_id, profile_id, base_snapshot_id, kind, data_version, byte_size, source_device_id, created_at';

export class PostgresStorage implements StorageBackend {
  private readonly pool: pg.Pool;

  constructor(databaseUrl: string) {
    this.pool = new pg.Pool({ connectionString: databaseUrl });
  }

  /** Runs every migrations/*.sql file in name order. Files must be idempotent. */
  async migrate(): Promise<void> {
    const here = path.dirname(fileURLToPath(import.meta.url));
    const dir = path.resolve(here, '../../migrations');
    for (const file of readdirSync(dir).filter((f) => f.endsWith('.sql')).sort()) {
      await this.pool.query(readFileSync(path.join(dir, file), 'utf8'));
    }
  }

  async ping(): Promise<void> {
    await this.pool.query('SELECT 1');
  }

  async close(): Promise<void> {
    await this.pool.end();
  }

  async getAccount(uuid: string): Promise<AccountRecord | null> {
    const res = await this.pool.query('SELECT * FROM accounts WHERE uuid = $1', [uuid]);
    return res.rows[0] ? mapAccount(res.rows[0]) : null;
  }

  async createAccountIfAbsent(uuid: string, username: string, recoveryVerifierHash: string | null) {
    const res = await this.pool.query(
      `INSERT INTO accounts (uuid, username, recovery_verifier_hash) VALUES ($1, $2, $3)
       ON CONFLICT (uuid) DO NOTHING RETURNING uuid`,
      [uuid, username, recoveryVerifierHash]
    );
    if ((res.rowCount ?? 0) > 0) return { created: true };
    await this.pool.query('UPDATE accounts SET username = $2, updated_at = NOW() WHERE uuid = $1', [uuid, username]);
    return { created: false };
  }

  async createDevice(device: DeviceRecord): Promise<void> {
    await this.pool.query(
      `INSERT INTO devices (id, account_uuid, device_name, x25519_pub_b64, refresh_token_hash, trust, wrapped_vault_key, revoked)
       VALUES ($1, $2, $3, $4, $5, $6, $7::jsonb, $8)`,
      [
        device.id,
        device.accountUuid,
        device.deviceName,
        device.x25519PubB64,
        device.refreshTokenHash,
        device.trust,
        device.wrappedVaultKey ? JSON.stringify(device.wrappedVaultKey) : null,
        device.revoked
      ]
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

  async rotateRefreshToken(deviceId: string, oldHash: string, newHash: string): Promise<boolean> {
    const res = await this.pool.query(
      'UPDATE devices SET refresh_token_hash = $3 WHERE id = $1 AND refresh_token_hash = $2 AND revoked = FALSE',
      [deviceId, oldHash, newHash]
    );
    return (res.rowCount ?? 0) > 0;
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
      'UPDATE devices SET revoked = TRUE WHERE id = $1 AND account_uuid = $2 AND revoked = FALSE',
      [deviceId, accountUuid]
    );
    return (res.rowCount ?? 0) > 0;
  }

  async trustDevice(accountUuid: string, deviceId: string, wrappedVaultKey: WrappedVaultKey | null): Promise<boolean> {
    const res = await this.pool.query(
      `UPDATE devices SET trust = 'trusted', wrapped_vault_key = $3::jsonb
       WHERE id = $1 AND account_uuid = $2 AND revoked = FALSE AND trust = 'pending'`,
      [deviceId, accountUuid, wrappedVaultKey ? JSON.stringify(wrappedVaultKey) : null]
    );
    return (res.rowCount ?? 0) > 0;
  }

  async touchDevice(deviceId: string): Promise<void> {
    await this.pool.query('UPDATE devices SET last_seen_at = NOW() WHERE id = $1', [deviceId]);
  }

  async putNonce(nonce: string, expiresAt: Date): Promise<void> {
    await this.pool.query('DELETE FROM auth_nonces WHERE expires_at < NOW()');
    await this.pool.query('INSERT INTO auth_nonces (nonce, expires_at) VALUES ($1, $2)', [nonce, expiresAt]);
  }

  async consumeNonce(nonce: string): Promise<boolean> {
    const res = await this.pool.query('DELETE FROM auth_nonces WHERE nonce = $1 RETURNING expires_at', [nonce]);
    return res.rows[0] ? new Date(res.rows[0].expires_at).getTime() > Date.now() : false;
  }

  async createLinkRequest(link: DeviceLinkRecord): Promise<void> {
    await this.pool.query('DELETE FROM device_links WHERE expires_at < NOW()');
    await this.pool.query(
      `INSERT INTO device_links (link_id, code, device_name, x25519_pub_b64, poll_secret_hash, status, expires_at)
       VALUES ($1, $2, $3, $4, $5, $6, $7)`,
      [link.linkId, link.code, link.deviceName, link.x25519PubB64, link.pollSecretHash, link.status, link.expiresAt]
    );
  }

  async getLinkByCode(code: string): Promise<DeviceLinkRecord | null> {
    const res = await this.pool.query('SELECT * FROM device_links WHERE code = $1', [code]);
    return res.rows[0] ? mapLink(res.rows[0]) : null;
  }

  async approveLink(code: string, accountUuid: string, wrappedVaultKey: WrappedVaultKey): Promise<boolean> {
    const res = await this.pool.query(
      `UPDATE device_links SET status = 'approved', account_uuid = $2, wrapped_vault_key = $3::jsonb
       WHERE code = $1 AND status = 'pending' AND expires_at > NOW()`,
      [code, accountUuid, JSON.stringify(wrappedVaultKey)]
    );
    return (res.rowCount ?? 0) > 0;
  }

  async consumeLink(linkId: string, pollSecretHash: string) {
    const res = await this.pool.query(
      `UPDATE device_links SET status = 'consumed'
       WHERE link_id = $1 AND poll_secret_hash = $2 AND status = 'approved' AND expires_at > NOW()
       RETURNING *`,
      [linkId, pollSecretHash]
    );
    if (res.rows[0]) return mapLink(res.rows[0]);
    const cur = await this.pool.query(
      'SELECT status, expires_at FROM device_links WHERE link_id = $1 AND poll_secret_hash = $2',
      [linkId, pollSecretHash]
    );
    const row = cur.rows[0];
    if (!row) return null;
    if (row.status === 'consumed') return 'consumed' as const;
    if (new Date(row.expires_at).getTime() < Date.now()) return null;
    return 'pending' as const;
  }

  async listProfiles(accountUuid: string): Promise<ProfileRecord[]> {
    const res = await this.pool.query('SELECT * FROM profiles WHERE account_uuid = $1 ORDER BY updated_at DESC', [accountUuid]);
    return res.rows.map(mapProfile);
  }

  async getAccountUsageBytes(accountUuid: string): Promise<number> {
    const res = await this.pool.query(
      'SELECT COALESCE(SUM(byte_size), 0)::bigint AS total FROM snapshots WHERE account_uuid = $1',
      [accountUuid]
    );
    return Number(res.rows[0].total);
  }

  async putSnapshot(p: PutSnapshotParams): Promise<PutSnapshotResult> {
    const client = await this.pool.connect();
    try {
      await client.query('BEGIN');
      // Serialise writers per account (covers new profiles and makes the quota check race-free).
      await client.query('SELECT pg_advisory_xact_lock(hashtext($1))', [`qloud-account:${p.accountUuid}`]);

      const dup = await client.query('SELECT 1 FROM snapshots WHERE account_uuid = $1 AND snapshot_id = $2', [
        p.accountUuid,
        p.snapshotId
      ]);
      if (dup.rows[0]) {
        await client.query('ROLLBACK');
        return { status: 'duplicate' };
      }

      const usage = await client.query(
        'SELECT COALESCE(SUM(byte_size), 0)::bigint AS total FROM snapshots WHERE account_uuid = $1',
        [p.accountUuid]
      );
      if (Number(usage.rows[0].total) + p.ciphertext.length > p.maxAccountBytes) {
        await client.query('ROLLBACK');
        return { status: 'quota_exceeded' };
      }

      const head = await client.query('SELECT head_snapshot_id FROM profiles WHERE account_uuid = $1 AND profile_id = $2', [
        p.accountUuid,
        p.profileId
      ]);
      const currentHead: string | null = head.rows[0]?.head_snapshot_id ?? null;
      if (currentHead !== p.baseSnapshotId) {
        await client.query('ROLLBACK');
        return { status: 'conflict', currentHeadSnapshotId: currentHead };
      }

      const snapRes = await client.query(
        `INSERT INTO snapshots (account_uuid, snapshot_id, profile_id, base_snapshot_id, kind, data_version,
                                nonce_b64, ciphertext, byte_size, source_device_id, created_at)
         VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, clock_timestamp())
         RETURNING ${SNAPSHOT_META_COLUMNS}`,
        [
          p.accountUuid,
          p.snapshotId,
          p.profileId,
          p.baseSnapshotId,
          p.kind,
          p.dataVersion,
          p.nonceB64,
          p.ciphertext,
          p.ciphertext.length,
          p.sourceDeviceId
        ]
      );

      const profRes = await client.query(
        `INSERT INTO profiles (account_uuid, profile_id, profile_name, head_snapshot_id, etag, updated_at)
         VALUES ($1, $2, $3, $4, $5, NOW())
         ON CONFLICT (account_uuid, profile_id)
         DO UPDATE SET profile_name = EXCLUDED.profile_name, head_snapshot_id = EXCLUDED.head_snapshot_id,
                       etag = EXCLUDED.etag, updated_at = NOW()
         RETURNING *`,
        [p.accountUuid, p.profileId, p.profileName, p.snapshotId, `"${p.snapshotId}"`]
      );

      // Retention: ciphertext lives in the snapshot row, so this really deletes the data.
      await client.query(
        `DELETE FROM snapshots WHERE account_uuid = $1 AND snapshot_id IN (
           SELECT snapshot_id FROM snapshots WHERE account_uuid = $1 AND profile_id = $2
           ORDER BY created_at DESC, snapshot_id DESC OFFSET $3)`,
        [p.accountUuid, p.profileId, p.maxSnapshotsPerProfile]
      );

      await client.query('COMMIT');
      return { status: 'ok', snapshot: mapSnapshotMeta(snapRes.rows[0]), profile: mapProfile(profRes.rows[0]) };
    } catch (e) {
      await client.query('ROLLBACK');
      throw e;
    } finally {
      client.release();
    }
  }

  async listSnapshots(accountUuid: string, profileId: string): Promise<SnapshotMeta[]> {
    const res = await this.pool.query(
      `SELECT ${SNAPSHOT_META_COLUMNS} FROM snapshots WHERE account_uuid = $1 AND profile_id = $2
       ORDER BY created_at DESC, snapshot_id DESC`,
      [accountUuid, profileId]
    );
    return res.rows.map(mapSnapshotMeta);
  }

  async getSnapshot(accountUuid: string, profileId: string, snapshotId: string): Promise<SnapshotWithCiphertext | null> {
    const res = await this.pool.query(
      'SELECT * FROM snapshots WHERE account_uuid = $1 AND profile_id = $2 AND snapshot_id = $3',
      [accountUuid, profileId, snapshotId]
    );
    return res.rows[0] ? mapSnapshotFull(res.rows[0]) : null;
  }

  async createPublicShare(share: PublicShareRecord): Promise<void> {
    await this.pool.query(
      'INSERT INTO public_shares (share_id, account_uuid, name, data_version, settings) VALUES ($1, $2, $3, $4, $5::jsonb)',
      [share.shareId, share.accountUuid, share.name, share.dataVersion, JSON.stringify(share.settings)]
    );
  }

  async getPublicShare(shareId: string): Promise<PublicShareRecord | null> {
    const res = await this.pool.query('SELECT * FROM public_shares WHERE share_id = $1', [shareId]);
    const r = res.rows[0];
    if (!r) return null;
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
    const snaps = await this.pool.query(
      'SELECT * FROM snapshots WHERE account_uuid = $1 ORDER BY profile_id, created_at DESC',
      [accountUuid]
    );
    return {
      account: await this.getAccount(accountUuid),
      devices: await this.listDevices(accountUuid),
      profiles: await this.listProfiles(accountUuid),
      snapshots: snaps.rows.map(mapSnapshotFull)
    };
  }

  async deleteAccount(accountUuid: string): Promise<void> {
    // Devices, links, profiles, snapshots (with ciphertext) and public shares cascade.
    await this.pool.query('DELETE FROM accounts WHERE uuid = $1', [accountUuid]);
  }
}

function iso(v: unknown): string {
  return new Date(String(v)).toISOString();
}

function mapAccount(r: Record<string, unknown>): AccountRecord {
  return {
    uuid: String(r.uuid),
    username: String(r.username),
    recoveryVerifierHash: r.recovery_verifier_hash ? String(r.recovery_verifier_hash) : null,
    createdAt: iso(r.created_at)
  };
}

function mapDevice(r: Record<string, unknown>): DeviceRecord {
  return {
    id: String(r.id),
    accountUuid: String(r.account_uuid),
    deviceName: String(r.device_name),
    x25519PubB64: String(r.x25519_pub_b64),
    refreshTokenHash: String(r.refresh_token_hash),
    trust: r.trust === 'trusted' ? 'trusted' : 'pending',
    wrappedVaultKey: (r.wrapped_vault_key as WrappedVaultKey | null) ?? null,
    revoked: Boolean(r.revoked),
    createdAt: iso(r.created_at),
    lastSeenAt: iso(r.last_seen_at)
  };
}

function mapLink(r: Record<string, unknown>): DeviceLinkRecord {
  const status = r.status === 'approved' || r.status === 'consumed' ? r.status : 'pending';
  return {
    linkId: String(r.link_id),
    code: String(r.code),
    deviceName: String(r.device_name),
    x25519PubB64: String(r.x25519_pub_b64),
    pollSecretHash: String(r.poll_secret_hash),
    status,
    accountUuid: r.account_uuid ? String(r.account_uuid) : null,
    wrappedVaultKey: (r.wrapped_vault_key as WrappedVaultKey | null) ?? null,
    expiresAt: iso(r.expires_at)
  };
}

function mapProfile(r: Record<string, unknown>): ProfileRecord {
  return {
    accountUuid: String(r.account_uuid),
    profileId: String(r.profile_id),
    profileName: String(r.profile_name),
    headSnapshotId: r.head_snapshot_id ? String(r.head_snapshot_id) : null,
    etag: String(r.etag),
    updatedAt: iso(r.updated_at)
  };
}

function mapSnapshotMeta(r: Record<string, unknown>): SnapshotMeta {
  return {
    snapshotId: String(r.snapshot_id),
    accountUuid: String(r.account_uuid),
    profileId: String(r.profile_id),
    baseSnapshotId: r.base_snapshot_id ? String(r.base_snapshot_id) : null,
    kind: r.kind === 'delta' ? 'delta' : 'full',
    dataVersion: Number(r.data_version),
    byteSize: Number(r.byte_size),
    sourceDeviceId: String(r.source_device_id),
    createdAt: iso(r.created_at)
  };
}

function mapSnapshotFull(r: Record<string, unknown>): SnapshotWithCiphertext {
  return { ...mapSnapshotMeta(r), nonceB64: String(r.nonce_b64), ciphertext: r.ciphertext as Buffer };
}
