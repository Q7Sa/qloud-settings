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

export const AuthVerifyRequestSchema = z.object({
  uuid: z.string().regex(/^[0-9a-fA-F-]{32,36}$/),
  username: z.string().min(1).max(32),
  nonce: z.string().min(8).max(128),
  deviceName: z.string().min(1).max(64),
  x25519PubB64: z.string().min(32).max(128)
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

export const PutSnapshotRequestSchema = z.object({
  baseSnapshotId: z.string().nullable().optional(),
  kind: z.enum(['full', 'delta']),
  nonceB64: z.string().min(12).max(64),
  ciphertextB64: z.string().min(4).max(750_000),
  aad: z.string().min(1).max(256),
  contentHash: z.string().regex(/^[0-9a-f]{64}$/),
  size: z.number().int().positive().max(524_288),
  profileName: z.string().min(1).max(64).optional()
});

export const CreatePublicShareSchema = z.object({
  name: z.string().min(1).max(64),
  dataVersion: z.number().int().nonnegative(),
  settings: z.record(z.string().max(128), z.string().max(4096))
});
