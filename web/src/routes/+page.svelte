<script lang="ts">
  import { browser } from '$app/environment';
  import { onMount } from 'svelte';
  import { fly, fade } from 'svelte/transition';
  import { ApiError, normalizeApiUrl, subscribeEvents, type SessionTokens } from '$lib/api';
  import {
    approvePendingDeviceLive,
    clearLiveSession,
    createDemoState,
    createInitialState,
    createPublicShareLive,
    deleteAccountLive,
    ensureSnapshotDecrypted,
    exportServerDataLive,
    generateEncryptedBackupBundle,
    keyRegistry,
    knownModsRegistry,
    lockBrowserVault,
    persistLiveSession,
    pollBrowserLink,
    pushProfileLive,
    renameDeviceLive,
    restoreVaultKeyFromIndexedDb,
    revokeDeviceLive,
    startBrowserLink,
    syncFromCloud,
    type VaultState,
    type WebDevice
  } from '$lib/vault';
  import { diffOptions, parseOptions, type SettingScope } from '@qloud/shared';

  let vault: VaultState = $state(createInitialState());
  let activeTab: 'profiles' | 'settings' | 'mods' | 'devices' = $state('profiles');
  let modFilter: 'all' | 'golden' | 'silver' | 'dirt' = $state('all');
  let selectedGoldenModId = $state('sodium');
  let searchQuery = $state('');
  let statusBanner = $state<string | null>(null);
  let compareSnapshotIdx = $state(1);

  let newProfileName = $state('');
  let newSettingKey = $state('');
  let newSettingValue = $state('');
  let lastShareLink = $state<string | null>(null);
  let editingDeviceNames = $state<Record<string, string>>({});
  let approvalRecoveryKeys = $state<Record<string, string>>({});
  let deleteConfirmText = $state('');
  let busyAction = $state(false);

  const isLiveLinked = $derived(
    vault.mode === 'live' && Boolean(vault.deviceToken && vault.refreshToken && vault.vaultUnlocked)
  );

  const activeProfile = $derived(
    vault.profiles.find((p) => p.id === vault.activeProfileId) ?? vault.profiles[0] ?? null
  );

  const settingKeys = $derived.by(() => {
    if (!activeProfile) return [];
    return Object.keys(activeProfile.settings)
      .filter((k) => k.toLowerCase().includes(searchQuery.toLowerCase()))
      .sort();
  });

  const diffItems = $derived.by(() => {
    if (!activeProfile) return [];
    const snaps = activeProfile.snapshots;
    if (snaps.length < 2) return [];
    const latest = snaps[0];
    const older = snaps[Math.min(compareSnapshotIdx, snaps.length - 1)];
    if (!latest.decrypted || !older.decrypted) return [];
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
        name: 'EMI / Generic Keybinds',
        tier: 'silver' as const,
        configPath: 'config/*.json / keybinds',
        description: 'Automatic Silver-tier support for keybinds and safe text config files.',
        reason: 'Standard text config detected automatically'
      }
    ];
    const all = [...curated, ...sampleSilver];
    return modFilter === 'all' ? all : all.filter((m) => m.tier === modFilter);
  });

  const pendingDevicesCount = $derived(vault.devices.filter((d) => d.trust === 'pending').length);

  function notify(msg: string) {
    statusBanner = msg;
    setTimeout(() => {
      if (statusBanner === msg) statusBanner = null;
    }, 4500);
  }

  function applyRotatedTokens(next: SessionTokens) {
    vault.deviceToken = next.deviceToken;
    vault.refreshToken = next.refreshToken;
    persistLiveSession(vault);
  }

  async function refreshFromCloud(force = false) {
    if (!isLiveLinked || vault.syncing) return;
    vault.syncing = true;
    vault.lastSyncError = null;
    try {
      const res = await syncFromCloud(vault, applyRotatedTokens, force);
      vault.profilesEtag = res.etag;
      vault.devices = res.devices;
      if (!res.notModified) {
        vault.profiles = res.profiles;
        if (!vault.profiles.some((p) => p.id === vault.activeProfileId)) {
          vault.activeProfileId = vault.profiles[0]?.id ?? '';
        }
      }
    } catch (e) {
      const msg = (e as Error).message;
      vault.lastSyncError = msg;
      notify(`Cloud sync error: ${msg}`);
    } finally {
      vault.syncing = false;
    }
  }

  onMount(async () => {
    if (vault.mode === 'live' && vault.deviceToken && vault.refreshToken) {
      const hasKey = await restoreVaultKeyFromIndexedDb();
      if (hasKey) {
        vault.vaultUnlocked = true;
        await refreshFromCloud(true);
      } else {
        clearLiveSession();
        vault = createInitialState();
      }
    }
  });

  // Live SSE subscription when linked in live mode
  $effect(() => {
    if (!browser) return;
    const mode = vault.mode;
    const apiUrl = vault.apiUrl;
    const token = vault.deviceToken;
    const unlocked = vault.vaultUnlocked;
    if (mode !== 'live' || !token || !unlocked) return;

    const ac = new AbortController();
    void (async () => {
      try {
        await subscribeEvents(
          apiUrl,
          token,
          (evt) => {
            if (evt.type === 'profile.updated' || evt.type === 'device.approved') {
              void refreshFromCloud(true);
            }
          },
          ac.signal,
          (connected) => {
            vault.sseConnected = connected;
          }
        );
      } catch (err) {
        if (!ac.signal.aborted && err instanceof ApiError && err.status === 401) {
          void refreshFromCloud(true);
        }
      }
    })();

    return () => {
      ac.abort();
      vault.sseConnected = false;
    };
  });

  // Automatic link-code poll loop while waiting for in-game approval
  $effect(() => {
    if (!browser) return;
    if (vault.mode !== 'live' || isLiveLinked || !vault.linkId || !vault.linkPollSecret) return;

    const timer = window.setInterval(() => {
      void checkLink(true);
    }, 2500);

    return () => window.clearInterval(timer);
  });

  function switchToDemoMode() {
    vault = createDemoState();
    lastShareLink = null;
    notify('Switched to Offline Demo Mode (local sample vault, no server calls).');
  }

  async function switchToLiveMode() {
    vault = createInitialState();
    lastShareLink = null;
    if (vault.deviceToken && vault.refreshToken) {
      const hasKey = await restoreVaultKeyFromIndexedDb();
      if (hasKey) {
        vault.vaultUnlocked = true;
        await refreshFromCloud(true);
        return;
      }
      clearLiveSession();
      vault = createInitialState();
    }
    notify('Live Mode active. Request a link code to unlock your cloud vault.');
  }

  async function signOutLive() {
    await lockBrowserVault();
    vault = createInitialState();
    lastShareLink = null;
    notify('Locked this browser and cleared IndexedDB CryptoKey & session tokens.');
  }

  async function beginLink() {
    busyAction = true;
    try {
      const normalized = normalizeApiUrl(vault.apiUrl);
      if (normalized) vault.apiUrl = normalized;
      const res = await startBrowserLink(vault.apiUrl);
      vault.linkCode = res.code;
      vault.linkId = res.linkId;
      vault.linkPollSecret = res.pollSecret;
      vault.linkExpiresAt = res.expiresAt;
      vault.linkFingerprint = res.fingerprint;
      notify(`Code ${res.code} ready! Approve it inside Minecraft's Qloud screen.`);
    } catch (e) {
      notify(`Could not reach ${vault.apiUrl} (${(e as Error).message}).`);
    } finally {
      busyAction = false;
    }
  }

  async function checkLink(silentPending = false) {
    if (!vault.linkId || !vault.linkPollSecret) return;
    try {
      const res = await pollBrowserLink(vault.apiUrl, vault.linkId, vault.linkPollSecret);
      if (res.approved && res.deviceId && res.deviceToken && res.refreshToken) {
        vault.mode = 'live';
        vault.deviceId = res.deviceId;
        vault.deviceToken = res.deviceToken;
        vault.refreshToken = res.refreshToken;
        vault.vaultUnlocked = true;
        vault.linkCode = null;
        vault.linkId = null;
        vault.linkPollSecret = null;
        vault.linkExpiresAt = null;
        persistLiveSession(vault);
        notify('Browser linked & non-extractable vault key stored in IndexedDB! Decrypting...');
        await refreshFromCloud(true);
      } else if (!silentPending) {
        notify('Waiting for approval inside Minecraft...');
      }
    } catch (e) {
      if (e instanceof ApiError && (e.status === 410 || e.status === 404)) {
        vault.linkCode = null;
        vault.linkId = null;
        vault.linkPollSecret = null;
        vault.linkExpiresAt = null;
      }
      notify(`Link check failed: ${(e as Error).message}`);
    }
  }

  function updateSettingValue(key: string, value: string) {
    if (!activeProfile) return;
    const check = keyRegistry.validate(key, value);
    if (!check.valid) {
      notify(`Rejected ${key}: ${check.reason}`);
      return;
    }
    activeProfile.settings = { ...activeProfile.settings, [key]: value };
    notify(`Updated ${key} locally (click Push Update to Game to upload).`);
  }

  function addCustomSettingKey() {
    if (!activeProfile) return;
    const key = newSettingKey.trim();
    const val = newSettingValue.trim();
    if (!key) return;
    const check = keyRegistry.validate(key, val);
    if (!check.valid) {
      notify(`Rejected ${key}: ${check.reason}`);
      return;
    }
    activeProfile.settings = { ...activeProfile.settings, [key]: val };
    newSettingKey = '';
    newSettingValue = '';
    notify(`Added ${key} locally (click Push Update to Game to upload).`);
  }

  function setScopeOverride(key: string, scope: SettingScope) {
    if (!activeProfile) return;
    activeProfile.scopeOverrides = { ...activeProfile.scopeOverrides, [key]: scope };
    notify(`Scope for ${key} set to ${scope} (push to persist).`);
  }

  function setGoldenValue(modId: string, keyPath: string, value: string) {
    if (!activeProfile) return;
    const existing = activeProfile.goldenValues[modId] ?? {};
    activeProfile.goldenValues = {
      ...activeProfile.goldenValues,
      [modId]: { ...existing, [keyPath]: value }
    };
  }

  function createLocalProfile() {
    const raw = newProfileName.trim();
    if (!raw) return;
    const slug = raw
      .toLowerCase()
      .replace(/[^a-z0-9_-]/g, '-')
      .replace(/-+/g, '-')
      .replace(/^-|-$/g, '')
      .slice(0, 64) || 'custom';

    if (vault.profiles.some((p) => p.id === slug)) {
      vault.activeProfileId = slug;
      notify(`Selected existing profile "${slug}".`);
      newProfileName = '';
      return;
    }

    const seedGolden: Record<string, Record<string, string>> = {};
    for (const [modId, mod] of Object.entries(knownModsRegistry.mods)) {
      if (mod.tier === 'golden' && mod.controls) {
        seedGolden[modId] = {};
        for (const c of mod.controls) {
          seedGolden[modId][c.keyPath] = c.defaultValue ?? '';
        }
      }
    }

    vault.profiles = [
      ...vault.profiles,
      {
        id: slug,
        name: raw.slice(0, 64),
        headSnapshotId: null,
        dataVersion: activeProfile?.dataVersion ?? 4850,
        settings: activeProfile ? { ...activeProfile.settings } : { fov: '0.0', autoJump: 'false' },
        scopeOverrides: {},
        modConfigsEnabled: true,
        modConfigs: {},
        modVersions: {},
        goldenValues: seedGolden,
        snapshots: []
      }
    ];
    vault.activeProfileId = slug;
    newProfileName = '';
    notify(`Created profile "${raw}" locally — click Push Update to Game to save & encrypt.`);
  }

  async function selectDiffSnapshot(idx: number) {
    compareSnapshotIdx = idx;
    if (!activeProfile) return;
    const snap = activeProfile.snapshots[idx];
    if (!snap || snap.decrypted || vault.mode !== 'live') return;
    try {
      const decrypted = await ensureSnapshotDecrypted(vault, activeProfile, snap.snapshotId, applyRotatedTokens);
      activeProfile.snapshots = activeProfile.snapshots.map((s) =>
        s.snapshotId === decrypted.snapshotId ? decrypted : s
      );
    } catch (e) {
      notify(`Failed to decrypt snapshot ${snap.snapshotId}: ${(e as Error).message}`);
    }
  }

  async function restoreSnapshot(snapId: string) {
    if (!activeProfile) return;
    let snap = activeProfile.snapshots.find((s) => s.snapshotId === snapId);
    if (!snap) return;

    if (!snap.decrypted && vault.mode === 'live') {
      try {
        snap = await ensureSnapshotDecrypted(vault, activeProfile, snapId, applyRotatedTokens);
        activeProfile.snapshots = activeProfile.snapshots.map((s) =>
          s.snapshotId === snap!.snapshotId ? snap! : s
        );
      } catch (e) {
        notify(`Could not decrypt snapshot ${snapId}: ${(e as Error).message}`);
        return;
      }
    }

    activeProfile.settings = { ...activeProfile.settings, ...snap.settings };
    if (snap.scopeOverrides) {
      activeProfile.scopeOverrides = { ...activeProfile.scopeOverrides, ...snap.scopeOverrides };
    }
    notify(`Restored ${snapId} into ${activeProfile.name}. Click Push Update to Game to apply remotely.`);
  }

  async function pushToGame() {
    if (!activeProfile) return;
    if (vault.mode === 'demo') {
      const newSnapId = `snap_demo_${Date.now()}`;
      activeProfile.snapshots = [
        {
          snapshotId: newSnapId,
          baseSnapshotId: activeProfile.headSnapshotId,
          createdAt: new Date().toISOString(),
          summary: 'Edited on Web Dashboard (Demo)',
          dataVersion: activeProfile.dataVersion,
          settings: { ...activeProfile.settings },
          decrypted: true
        },
        ...activeProfile.snapshots
      ].slice(0, 50);
      activeProfile.headSnapshotId = newSnapId;
      notify(`Saved demo snapshot ${newSnapId}.`);
      return;
    }

    if (!isLiveLinked) {
      notify('Link this browser first before pushing encrypted updates.');
      return;
    }

    busyAction = true;
    try {
      const res = await pushProfileLive(vault, activeProfile, applyRotatedTokens);
      activeProfile.headSnapshotId = res.profileSummary.headSnapshotId;
      activeProfile.updatedAt = res.profileSummary.updatedAt;
      activeProfile.settings = res.mergedSettings;
      activeProfile.snapshots = [res.snapshot, ...activeProfile.snapshots].slice(0, 50);
      const mergeNote =
        res.conflictsMerged > 0 ? ` (3-way merged ${res.conflictsMerged} conflict(s))` : '';
      notify(`Encrypted & pushed ${res.snapshot.snapshotId}${mergeNote} — live toast sent to Minecraft!`);
    } catch (e) {
      notify(`Push failed: ${(e as Error).message}`);
    } finally {
      busyAction = false;
    }
  }

  async function shareActiveProfile() {
    if (!activeProfile) return;
    if (vault.mode === 'demo') {
      lastShareLink = `${browser ? window.location.origin : ''}/share`;
      notify('Demo share preview available at /share.');
      return;
    }
    if (!isLiveLinked) return;

    busyAction = true;
    try {
      const res = await createPublicShareLive(
        vault,
        activeProfile,
        `${activeProfile.name} (Portable Settings)`,
        applyRotatedTokens
      );
      const origin = browser ? window.location.origin : '';
      lastShareLink = `${origin}/share?id=${encodeURIComponent(res.shareId)}`;
      notify(`Created public share ${res.shareId} (portable global vanilla keys only).`);
    } catch (e) {
      notify(`Failed to create public share: ${(e as Error).message}`);
    } finally {
      busyAction = false;
    }
  }

  async function copyText(text: string, label: string) {
    if (!browser) return;
    try {
      await navigator.clipboard.writeText(text);
      notify(`Copied ${label} to clipboard.`);
    } catch {
      notify(`Ready: ${text}`);
    }
  }

  function downloadTextFile(filename: string, text: string) {
    if (!browser) return;
    const blob = new Blob([text], { type: 'application/json' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = filename;
    a.click();
    URL.revokeObjectURL(url);
  }

  async function exportData(kind: 'encrypted' | 'decrypted' | 'server') {
    if (kind === 'server') {
      if (!isLiveLinked) {
        notify('Link browser in Live Mode first to download raw server vault export.');
        return;
      }
      try {
        const text = await exportServerDataLive(vault, applyRotatedTokens);
        downloadTextFile('qloud-server-export.json', text);
        notify('Downloaded encrypted server vault export.');
      } catch (e) {
        notify(`Server export failed: ${(e as Error).message}`);
      }
      return;
    }
    const text =
      kind === 'encrypted'
        ? await generateEncryptedBackupBundle(vault)
        : JSON.stringify(vault.profiles, null, 2);
    downloadTextFile(
      kind === 'encrypted' ? 'qloud-encrypted-export.json' : 'qloud-decrypted-export.json',
      text
    );
    notify(kind === 'encrypted' ? 'Downloaded encrypted vault bundle.' : 'Downloaded decrypted JSON export.');
  }

  async function approvePendingDevice(dev: WebDevice) {
    if (vault.mode === 'demo') return;
    const recKey = (approvalRecoveryKeys[dev.id] ?? '').trim();
    if (!recKey) {
      notify('Enter your Recovery Key in the device card first (non-extractable browser keys cannot export raw bytes).');
      return;
    }
    busyAction = true;
    try {
      await approvePendingDeviceLive(vault, dev, recKey, applyRotatedTokens);
      approvalRecoveryKeys = { ...approvalRecoveryKeys, [dev.id]: '' };
      notify(`Approved ${dev.deviceName} with wrapped vault key.`);
      await refreshFromCloud(true);
    } catch (e) {
      notify(`Approve failed: ${(e as Error).message}`);
    } finally {
      busyAction = false;
    }
  }

  async function handleRenameDevice(devId: string) {
    const nextName = (editingDeviceNames[devId] ?? '').trim();
    if (!nextName) return;
    if (vault.mode === 'demo') {
      vault.devices = vault.devices.map((d) => (d.id === devId ? { ...d, deviceName: nextName } : d));
      notify(`Renamed device to ${nextName}.`);
      return;
    }
    try {
      await renameDeviceLive(vault, devId, nextName, applyRotatedTokens);
      notify(`Renamed device to ${nextName}.`);
      await refreshFromCloud(true);
    } catch (e) {
      notify(`Rename failed: ${(e as Error).message}`);
    }
  }

  async function revokeDevice(id: string) {
    if (vault.mode === 'demo') {
      vault.devices = vault.devices.filter((d) => d.id !== id);
      notify(`Revoked demo device ${id}.`);
      return;
    }
    try {
      await revokeDeviceLive(vault, id, applyRotatedTokens);
      notify(`Revoked device ${id}.`);
      if (id === vault.deviceId) {
        await signOutLive();
      } else {
        await refreshFromCloud(true);
      }
    } catch (e) {
      notify(`Revoke failed: ${(e as Error).message}`);
    }
  }

  async function handleDeleteAccount() {
    if (deleteConfirmText.trim() !== 'DELETE') {
      notify('Type DELETE in uppercase to confirm account deletion.');
      return;
    }
    if (!isLiveLinked) return;
    busyAction = true;
    try {
      await deleteAccountLive(vault, applyRotatedTokens);
      deleteConfirmText = '';
      await lockBrowserVault();
      vault = createInitialState();
      notify('Account, encrypted snapshots, and devices permanently deleted from server.');
    } catch (e) {
      notify(`Delete account failed: ${(e as Error).message}`);
    } finally {
      busyAction = false;
    }
  }
</script>

<div
  class="card"
  style="margin-bottom: 16px; display: flex; justify-content: space-between; align-items: center; flex-wrap: wrap; gap: 12px;"
>
  <div style="display: flex; align-items: center; gap: 10px; flex-wrap: wrap;">
    {#if vault.mode === 'demo'}
      <span class="badge badge-dirt">Offline Demo Mode</span>
      <span class="muted">Viewing sample settings locally</span>
    {:else if isLiveLinked}
      <span class="badge badge-golden">Live Vault Connected</span>
      <span class="muted">
        {normalizeApiUrl(vault.apiUrl)} ·
        {vault.sseConnected ? 'SSE Live Updates Active' : 'Polling Ready'}
      </span>
    {:else}
      <span class="badge badge-silver">Live Mode — Link Browser</span>
      <span class="muted">{normalizeApiUrl(vault.apiUrl)}</span>
    {/if}
  </div>

  <div style="display: flex; gap: 8px; flex-wrap: wrap;">
    {#if isLiveLinked}
      <button class="btn" disabled={vault.syncing} onclick={() => refreshFromCloud(true)}>
        {vault.syncing ? 'Syncing...' : 'Sync Now'}
      </button>
      <button class="btn" onclick={switchToDemoMode}>Try Offline Demo</button>
      <button class="btn btn-danger" onclick={signOutLive}>Lock this browser</button>
    {:else if vault.mode === 'demo'}
      <button class="btn btn-primary" onclick={switchToLiveMode}>Switch to Live Cloud</button>
    {:else}
      <button class="btn" onclick={switchToDemoMode}>Try Offline Demo</button>
    {/if}
  </div>
</div>

{#if statusBanner}
  <div
    class="card"
    transition:fly={{ y: -10, duration: 200 }}
    style="margin-bottom: 16px; border-color: var(--teal); background: rgba(13, 148, 136, 0.16);"
  >
    {statusBanner}
  </div>
{/if}

{#if vault.mode === 'live' && !isLiveLinked}
  <div class="card" in:fade={{ duration: 180 }} style="max-width: 680px; margin: 0 auto;">
    <h1 style="margin: 0 0 8px; font-size: 1.25rem;">Unlock Your Encrypted Qloud Vault</h1>
    <p class="muted" style="margin-top: 0;">
      Your browser generates a temporary X25519 keypair, requests a one-time link code, and receives the vault key
      end-to-end encrypted from your Minecraft client. The server never sees your plaintext settings.
    </p>

    <label class="muted" for="link-api-url">Qloud API Server URL</label>
    <input
      id="link-api-url"
      class="input"
      style="margin: 6px 0 12px;"
      placeholder="https://qloud-api.q7sa.net"
      bind:value={vault.apiUrl}
    />

    <div style="display: flex; gap: 10px; flex-wrap: wrap;">
      <button class="btn btn-primary" disabled={busyAction} onclick={beginLink}>
        {vault.linkCode ? 'Generate New Link Code' : 'Request Link Code'}
      </button>
      {#if vault.linkCode}
        <button class="btn" onclick={() => checkLink(false)}>Check Approval Now</button>
      {/if}
      <button class="btn" onclick={switchToDemoMode}>Explore Offline Demo Instead</button>
    </div>

    {#if vault.linkCode}
      <div class="card" style="margin-top: 16px; border-color: var(--accent);">
        <div class="muted" style="margin-bottom: 4px;">Enter this code inside Minecraft (Qloud Settings → Cloud → Approve Web Link):</div>
        <div style="font-size: 1.9rem; font-weight: 800; letter-spacing: 0.14em; margin: 6px 0;">
          {vault.linkCode}
        </div>
        <div class="muted">
          Verify X25519 Key Fingerprint matches in-game: <code>{vault.linkFingerprint}</code>
        </div>
        <div class="muted" style="margin-top: 6px;">Polling server automatically every 2.5s...</div>
      </div>
    {/if}
  </div>
{:else}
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
      Devices &amp; Security {pendingDevicesCount > 0 ? `(${pendingDevicesCount} pending)` : ''}
    </button>
  </div>

  {#if activeTab === 'profiles'}
    <div class="grid-2" in:fade={{ duration: 180 }}>
      <div class="card">
        <div style="display: flex; justify-content: space-between; align-items: center; gap: 8px; flex-wrap: wrap; margin-bottom: 12px;">
          <h2 style="margin: 0; font-size: 1.1rem;">Profiles</h2>
          {#if activeProfile}
            <div style="display: flex; gap: 8px; flex-wrap: wrap;">
              <button class="btn" disabled={busyAction} onclick={shareActiveProfile}>Share Portable Keys</button>
              <button class="btn btn-primary" disabled={busyAction} onclick={pushToGame}>
                {busyAction ? 'Encrypting...' : 'Push Update to Game'}
              </button>
            </div>
          {/if}
        </div>

        {#if lastShareLink}
          <div class="card" style="margin-bottom: 12px; border-color: var(--teal); padding: 12px;">
            <div style="font-weight: 600; margin-bottom: 4px;">Public Share Ready</div>
            <div style="display: flex; gap: 8px; align-items: center; flex-wrap: wrap;">
              <a href={lastShareLink} target="_blank" rel="noreferrer" style="word-break: break-all;">{lastShareLink}</a>
              <button class="btn" onclick={() => lastShareLink && copyText(lastShareLink, 'share link')}>Copy</button>
            </div>
          </div>
        {/if}

        <div style="display: flex; gap: 8px; margin-bottom: 12px;">
          <input
            class="input"
            placeholder="New profile name (e.g. pvp, shaders)..."
            bind:value={newProfileName}
          />
          <button class="btn" onclick={createLocalProfile}>Create</button>
        </div>

        {#if vault.profiles.length === 0}
          <p class="muted">
            No encrypted cloud profiles yet. Launch Minecraft with Qloud linked to upload your first profile, or create
            one above to start on the web.
          </p>
        {:else}
          <div style="display: grid; gap: 10px;">
            {#each vault.profiles as prof (prof.id)}
              <div
                class="card"
                style="padding: 12px; border-color: {prof.id === activeProfile?.id ? 'var(--accent)' : 'var(--border)'};"
              >
                <div style="display: flex; justify-content: space-between; align-items: center;">
                  <div>
                    <strong>{prof.name}</strong>
                    <div class="muted">
                      <code>{prof.id}</code> · MC Data v{prof.dataVersion} · {Object.keys(prof.settings).length} keys ·
                      {prof.snapshots.length} snapshots
                    </div>
                  </div>
                  <button class="btn" onclick={() => (vault.activeProfileId = prof.id)}>
                    {prof.id === activeProfile?.id ? 'Selected' : 'Select'}
                  </button>
                </div>
              </div>
            {/each}
          </div>
        {/if}

        {#if activeProfile}
          <h3 style="margin: 18px 0 10px; font-size: 0.98rem;">Snapshot History — {activeProfile.name}</h3>
          {#if activeProfile.snapshots.length === 0}
            <p class="muted">No snapshots uploaded yet for this profile.</p>
          {:else}
            <div style="display: grid; gap: 8px;">
              {#each activeProfile.snapshots as snap, i (snap.snapshotId)}
                <div class="diff-row" style="border-left-color: var(--accent); align-items: center;">
                  <div>
                    <div>
                      <strong>{snap.summary}</strong>
                      {#if !snap.decrypted}
                        <span class="badge badge-silver" style="margin-left: 6px;">Encrypted</span>
                      {/if}
                    </div>
                    <div class="muted">{snap.snapshotId} · {snap.createdAt}</div>
                  </div>
                  <div style="display: flex; gap: 6px;">
                    {#if i > 0}
                      <button class="btn" onclick={() => selectDiffSnapshot(i)}>Diff</button>
                    {/if}
                    <button class="btn" onclick={() => restoreSnapshot(snap.snapshotId)}>Restore</button>
                  </div>
                </div>
              {/each}
            </div>
          {/if}
        {/if}
      </div>

      <div class="card">
        <h2 style="margin: 0 0 8px; font-size: 1.1rem;">Visual Snapshot Diff</h2>
        <p class="muted" style="margin-top: 0;">Comparing latest snapshot vs selected history point (decrypted locally).</p>
        {#if diffItems.length === 0}
          <p class="muted">
            {activeProfile && activeProfile.snapshots.length >= 2
              ? 'Click Diff on an encrypted older snapshot to decrypt and compare, or snapshots are identical.'
              : 'No differences to show yet (need at least 2 snapshots).'}
          </p>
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
      {#if !activeProfile}
        <p class="muted">Select or create a profile on the Profiles tab first.</p>
      {:else}
        <div style="display: flex; justify-content: space-between; align-items: center; gap: 12px; flex-wrap: wrap; margin-bottom: 14px;">
          <div>
            <h2 style="margin: 0; font-size: 1.1rem;">Per-Key Settings &amp; Scope Editor — {activeProfile.name}</h2>
            <div class="muted">Every key is validated against the canonical registry before encrypting.</div>
          </div>
          <div style="display: flex; gap: 8px; flex-wrap: wrap;">
            <input class="input" style="max-width: 240px;" placeholder="Filter keys (e.g. fov, key_, sound)..." bind:value={searchQuery} />
            <button class="btn btn-primary" disabled={busyAction} onclick={pushToGame}>Push Update</button>
          </div>
        </div>

        <div style="display: flex; gap: 8px; flex-wrap: wrap; margin-bottom: 14px;">
          <input class="input" style="max-width: 220px;" placeholder="Key name (e.g. fov)" bind:value={newSettingKey} />
          <input class="input" style="max-width: 220px;" placeholder="Value (e.g. 0.25)" bind:value={newSettingValue} />
          <button class="btn" onclick={addCustomSettingKey}>Add / Set Key</button>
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
      {/if}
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

      {#if activeProfile && knownModsRegistry.mods[selectedGoldenModId]?.controls}
        {@const golden = knownModsRegistry.mods[selectedGoldenModId]}
        <div class="card" style="border-color: rgba(251, 191, 36, 0.5);">
          <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 12px;">
            <div>
              <span class="badge badge-golden">Golden Controls</span>
              <h3 style="margin: 6px 0 0;">{golden.name} — Custom Integrated Editor</h3>
            </div>
            <button class="btn btn-primary" disabled={busyAction} onclick={pushToGame}>Save &amp; Push to Game</button>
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
                    onclick={() => setGoldenValue(selectedGoldenModId, ctrl.keyPath, currentVal === 'true' ? 'false' : 'true')}
                  >
                    {currentVal === 'true' ? 'Enabled (ON)' : 'Disabled (OFF)'}
                  </button>
                {:else if ctrl.type === 'enum'}
                  <select
                    value={currentVal}
                    onchange={(e) => setGoldenValue(selectedGoldenModId, ctrl.keyPath, (e.currentTarget as HTMLSelectElement).value)}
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
                      oninput={(e) => setGoldenValue(selectedGoldenModId, ctrl.keyPath, (e.currentTarget as HTMLInputElement).value)}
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
        <h2 style="margin: 0 0 10px; font-size: 1.1rem;">Session &amp; Data Portability</h2>
        <p class="muted">
          Zero-knowledge browser session. Your vault key is imported as a non-extractable WebCrypto HKDF key in
          IndexedDB so scripts cannot export raw key bytes.
        </p>

        <div style="display: flex; gap: 8px; flex-wrap: wrap; margin-bottom: 18px;">
          {#if isLiveLinked}
            <button class="btn btn-danger" onclick={signOutLive}>Lock this browser</button>
          {/if}
          <button class="btn" onclick={() => exportData('encrypted')}>Export Encrypted Bundle</button>
          <button class="btn" onclick={() => exportData('decrypted')}>Export Decrypted JSON</button>
          {#if isLiveLinked}
            <button class="btn" onclick={() => exportData('server')}>Download Server Vault Export</button>
          {/if}
        </div>

        {#if isLiveLinked}
          <h3 style="margin: 18px 0 8px; font-size: 0.98rem; color: #fda4af;">Danger Zone — Account Erasure</h3>
          <p class="muted" style="margin-top: 0;">
            Type <code>DELETE</code> to permanently wipe your account, devices, and encrypted snapshots from the server.
          </p>
          <div style="display: flex; gap: 8px; flex-wrap: wrap;">
            <input class="input" style="max-width: 180px;" placeholder="Type DELETE" bind:value={deleteConfirmText} />
            <button class="btn btn-danger" disabled={busyAction} onclick={handleDeleteAccount}>Delete Account</button>
          </div>
        {/if}
      </div>

      <div class="card">
        <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 10px;">
          <h2 style="margin: 0; font-size: 1.1rem;">Devices ({vault.devices.length})</h2>
          {#if isLiveLinked}
            <button class="btn" disabled={vault.syncing} onclick={() => refreshFromCloud(true)}>Refresh</button>
          {/if}
        </div>
        <div style="display: grid; gap: 10px;">
          {#each vault.devices as dev (dev.id)}
            <div
              class="diff-row"
              style="flex-direction: column; align-items: stretch; gap: 8px; border-left-color: {dev.trust === 'pending' ? 'var(--amber)' : 'var(--teal)'};"
            >
              <div style="display: flex; justify-content: space-between; align-items: center; gap: 8px; flex-wrap: wrap;">
                <div>
                  <strong>{dev.deviceName}</strong>
                  {#if dev.id === vault.deviceId}
                    <span class="badge badge-silver" style="margin-left: 6px;">This Browser</span>
                  {/if}
                  {#if dev.trust === 'pending'}
                    <span class="badge badge-golden" style="margin-left: 6px;">Pending Approval</span>
                  {/if}
                  <div class="muted">Fingerprint: <code>{dev.fingerprint}</code> · Last seen: {dev.lastSeenAt}</div>
                </div>
                <div style="display: flex; gap: 8px; flex-wrap: wrap; align-items: center;">
                  {#if dev.trust === 'pending' && isLiveLinked}
                    <span class="muted">Approve this device from <strong>Minecraft → Qloud → Cloud → Refresh Devices</strong>.</span>
                  {/if}
                  <button class="btn btn-danger" onclick={() => revokeDevice(dev.id)}>Revoke</button>
                </div>
              </div>
              {#if dev.trust === 'pending' && isLiveLinked}
                <details style="border-top: 1px solid var(--border); padding-top: 6px;">
                  <summary class="muted" style="cursor: pointer;">I don't have my game nearby</summary>
                  <p class="muted" style="margin: 6px 0; color: #fdba74;">
                    Prefer approving from inside Minecraft so you don't expose your offline recovery key to the browser.
                  </p>
                  <div style="display: flex; gap: 6px; flex-wrap: wrap; align-items: center;">
                    <input
                      class="input"
                      style="max-width: 240px;"
                      placeholder="Recovery key (one-shot wrap)"
                      value={approvalRecoveryKeys[dev.id] ?? ''}
                      oninput={(e) => {
                        approvalRecoveryKeys = {
                          ...approvalRecoveryKeys,
                          [dev.id]: (e.currentTarget as HTMLInputElement).value
                        };
                      }}
                    />
                    <button class="btn btn-primary" disabled={busyAction} onclick={() => approvePendingDevice(dev)}>
                      Approve &amp; Wrap Key
                    </button>
                  </div>
                </details>
              {/if}
              <div style="display: flex; gap: 6px;">
                <input
                  class="input"
                  placeholder="Rename device..."
                  value={editingDeviceNames[dev.id] ?? dev.deviceName}
                  oninput={(e) => {
                    editingDeviceNames = {
                      ...editingDeviceNames,
                      [dev.id]: (e.currentTarget as HTMLInputElement).value
                    };
                  }}
                />
                <button class="btn" onclick={() => handleRenameDevice(dev.id)}>Rename</button>
              </div>
            </div>
          {/each}
        </div>
      </div>
    </div>
  {/if}
{/if}
