<script lang="ts">
  import { fly, fade } from 'svelte/transition';
  import {
    createDemoState,
    generateEncryptedBackupBundle,
    keyRegistry,
    knownModsRegistry,
    pollBrowserLink,
    startBrowserLink,
    type VaultState
  } from '$lib/vault';
  import { diffOptions, parseOptions, type SettingScope } from '@qloud/shared';

  let vault: VaultState = $state(createDemoState());
  let activeTab: 'profiles' | 'settings' | 'mods' | 'devices' = $state('profiles');
  let modFilter: 'all' | 'golden' | 'silver' | 'dirt' = $state('all');
  let selectedGoldenModId = $state('sodium');
  let searchQuery = $state('');
  let statusBanner = $state<string | null>(null);
  let compareSnapshotIdx = $state(1);

  const activeProfile = $derived(
    vault.profiles.find((p) => p.id === vault.activeProfileId) ?? vault.profiles[0]
  );

  const settingKeys = $derived(
    Object.keys(activeProfile.settings)
      .filter((k) => k.toLowerCase().includes(searchQuery.toLowerCase()))
      .sort()
  );

  const diffItems = $derived.by(() => {
    const snaps = activeProfile.snapshots;
    if (snaps.length < 2) return [];
    const latest = snaps[0];
    const older = snaps[Math.min(compareSnapshotIdx, snaps.length - 1)];
    const toDoc = (m: Record<string, string>) =>
      parseOptions(Object.entries(m).map(([k, v]) => `${k}:${v}`).join('\n') + '\n');
    return diffOptions(
      toDoc(older.settings),
      toDoc(latest.settings),
      keyRegistry,
      ['global', 'per_device', 'per_version'],
      activeProfile.scopeOverrides
    );
  });

  const modEntries = $derived.by(() => {
    const curated = Object.entries(knownModsRegistry.mods).map(([id, m]) => ({ id, ...m }));
    const sampleSilver = [
      {
        id: 'appleskin-silver-demo',
        name: 'EMI (Recipe Viewer)',
        tier: 'silver' as const,
        configPath: 'config/emi.css / keybinds',
        description: 'Automatic Silver-tier support for keybinds and safe text config files.',
        reason: 'Text config detected automatically'
      }
    ];
    const all = [...curated, ...sampleSilver];
    return modFilter === 'all' ? all : all.filter((m) => m.tier === modFilter);
  });

  function notify(msg: string) {
    statusBanner = msg;
    setTimeout(() => {
      if (statusBanner === msg) statusBanner = null;
    }, 3500);
  }

  function updateSettingValue(key: string, value: string) {
    const check = keyRegistry.validate(key, value);
    if (!check.valid) {
      notify(`Rejected ${key}: ${check.reason}`);
      return;
    }
    activeProfile.settings = { ...activeProfile.settings, [key]: value };
    notify(`Updated ${key} locally (ready to push to game).`);
  }

  function setScopeOverride(key: string, scope: SettingScope) {
    activeProfile.scopeOverrides = { ...activeProfile.scopeOverrides, [key]: scope };
    notify(`Scope for ${key} set to ${scope}.`);
  }

  function restoreSnapshot(snapId: string) {
    const snap = activeProfile.snapshots.find((s) => s.snapshotId === snapId);
    if (!snap) return;
    activeProfile.settings = { ...activeProfile.settings, ...snap.settings };
    notify(`Restored snapshot ${snapId} into ${activeProfile.name}.`);
  }

  function pushToGame() {
    const newSnapId = `snap_${Date.now()}`;
    activeProfile.snapshots = [
      {
        snapshotId: newSnapId,
        createdAt: new Date().toISOString(),
        summary: 'Edited on Web Dashboard',
        settings: { ...activeProfile.settings }
      },
      ...activeProfile.snapshots
    ].slice(0, 50);
    notify(`Saved snapshot ${newSnapId} & queued live SSE toast to Minecraft.`);
  }

  async function beginLink() {
    try {
      const res = await startBrowserLink(vault.apiUrl);
      vault.linkCode = res.code;
      vault.linkId = res.linkId;
      vault.linkFingerprint = res.fingerprint;
      notify(`Approve code ${res.code} in-game!`);
    } catch (e) {
      notify(`Could not reach ${vault.apiUrl} (${(e as Error).message}). Staying in Demo Mode.`);
    }
  }

  async function checkLink() {
    if (!vault.linkId) return;
    try {
      const res = await pollBrowserLink(vault.apiUrl, vault.linkId);
      if (res.approved && res.deviceToken && res.vaultKeyB64) {
        vault.mode = 'live';
        vault.deviceToken = res.deviceToken;
        vault.vaultKeyB64 = res.vaultKeyB64;
        vault.linkCode = null;
        notify('Browser linked & vault unlocked via X25519!');
      } else {
        notify('Waiting for approval inside Minecraft...');
      }
    } catch (e) {
      notify(`Link check failed: ${(e as Error).message}`);
    }
  }

  async function exportData(encrypted: boolean) {
    const text = encrypted
      ? await generateEncryptedBackupBundle(vault)
      : JSON.stringify(vault.profiles, null, 2);
    const blob = new Blob([text], { type: 'application/json' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = encrypted ? 'qloud-encrypted-export.json' : 'qloud-decrypted-export.json';
    a.click();
    URL.revokeObjectURL(url);
    notify(encrypted ? 'Downloaded encrypted vault export.' : 'Downloaded decrypted JSON export.');
  }

  function revokeDevice(id: string) {
    vault.devices = vault.devices.filter((d) => d.id !== id);
    notify(`Revoked device ${id}.`);
  }
</script>

{#if statusBanner}
  <div
    class="card"
    transition:fly={{ y: -10, duration: 200 }}
    style="margin-bottom: 16px; border-color: var(--teal); background: rgba(13, 148, 136, 0.16);"
  >
    {statusBanner}
  </div>
{/if}

<div class="tabs">
  <button class="tab-btn" class:active={activeTab === 'profiles'} onclick={() => (activeTab = 'profiles')}>
    Profiles &amp; Diff
  </button>
  <button class="tab-btn" class:active={activeTab === 'settings'} onclick={() => (activeTab = 'settings')}>
    Settings &amp; Scopes
  </button>
  <button class="tab-btn" class:active={activeTab === 'mods'} onclick={() => (activeTab = 'mods')}>
    Mods (Golden / Silver / Dirt)
  </button>
  <button class="tab-btn" class:active={activeTab === 'devices'} onclick={() => (activeTab = 'devices')}>
    Devices &amp; Security
  </button>
</div>

{#if activeTab === 'profiles'}
  <div class="grid-2" in:fade={{ duration: 180 }}>
    <div class="card">
      <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 12px;">
        <h2 style="margin: 0; font-size: 1.1rem;">Profiles</h2>
        <button class="btn btn-primary" onclick={pushToGame}>Push Update to Game</button>
      </div>
      <div style="display: grid; gap: 10px;">
        {#each vault.profiles as prof (prof.id)}
          <div
            class="card"
            style="padding: 12px; border-color: {prof.id === vault.activeProfileId ? 'var(--accent)' : 'var(--border)'};"
          >
            <div style="display: flex; justify-content: space-between; align-items: center;">
              <div>
                <strong>{prof.name}</strong>
                <div class="muted">MC Data v{prof.dataVersion} · {Object.keys(prof.settings).length} keys · {prof.snapshots.length} snapshots</div>
              </div>
              <button class="btn" onclick={() => (vault.activeProfileId = prof.id)}>
                {prof.id === vault.activeProfileId ? 'Selected' : 'Select'}
              </button>
            </div>
          </div>
        {/each}
      </div>

      <h3 style="margin: 18px 0 10px; font-size: 0.98rem;">Snapshot History — {activeProfile.name}</h3>
      <div style="display: grid; gap: 8px;">
        {#each activeProfile.snapshots as snap, i (snap.snapshotId)}
          <div class="diff-row" style="border-left-color: var(--accent); align-items: center;">
            <div>
              <div><strong>{snap.summary}</strong></div>
              <div class="muted">{snap.snapshotId} · {snap.createdAt}</div>
            </div>
            <div style="display: flex; gap: 6px;">
              {#if i > 0}
                <button class="btn" onclick={() => (compareSnapshotIdx = i)}>Diff</button>
              {/if}
              <button class="btn" onclick={() => restoreSnapshot(snap.snapshotId)}>Restore</button>
            </div>
          </div>
        {/each}
      </div>
    </div>

    <div class="card">
      <h2 style="margin: 0 0 8px; font-size: 1.1rem;">Visual Snapshot Diff</h2>
      <p class="muted" style="margin-top: 0;">Comparing latest snapshot vs selected history point.</p>
      {#if diffItems.length === 0}
        <p class="muted">No differences between selected snapshots (or fewer than 2 snapshots).</p>
      {:else}
        <div style="display: grid; gap: 8px;">
          {#each diffItems as item (item.key)}
            <div class="diff-row diff-{item.type}">
              <div>
                <code>{item.key}</code>
                <div class="muted">{item.oldValue ?? '∅'} → {item.newValue ?? '∅'}</div>
              </div>
              <span class="badge badge-silver">{item.applyMode}</span>
            </div>
          {/each}
        </div>
      {/if}
    </div>
  </div>
{:else if activeTab === 'settings'}
  <div class="card" in:fade={{ duration: 180 }}>
    <div style="display: flex; justify-content: space-between; align-items: center; gap: 12px; flex-wrap: wrap; margin-bottom: 14px;">
      <div>
        <h2 style="margin: 0; font-size: 1.1rem;">Per-Key Settings &amp; Scope Editor — {activeProfile.name}</h2>
        <div class="muted">Every key is validated against the canonical registry before saving.</div>
      </div>
      <input class="input" style="max-width: 260px;" placeholder="Filter keys (e.g. fov, key_, sound)..." bind:value={searchQuery} />
    </div>

    <div style="display: grid; gap: 8px;">
      {#each settingKeys as key (key)}
        {@const scope = keyRegistry.effectiveScope(key, activeProfile.scopeOverrides)}
        <div class="diff-row" style="align-items: center; border-left-color: {scope === 'global' ? 'var(--teal)' : 'var(--amber)'};">
          <div style="min-width: 210px;">
            <code>{key}</code>
            <div class="muted">apply: {keyRegistry.applyMode(key)}</div>
          </div>
          <input
            class="input"
            style="max-width: 220px;"
            value={activeProfile.settings[key]}
            onchange={(e) => updateSettingValue(key, (e.currentTarget as HTMLInputElement).value)}
          />
          <select
            style="max-width: 160px;"
            value={scope}
            onchange={(e) => setScopeOverride(key, (e.currentTarget as HTMLSelectElement).value as SettingScope)}
          >
            <option value="global">Global (Portable)</option>
            <option value="per_device">Per-Device</option>
            <option value="per_version">Per-Version</option>
            <option value="never_sync">Never Sync</option>
          </select>
        </div>
      {/each}
    </div>
  </div>
{:else if activeTab === 'mods'}
  <div in:fade={{ duration: 180 }}>
    <div class="card" style="margin-bottom: 16px; display: flex; justify-content: space-between; align-items: center; flex-wrap: wrap; gap: 12px;">
      <div>
        <h2 style="margin: 0; font-size: 1.1rem;">Three-Tier Mod Compatibility</h2>
        <div class="muted">Golden = Owner-curated custom controls · Silver = Automatic standard configs/keybinds · Dirt = Incompatible</div>
      </div>
      <div style="display: flex; gap: 8px; flex-wrap: wrap;">
        <button class="btn" class:btn-primary={modFilter === 'all'} onclick={() => (modFilter = 'all')}>All</button>
        <button class="btn" class:btn-primary={modFilter === 'golden'} onclick={() => (modFilter = 'golden')}>Golden</button>
        <button class="btn" class:btn-primary={modFilter === 'silver'} onclick={() => (modFilter = 'silver')}>Silver</button>
        <button class="btn" class:btn-primary={modFilter === 'dirt'} onclick={() => (modFilter = 'dirt')}>Dirt</button>
      </div>
    </div>

    <div class="grid-3" style="margin-bottom: 18px;">
      {#each modEntries as mod (mod.id)}
        <div class="card">
          <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 8px;">
            <strong>{mod.name}</strong>
            <span class="badge badge-{mod.tier}">{mod.tier}</span>
          </div>
          <p class="muted" style="margin: 0 0 12px;">{mod.description || mod.reason}</p>
          {#if mod.tier === 'golden'}
            <button class="btn btn-primary" onclick={() => (selectedGoldenModId = mod.id)}>
              Open Custom Controls
            </button>
          {:else if mod.tier === 'silver'}
            <span class="muted">Config: <code>{mod.configPath ?? 'auto-detected'}</code></span>
          {:else}
            <span class="muted" style="color: #fdba74;">Blocked for safety / non-standard storage</span>
          {/if}
        </div>
      {/each}
    </div>

    {#if knownModsRegistry.mods[selectedGoldenModId]?.controls}
      {@const golden = knownModsRegistry.mods[selectedGoldenModId]}
      <div class="card" style="border-color: rgba(251, 191, 36, 0.5);">
        <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 12px;">
          <div>
            <span class="badge badge-golden">Golden Controls</span>
            <h3 style="margin: 6px 0 0;">{golden.name} — Custom Integrated Editor</h3>
          </div>
          <button class="btn btn-primary" onclick={pushToGame}>Save &amp; Push to Game</button>
        </div>

        <div class="grid-2">
          {#each golden.controls ?? [] as ctrl (ctrl.keyPath)}
            {@const currentVal = activeProfile.goldenValues[selectedGoldenModId]?.[ctrl.keyPath] ?? ctrl.defaultValue ?? ''}
            <div class="card" style="padding: 12px;">
              <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 6px;">
                <strong>{ctrl.label}</strong>
                <span class="muted">{ctrl.section}</span>
              </div>
              <div class="muted" style="margin-bottom: 10px;">{ctrl.description}</div>

              {#if ctrl.type === 'toggle'}
                <button
                  class="btn"
                  class:btn-primary={currentVal === 'true'}
                  onclick={() => {
                    activeProfile.goldenValues[selectedGoldenModId][ctrl.keyPath] = currentVal === 'true' ? 'false' : 'true';
                  }}
                >
                  {currentVal === 'true' ? 'Enabled (ON)' : 'Disabled (OFF)'}
                </button>
              {:else if ctrl.type === 'enum'}
                <select
                  value={currentVal}
                  onchange={(e) => {
                    activeProfile.goldenValues[selectedGoldenModId][ctrl.keyPath] = (e.currentTarget as HTMLSelectElement).value;
                  }}
                >
                  {#each ctrl.options ?? [] as opt}
                    <option value={opt}>{opt}</option>
                  {/each}
                </select>
              {:else}
                <div style="display: flex; gap: 10px; align-items: center;">
                  <input
                    type="range"
                    min={ctrl.min ?? 0}
                    max={ctrl.max ?? 100}
                    step={ctrl.step ?? 1}
                    value={currentVal}
                    oninput={(e) => {
                      activeProfile.goldenValues[selectedGoldenModId][ctrl.keyPath] = (e.currentTarget as HTMLInputElement).value;
                    }}
                    style="flex: 1;"
                  />
                  <code>{currentVal}</code>
                </div>
              {/if}
            </div>
          {/each}
        </div>
      </div>
    {/if}
  </div>
{:else if activeTab === 'devices'}
  <div class="grid-2" in:fade={{ duration: 180 }}>
    <div class="card">
      <h2 style="margin: 0 0 10px; font-size: 1.1rem;">Link This Browser (X25519 E2E)</h2>
      <p class="muted">Zero passwords. Request a one-time code, compare the key fingerprint, and approve inside Minecraft.</p>
      <label class="muted" for="api-url-input">API Endpoint</label>
      <input id="api-url-input" class="input" style="margin: 6px 0 12px;" bind:value={vault.apiUrl} />

      <div style="display: flex; gap: 8px; flex-wrap: wrap;">
        <button class="btn btn-primary" onclick={beginLink}>Request Link Code</button>
        {#if vault.linkCode}
          <button class="btn" onclick={checkLink}>Check Approval</button>
        {/if}
      </div>

      {#if vault.linkCode}
        <div class="card" style="margin-top: 12px; border-color: var(--accent);">
          <div>Code: <strong style="font-size: 1.2rem;">{vault.linkCode}</strong></div>
          <div class="muted">X25519 Fingerprint: <code>{vault.linkFingerprint}</code></div>
        </div>
      {/if}

      <h3 style="margin: 18px 0 10px; font-size: 0.98rem;">Data Portability</h3>
      <div style="display: flex; gap: 8px; flex-wrap: wrap;">
        <button class="btn" onclick={() => exportData(true)}>Export Encrypted Bundle</button>
        <button class="btn" onclick={() => exportData(false)}>Export Decrypted JSON</button>
      </div>
    </div>

    <div class="card">
      <h2 style="margin: 0 0 10px; font-size: 1.1rem;">Linked Devices ({vault.devices.length})</h2>
      <div style="display: grid; gap: 10px;">
        {#each vault.devices as dev (dev.id)}
          <div class="diff-row" style="align-items: center; border-left-color: var(--teal);">
            <div>
              <div><strong>{dev.deviceName}</strong></div>
              <div class="muted">Fingerprint: <code>{dev.fingerprint}</code></div>
            </div>
            <button class="btn btn-danger" onclick={() => revokeDevice(dev.id)}>Revoke</button>
          </div>
        {/each}
      </div>
    </div>
  </div>
{/if}
