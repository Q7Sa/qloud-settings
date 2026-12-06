import { describe, expect, it } from 'vitest';
import { readdirSync, readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  diffOptions,
  KeyRegistry,
  parseOptions,
  threeWayMerge,
  writeOptions,
  type KnownModsRegistryJson,
  type OptionsKeysRegistryJson,
  type SettingScope
} from '../src/index.js';

const here = path.dirname(fileURLToPath(import.meta.url));
const repoRoot = path.resolve(here, '../..');
const registryData = JSON.parse(
  readFileSync(path.join(repoRoot, 'registry/options-keys.json'), 'utf8')
) as OptionsKeysRegistryJson;
const knownModsData = JSON.parse(
  readFileSync(path.join(repoRoot, 'registry/known-mods.json'), 'utf8')
) as KnownModsRegistryJson;
const registry = new KeyRegistry(registryData);

describe('options.txt lossless parser and registry', () => {
  it('round-trips every fixture file byte-for-byte', () => {
    const optionsDir = path.join(repoRoot, 'fixtures/options');
    for (const file of readdirSync(optionsDir)) {
      const original = readFileSync(path.join(optionsDir, file), 'utf8');
      const parsed = parseOptions(original);
      expect(writeOptions(parsed)).toBe(original);
    }
  });

  it('validates all version fixtures cleanly and rejects adversarial values', () => {
    for (const file of ['1.19.2.txt', '1.20.1.txt', '1.21.1.txt', '1.21.11.txt', '26.1.2.txt', '26.2.txt', '26.3.txt']) {
      const doc = parseOptions(readFileSync(path.join(repoRoot, 'fixtures/options', file), 'utf8'));
      for (const [key, val] of Object.entries(doc.valuesByKey)) {
        const res = registry.validate(key, val);
        expect(res.valid, `${file}: ${key}=${val} -> ${res.reason}`).toBe(true);
      }
    }

    expect(registry.validate('renderDistance', '9999').valid).toBe(false);
    expect(registry.validate('fov', 'NaN').valid).toBe(false);
    expect(registry.validate('lang', 'en_us\nevil:true').valid).toBe(false);

    // 26.x quoted enum values validate when stripped and round-trip verbatim
    expect(registry.validate('inactivityFpsLimit', '"afk"').valid).toBe(true);
    expect(registry.validate('renderClouds', '"true"').valid).toBe(true);
    expect(registry.validate('mainHand', '"right"').valid).toBe(true);
    expect(registry.validate('musicFrequency', '"DEFAULT"').valid).toBe(true);
    expect(registry.validate('inactivityFpsLimit', '"afk').valid).toBe(false);
    expect(registry.validate('mainHand', '"middle"').valid).toBe(false);

    const quotedRaw = 'inactivityFpsLimit:"afk"\nrenderClouds:"true"\nmainHand:"right"\n';
    expect(writeOptions(parseOptions(quotedRaw))).toBe(quotedRaw);

    expect(knownModsData.mods.sodium.tier).toBe('golden');
    expect(knownModsData.mods.kubejs.tier).toBe('dirt');
  });

  it('matches Java core on shared diff-cases.json', () => {
    const raw = JSON.parse(readFileSync(path.join(repoRoot, 'fixtures/diff-cases.json'), 'utf8')) as {
      cases: Array<{
        name: string;
        scopes: SettingScope[];
        before: string;
        after: string;
        expectedChanges: Array<{ type: string; key: string; oldValue: string | null; newValue: string | null; scope: string }>;
      }>;
    };

    for (const tc of raw.cases) {
      const actual = diffOptions(parseOptions(tc.before), parseOptions(tc.after), registry, tc.scopes);
      expect(actual.length, tc.name).toBe(tc.expectedChanges.length);
      tc.expectedChanges.forEach((exp, idx) => {
        expect(actual[idx].type).toBe(exp.type);
        expect(actual[idx].key).toBe(exp.key);
        expect(actual[idx].oldValue).toBe(exp.oldValue);
        expect(actual[idx].newValue).toBe(exp.newValue);
        expect(actual[idx].scope).toBe(exp.scope);
      });
    }
  });

  it('matches Java core on shared merge-cases.json', () => {
    const raw = JSON.parse(readFileSync(path.join(repoRoot, 'fixtures/merge-cases.json'), 'utf8')) as {
      cases: Array<{
        name: string;
        scopes: SettingScope[];
        base: string;
        local: string;
        remote: string;
        expectedValues: Record<string, string>;
        expectedConflicts: Array<{
          key: string;
          baseValue: string | null;
          localValue: string | null;
          remoteValue: string | null;
          scope: string;
        }>;
      }>;
    };

    for (const tc of raw.cases) {
      const res = threeWayMerge(parseOptions(tc.base), parseOptions(tc.local), parseOptions(tc.remote), registry, tc.scopes);
      for (const [k, v] of Object.entries(tc.expectedValues)) {
        expect(res.mergedDocument.valuesByKey[k], `${tc.name}:${k}`).toBe(v);
      }
      expect(res.conflicts.length, tc.name).toBe(tc.expectedConflicts.length);
      tc.expectedConflicts.forEach((exp, idx) => {
        expect(res.conflicts[idx]).toEqual(exp);
      });
    }
  });
});
