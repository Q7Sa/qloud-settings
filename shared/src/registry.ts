export type SettingScope = 'global' | 'per_device' | 'per_version' | 'never_sync';
export type ValueType = 'boolean' | 'integer' | 'double' | 'string' | 'enum' | 'json_array' | 'keybind';
export type ApplyMode = 'live' | 'resource_reload' | 'restart_required' | 'never_apply';

export interface KeyDefinition {
  scope: SettingScope;
  type: ValueType;
  min?: number;
  max?: number;
  allowedValues?: string[];
  applyMode: ApplyMode;
  aliases?: string[];
}

export interface PrefixRule extends KeyDefinition {
  prefix: string;
}

export interface OptionsKeysRegistryJson {
  schemaVersion: number;
  prefixRules?: PrefixRule[];
  keys: Record<string, KeyDefinition>;
}

export type SupportTier = 'golden' | 'silver' | 'dirt';
export type GoldenControlType = 'toggle' | 'slider' | 'enum' | 'number';

export interface GoldenControl {
  section: string;
  keyPath: string;
  label: string;
  description?: string;
  type: GoldenControlType;
  options?: string[];
  min?: number;
  max?: number;
  step?: number;
  defaultValue?: string;
}

export interface KnownModEntry {
  name: string;
  tier: SupportTier;
  configPath?: string;
  format?: string;
  stripKeys?: string[];
  description?: string;
  reason?: string;
  controls?: GoldenControl[];
}

export interface KnownModsRegistryJson {
  schemaVersion: number;
  secretKeyPatterns: string[];
  blockedPaths: string[];
  blockedExtensions: string[];
  mods: Record<string, KnownModEntry>;
}

export interface ValidationResult {
  valid: boolean;
  reason?: string;
}

export const MAX_VALUE_LENGTH = 8192;
export const MAX_KEYBIND_LENGTH = 256;

export function stripOuterQuotes(rawValue: string): string {
  if (rawValue.length >= 2 && rawValue.startsWith('"') && rawValue.endsWith('"')) {
    return rawValue.slice(1, -1);
  }
  return rawValue;
}

export class KeyRegistry {
  readonly schemaVersion: number;
  readonly prefixRules: PrefixRule[];
  readonly keys: Record<string, KeyDefinition>;
  private readonly aliasToCanonical = new Map<string, string>();

  constructor(data: OptionsKeysRegistryJson) {
    this.schemaVersion = data.schemaVersion;
    this.prefixRules = data.prefixRules ?? [];
    this.keys = data.keys;
    for (const [canonical, def] of Object.entries(this.keys)) {
      for (const alias of def.aliases ?? []) {
        this.aliasToCanonical.set(alias, canonical);
      }
    }
  }

  canonicalKey(key: string): string {
    return this.aliasToCanonical.get(key) ?? key;
  }

  resolveDefinition(key: string): KeyDefinition | undefined {
    if (!key) return undefined;
    const canonical = this.canonicalKey(key);
    if (Object.prototype.hasOwnProperty.call(this.keys, canonical)) {
      return this.keys[canonical];
    }
    for (const rule of this.prefixRules) {
      if (canonical.startsWith(rule.prefix) && canonical.length > rule.prefix.length) {
        return rule;
      }
    }
    return undefined;
  }

  effectiveScope(key: string, overrides: Record<string, SettingScope> = {}): SettingScope {
    const canonical = this.canonicalKey(key);
    if (Object.prototype.hasOwnProperty.call(overrides, canonical)) {
      return overrides[canonical];
    }
    return this.resolveDefinition(canonical)?.scope ?? 'never_sync';
  }

  applyMode(key: string): ApplyMode {
    return this.resolveDefinition(key)?.applyMode ?? 'never_apply';
  }

  validate(key: string, rawValue: string): ValidationResult {
    if (!key) return { valid: false, reason: 'Key must not be empty' };
    if (rawValue === undefined || rawValue === null) {
      return { valid: false, reason: `Value must not be null for key ${key}` };
    }
    if (rawValue.length > MAX_VALUE_LENGTH) {
      return { valid: false, reason: `Value exceeds max length for key ${key}` };
    }
    for (let i = 0; i < rawValue.length; i++) {
      const code = rawValue.charCodeAt(i);
      if (code === 0x0d || code === 0x0a || code === 0x00 || (code < 0x20 && code !== 0x09)) {
        return { valid: false, reason: `Value contains disallowed control characters for key ${key}` };
      }
    }
    const def = this.resolveDefinition(key);
    if (!def) {
      return { valid: false, reason: `Unknown key: ${key}` };
    }
    switch (def.type) {
      case 'boolean':
        return rawValue === 'true' || rawValue === 'false'
          ? { valid: true }
          : { valid: false, reason: `Expected boolean for ${key}` };
      case 'integer': {
        if (rawValue.trim() !== rawValue || !/^-?\d+$/.test(rawValue)) {
          return { valid: false, reason: `Invalid integer for ${key}` };
        }
        const n = Number(rawValue);
        if (!Number.isSafeInteger(n)) {
          return { valid: false, reason: `Out-of-range integer for ${key}` };
        }
        if (def.min !== undefined && n < def.min) return { valid: false, reason: `Below min for ${key}` };
        if (def.max !== undefined && n > def.max) return { valid: false, reason: `Above max for ${key}` };
        return { valid: true };
      }
      case 'double': {
        if (rawValue.trim() !== rawValue || rawValue.length === 0) {
          return { valid: false, reason: `Invalid double for ${key}` };
        }
        const n = Number(rawValue);
        if (!Number.isFinite(n)) {
          return { valid: false, reason: `Non-finite double for ${key}` };
        }
        if (def.min !== undefined && n < def.min) return { valid: false, reason: `Below min for ${key}` };
        if (def.max !== undefined && n > def.max) return { valid: false, reason: `Above max for ${key}` };
        return { valid: true };
      }
      case 'enum': {
        if (def.allowedValues && def.allowedValues.length > 0) {
          const comparable = stripOuterQuotes(rawValue);
          if (!def.allowedValues.includes(comparable)) {
            return { valid: false, reason: `Invalid enum value for ${key}` };
          }
        }
        return { valid: true };
      }
      case 'json_array':
        try {
          const parsed = JSON.parse(rawValue);
          return Array.isArray(parsed) ? { valid: true } : { valid: false, reason: `Expected JSON array for ${key}` };
        } catch {
          return { valid: false, reason: `Invalid JSON array for ${key}` };
        }
      case 'keybind':
        return rawValue.length > 0 && rawValue.length <= MAX_KEYBIND_LENGTH
          ? { valid: true }
          : { valid: false, reason: `Invalid keybind length for ${key}` };
      case 'string':
        return { valid: true };
    }
  }
}
