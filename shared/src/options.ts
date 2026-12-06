import type { ApplyMode, KeyRegistry, SettingScope } from './registry.js';

export type OptionsLine =
  | { kind: 'kv'; rawLine: string; key: string; value: string }
  | { kind: 'raw'; rawLine: string };

export interface OptionsDocument {
  lines: OptionsLine[];
  lineEnding: '\n' | '\r\n';
  trailingNewline: boolean;
  valuesByKey: Record<string, string>;
}

export function parseOptions(content: string): OptionsDocument {
  if (content.length === 0) {
    return { lines: [], lineEnding: '\n', trailingNewline: false, valuesByKey: {} };
  }
  const lfIdx = content.indexOf('\n');
  const lineEnding: '\n' | '\r\n' = lfIdx > 0 && content.charAt(lfIdx - 1) === '\r' ? '\r\n' : '\n';
  const trailingNewline = content.endsWith('\n');

  const lines: OptionsLine[] = [];
  const valuesByKey: Record<string, string> = {};
  let lineStart = 0;

  for (let i = 0; i < content.length; i++) {
    if (content.charAt(i) === '\n') {
      const lineEnd = i > lineStart && content.charAt(i - 1) === '\r' ? i - 1 : i;
      const line = parseLine(content.slice(lineStart, lineEnd));
      lines.push(line);
      if (line.kind === 'kv') valuesByKey[line.key] = line.value;
      lineStart = i + 1;
    }
  }
  if (lineStart < content.length) {
    const line = parseLine(content.slice(lineStart));
    lines.push(line);
    if (line.kind === 'kv') valuesByKey[line.key] = line.value;
  }

  return { lines, lineEnding, trailingNewline, valuesByKey };
}

function parseLine(rawLine: string): OptionsLine {
  if (rawLine.length === 0) return { kind: 'raw', rawLine };
  const colon = rawLine.indexOf(':');
  if (colon <= 0 || rawLine.startsWith('#')) {
    return { kind: 'raw', rawLine };
  }
  return {
    kind: 'kv',
    rawLine,
    key: rawLine.slice(0, colon),
    value: rawLine.slice(colon + 1)
  };
}

export function writeOptions(doc: OptionsDocument): string {
  if (doc.lines.length === 0) return '';
  const body = doc.lines.map((l) => l.rawLine).join(doc.lineEnding);
  return doc.trailingNewline ? body + doc.lineEnding : body;
}

export function withSetting(doc: OptionsDocument, key: string, value: string): OptionsDocument {
  let lastIdx = -1;
  for (let i = 0; i < doc.lines.length; i++) {
    const line = doc.lines[i];
    if (line.kind === 'kv' && line.key === key) lastIdx = i;
  }
  const replacement: OptionsLine = { kind: 'kv', rawLine: `${key}:${value}`, key, value };
  const lines = doc.lines.slice();
  if (lastIdx >= 0) {
    lines[lastIdx] = replacement;
  } else {
    lines.push(replacement);
  }
  return {
    lines,
    lineEnding: doc.lineEnding,
    trailingNewline: doc.trailingNewline,
    valuesByKey: { ...doc.valuesByKey, [key]: value }
  };
}

export function withoutSetting(doc: OptionsDocument, key: string): OptionsDocument {
  if (!Object.prototype.hasOwnProperty.call(doc.valuesByKey, key)) return doc;
  const lines = doc.lines.filter((l) => !(l.kind === 'kv' && l.key === key));
  const valuesByKey = { ...doc.valuesByKey };
  delete valuesByKey[key];
  return { lines, lineEnding: doc.lineEnding, trailingNewline: doc.trailingNewline, valuesByKey };
}

export interface SettingChange {
  type: 'added' | 'modified' | 'removed';
  key: string;
  oldValue: string | null;
  newValue: string | null;
  scope: SettingScope;
  applyMode: ApplyMode;
}

export function diffOptions(
  before: OptionsDocument,
  after: OptionsDocument,
  registry: KeyRegistry,
  scopes: SettingScope[],
  overrides: Record<string, SettingScope> = {}
): SettingChange[] {
  const scopeSet = new Set(scopes);
  const allKeys = Array.from(new Set([...Object.keys(before.valuesByKey), ...Object.keys(after.valuesByKey)])).sort();
  const changes: SettingChange[] = [];

  for (const key of allKeys) {
    const scope = registry.effectiveScope(key, overrides);
    if (scope === 'never_sync' || !scopeSet.has(scope)) continue;
    const oldVal = before.valuesByKey[key] ?? null;
    const newVal = after.valuesByKey[key] ?? null;
    if (oldVal === newVal) continue;
    const applyMode = registry.applyMode(key);
    if (oldVal === null) {
      changes.push({ type: 'added', key, oldValue: null, newValue: newVal, scope, applyMode });
    } else if (newVal === null) {
      changes.push({ type: 'removed', key, oldValue: oldVal, newValue: null, scope, applyMode });
    } else {
      changes.push({ type: 'modified', key, oldValue: oldVal, newValue: newVal, scope, applyMode });
    }
  }
  return changes;
}

export interface MergeConflict {
  key: string;
  baseValue: string | null;
  localValue: string | null;
  remoteValue: string | null;
  scope: SettingScope;
}

export interface MergeResult {
  mergedDocument: OptionsDocument;
  appliedChanges: SettingChange[];
  conflicts: MergeConflict[];
  rejectedRemoteKeys: Record<string, string>;
}

export function threeWayMerge(
  base: OptionsDocument,
  local: OptionsDocument,
  remote: OptionsDocument,
  registry: KeyRegistry,
  scopes: SettingScope[],
  overrides: Record<string, SettingScope> = {}
): MergeResult {
  const scopeSet = new Set(scopes);
  const allKeys = Array.from(
    new Set([
      ...Object.keys(base.valuesByKey),
      ...Object.keys(local.valuesByKey),
      ...Object.keys(remote.valuesByKey)
    ])
  ).sort();

  let merged = local;
  const appliedChanges: SettingChange[] = [];
  const conflicts: MergeConflict[] = [];
  const rejectedRemoteKeys: Record<string, string> = {};

  for (const key of allKeys) {
    const scope = registry.effectiveScope(key, overrides);
    if (scope === 'never_sync' || !scopeSet.has(scope)) continue;

    const baseVal = base.valuesByKey[key] ?? null;
    const localVal = local.valuesByKey[key] ?? null;
    const remoteVal = remote.valuesByKey[key] ?? null;

    if (baseVal === remoteVal || localVal === remoteVal) continue;

    if (baseVal === localVal) {
      if (remoteVal === null) {
        merged = withoutSetting(merged, key);
        appliedChanges.push({
          type: 'removed',
          key,
          oldValue: localVal,
          newValue: null,
          scope,
          applyMode: registry.applyMode(key)
        });
      } else {
        const validation = registry.validate(key, remoteVal);
        if (!validation.valid) {
          rejectedRemoteKeys[key] = validation.reason ?? 'Invalid value';
          continue;
        }
        merged = withSetting(merged, key, remoteVal);
        appliedChanges.push({
          type: localVal === null ? 'added' : 'modified',
          key,
          oldValue: localVal,
          newValue: remoteVal,
          scope,
          applyMode: registry.applyMode(key)
        });
      }
    } else {
      conflicts.push({ key, baseValue: baseVal, localValue: localVal, remoteValue: remoteVal, scope });
    }
  }

  return { mergedDocument: merged, appliedChanges, conflicts, rejectedRemoteKeys };
}
