-- Qloud Settings schema v1 (not yet deployed anywhere, so edited in place; add 002_*.sql for future changes).

CREATE TABLE IF NOT EXISTS accounts (
  uuid TEXT PRIMARY KEY,
  username TEXT NOT NULL,
  -- sha256 hex of the client's recovery verifier (contract §4). The verifier itself is never stored.
  recovery_verifier_hash TEXT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS devices (
  id TEXT PRIMARY KEY,
  account_uuid TEXT NOT NULL REFERENCES accounts(uuid) ON DELETE CASCADE,
  device_name TEXT NOT NULL,
  x25519_pub_b64 TEXT NOT NULL,
  refresh_token_hash TEXT NOT NULL,
  trust TEXT NOT NULL DEFAULT 'pending' CHECK (trust IN ('trusted', 'pending')),
  wrapped_vault_key JSONB NULL,
  revoked BOOLEAN NOT NULL DEFAULT FALSE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  last_seen_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_devices_account ON devices(account_uuid);
CREATE UNIQUE INDEX IF NOT EXISTS idx_devices_refresh ON devices(refresh_token_hash);

-- Single-use auth challenge nonces, shared across API replicas.
CREATE TABLE IF NOT EXISTS auth_nonces (
  nonce TEXT PRIMARY KEY,
  expires_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE IF NOT EXISTS device_links (
  link_id TEXT PRIMARY KEY,
  code TEXT UNIQUE NOT NULL,
  device_name TEXT NOT NULL,
  x25519_pub_b64 TEXT NOT NULL,
  poll_secret_hash TEXT NOT NULL,
  status TEXT NOT NULL DEFAULT 'pending' CHECK (status IN ('pending', 'approved', 'consumed')),
  account_uuid TEXT NULL REFERENCES accounts(uuid) ON DELETE CASCADE,
  wrapped_vault_key JSONB NULL,
  expires_at TIMESTAMPTZ NOT NULL,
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

-- Each snapshot carries its own ciphertext: no cross-snapshot dedup (contract §3), so pruning
-- and account deletion really delete the data.
CREATE TABLE IF NOT EXISTS snapshots (
  account_uuid TEXT NOT NULL REFERENCES accounts(uuid) ON DELETE CASCADE,
  snapshot_id TEXT NOT NULL,
  profile_id TEXT NOT NULL,
  base_snapshot_id TEXT NULL,
  kind TEXT NOT NULL CHECK (kind IN ('full', 'delta')),
  data_version INTEGER NOT NULL,
  nonce_b64 TEXT NOT NULL,
  ciphertext BYTEA NOT NULL,
  byte_size INTEGER NOT NULL,
  source_device_id TEXT NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  PRIMARY KEY (account_uuid, snapshot_id)
);

CREATE INDEX IF NOT EXISTS idx_snapshots_profile ON snapshots(account_uuid, profile_id, created_at DESC);

CREATE TABLE IF NOT EXISTS public_shares (
  share_id TEXT PRIMARY KEY,
  account_uuid TEXT NULL REFERENCES accounts(uuid) ON DELETE CASCADE,
  name TEXT NOT NULL,
  data_version INTEGER NOT NULL,
  settings JSONB NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
