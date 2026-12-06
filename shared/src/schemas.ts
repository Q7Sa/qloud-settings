import { z } from 'zod';

export const ServiceManifestSchema = z.object({
  schema: z.number().int().positive(),
  serial: z.number().int().nonnegative(),
  issued: z.string().datetime(),
  expires: z.string().datetime(),
  api: z.array(z.string().url()).min(1),
  web: z.string().url().optional(),
  status: z.enum(['ok', 'read-only', 'maintenance', 'uploads-paused']),
  message: z.string().nullable().optional(),
  minModVersion: z.string().optional(),
  donateUrl: z.string().url().optional(),
  registryUrl: z.string().url().optional(),
  registrySha256: z.string().optional(),
  nextPrimaryPublicKey: z.string().optional()
});
export type ServiceManifest = z.infer<typeof ServiceManifestSchema>;

const Base64_32Bytes = z.string().regex(/^[A-Za-z0-9+/]{43}=$/, 'expected base64 of 32 bytes');

export const AuthVerifyRequestSchema = z.object({
  uuid: z.string().regex(/^[0-9a-fA-F-]{32,36}$/),
  username: z.string().min(1).max(32),
  nonce: z.string().min(8).max(128),
  deviceName: z.string().min(1).max(64),
  x25519PubB64: z.string().min(32).max(128),
  /** Required when the account is new (first device); ignored otherwise. See contract §4. */
  recoveryVerifierB64: Base64_32Bytes.optional()
});

export const RecoverRequestSchema = z.object({
  recoveryVerifierB64: Base64_32Bytes
});

export const AuthRefreshRequestSchema = z.object({
  refreshToken: z.string().min(16).max(512)
});

export const LinkRequestSchema = z.object({
  deviceName: z.string().min(1).max(64),
  x25519PubB64: z.string().min(32).max(128)
});

export const WrappedVaultKeySchema = z.object({
  ephemeralPubB64: z.string().min(32).max(128),
  nonceB64: z.string().min(12).max(64),
  ciphertextB64: z.string().min(16).max(256)
});

export const LinkApproveSchema = z.object({
  code: z.string().min(4).max(16),
  wrappedVaultKey: WrappedVaultKeySchema
});

export const DeviceRenameSchema = z.object({
  deviceName: z.string().min(1).max(64)
});

export const DeviceApproveSchema = z.object({
  wrappedVaultKey: WrappedVaultKeySchema
});

export const SNAPSHOT_ID_PATTERN = /^snap_[0-9a-f]{32}$/;
export const PROFILE_ID_PATTERN = /^[a-z0-9_-]{1,64}$/;
export const SnapshotIdSchema = z.string().regex(SNAPSHOT_ID_PATTERN);
export const ProfileIdSchema = z.string().regex(PROFILE_ID_PATTERN);

export const PutSnapshotRequestSchema = z.object({
  snapshotId: SnapshotIdSchema,
  baseSnapshotId: SnapshotIdSchema.nullable(),
  kind: z.enum(['full', 'delta']),
  dataVersion: z.number().int().nonnegative(),
  nonceB64: z.string().regex(/^[A-Za-z0-9+/]{16}$/, 'expected base64 of a 12-byte nonce'),
  ciphertextB64: z.string().min(4).max(750_000),
  profileName: z.string().min(1).max(64).optional()
});

/**
 * AAD that binds a snapshot's ciphertext to its metadata (contract §3).
 * Clients rebuild this from the metadata they expect and never trust an AAD string from the server.
 */
export function snapshotAad(params: {
  profileId: string;
  snapshotId: string;
  baseSnapshotId: string | null;
  dataVersion: number;
}): string {
  return `qloud:v1:${params.profileId}:${params.snapshotId}:${params.baseSnapshotId ?? 'root'}:${params.dataVersion}`;
}

export const CreatePublicShareSchema = z.object({
  name: z.string().min(1).max(64),
  dataVersion: z.number().int().nonnegative(),
  settings: z.record(z.string().max(128), z.string().max(4096))
});
