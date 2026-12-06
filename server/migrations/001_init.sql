CREATE TABLE IF NOT EXISTS accounts (
  uuid TEXT PRIMARY KEY,
  username TEXT NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS devices (
  id TEXT PRIMARY KEY,
  account_uuid TEXT NOT NULL REFERENCES accounts(uuid) ON DELETE CASCADE,
  device_name TEXT NOT NULL,
  x25519_pub_b64 TEXT NOT NULL,
  refresh_token_hash TEXT NOT NULL,
  revoked BOOLEAN NOT NULL DEFAULT FALSE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  last_seen_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_devices_account ON devices(account_uuid);

CREATE TABLE IF NOT EXISTS device_links (
  link_id TEXT PRIMARY KEY,
  code TEXT UNIQUE NOT NULL,
  device_name TEXT NOT NULL,
  x25519_pub_b64 TEXT NOT NULL,
  status TEXT NOT NULL DEFAULT 'pending',
  account_uuid TEXT NULL REFERENCES accounts(uuid) ON DELETE CASCADE,
  wrapped_vault_key JSONB NULL,
  expires_at TIMESTAMPTZ NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS blobs (
  content_hash TEXT PRIMARY KEY,
  ciphertext BYTEA NOT NULL,
  byte_size INTEGER NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS profiles (
  account_uuid TEXT NOT NULL REFERENCES accounts(uuid) ON DELETE CASCADE,
  profile_id TEXT NOT NULL,
  profile_name TEXT NOT NULL,
  head_snapshot_id TEXT NULL,
  etag TEXT NOT NULL,
  updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  PRIMARY KEY (account_uuid, profile_id)
);

CREATE TABLE IF NOT EXISTS snapshots (
  snapshot_id TEXT PRIMARY KEY,
  account_uuid TEXT NOT NULL REFERENCES accounts(uuid) ON DELETE CASCADE,
  profile_id TEXT NOT NULL,
  base_snapshot_id TEXT NULL,
  kind TEXT NOT NULL,
  nonce_b64 TEXT NOT NULL,
  aad TEXT NOT NULL,
  content_hash TEXT NOT NULL REFERENCES blobs(content_hash),
  byte_size INTEGER NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_snapshots_profile ON snapshots(account_uuid, profile_id, created_at DESC);

CREATE TABLE IF NOT EXISTS public_shares (
  share_id TEXT PRIMARY KEY,
  account_uuid TEXT NULL REFERENCES accounts(uuid) ON DELETE SET NULL,
  name TEXT NOT NULL,
  data_version INTEGER NOT NULL,
  settings JSONB NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
