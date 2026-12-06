import { readFileSync } from 'node:fs';
import path from 'node:path';
import { describe, expect, it } from 'vitest';
import { newSnapshotId, PROFILE_ID_PATTERN, recoveryVerifier, SNAPSHOT_ID_PATTERN, snapshotAad } from '../src/index.js';

const vectors = JSON.parse(readFileSync(path.resolve(__dirname, '../../fixtures/crypto-vectors.json'), 'utf8'));

describe('cross-language contract vectors (fixtures/crypto-vectors.json)', () => {
  it('recovery verifier matches', async () => {
    expect(await recoveryVerifier(Buffer.from(vectors.vaultKeyHex, 'hex'))).toBe(vectors.recoveryVerifierB64);
  });
  it('snapshot AAD matches', () => {
    for (const v of vectors.aad) expect(snapshotAad(v)).toBe(v.expected);
  });
  it('id patterns match the server', () => {
    expect(SNAPSHOT_ID_PATTERN.source).toBe(vectors.snapshotIdPattern);
    expect(PROFILE_ID_PATTERN.source).toBe(vectors.profileIdPattern);
    expect(newSnapshotId()).toMatch(SNAPSHOT_ID_PATTERN);
  });
});
