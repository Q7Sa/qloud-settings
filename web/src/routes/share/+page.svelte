<script lang="ts">
  import { browser } from '$app/environment';
  import { getShare, normalizeApiUrl, type PublicShare } from '$lib/api';
  import { DEFAULT_API_URL } from '$lib/vault';

  let shareId = $state('');
  let apiUrl = $state(DEFAULT_API_URL);
  let loading = $state(false);
  let errorMsg = $state<string | null>(null);
  let loadedShare = $state<PublicShare | null>(null);
  let copiedBanner = $state<string | null>(null);

  const demoFallback: PublicShare = {
    shareId: 'demo',
    name: 'Q7 Competitive PvP Keybinds (Demo Sample)',
    dataVersion: 4850,
    createdAt: '2026-12-06T20:00:00Z',
    settings: {
      fov: '0.35',
      mouseSensitivity: '0.42',
      toggleSprint: 'true',
      autoJump: 'false',
      'key_key.sprint': 'key.keyboard.r'
    }
  };

  async function fetchShareById(targetId: string, targetApi: string) {
    const cleanId = targetId.trim();
    if (!cleanId) return;
    loading = true;
    errorMsg = null;
    try {
      loadedShare = await getShare(targetApi, cleanId);
    } catch (e) {
      loadedShare = null;
      errorMsg = `Could not load share "${cleanId}": ${(e as Error).message}`;
    } finally {
      loading = false;
    }
  }

  $effect(() => {
    if (!browser) return;
    const params = new URLSearchParams(window.location.search);
    const idParam = params.get('id')?.trim() ?? '';
    const apiParam = normalizeApiUrl(params.get('api') ?? '') || DEFAULT_API_URL;
    apiUrl = apiParam;
    if (idParam) {
      shareId = idParam;
      void fetchShareById(idParam, apiParam);
    }
  });

  const activeShare = $derived(loadedShare ?? (!shareId && !errorMsg ? demoFallback : null));
  const optionsTxtPreview = $derived(
    activeShare
      ? Object.entries(activeShare.settings)
          .sort(([a], [b]) => a.localeCompare(b))
          .map(([k, v]) => `${k}:${v}`)
          .join('\n')
      : ''
  );

  async function copyContent(text: string, label: string) {
    if (!browser) return;
    try {
      await navigator.clipboard.writeText(text);
      copiedBanner = `Copied ${label} to clipboard.`;
      setTimeout(() => {
        if (copiedBanner?.includes(label)) copiedBanner = null;
      }, 3000);
    } catch {
      copiedBanner = 'Clipboard access unavailable in this browser.';
    }
  }
</script>

<div class="card">
  <h1 style="margin-top: 0; font-size: 1.3rem;">Public Profile Share</h1>
  <p class="muted">
    Public share links are opt-in and contain <strong>only portable global vanilla keys</strong> (never mod configs,
    never per-device GPU/monitor settings, and never private tokens).
  </p>

  <form
    style="display: flex; gap: 8px; flex-wrap: wrap; margin-bottom: 16px;"
    onsubmit={(e) => {
      e.preventDefault();
      void fetchShareById(shareId, apiUrl);
    }}
  >
    <input class="input" style="max-width: 240px;" placeholder="Share ID (e.g. AbC123...)" bind:value={shareId} />
    <input class="input" style="max-width: 280px;" placeholder="https://qloud-api.q7sa.net" bind:value={apiUrl} />
    <button class="btn btn-primary" type="submit" disabled={loading}>
      {loading ? 'Loading...' : 'Load Share'}
    </button>
  </form>

  {#if copiedBanner}
    <div class="card" style="margin-bottom: 12px; border-color: var(--teal); padding: 10px;">{copiedBanner}</div>
  {/if}

  {#if errorMsg}
    <div class="card" style="margin-bottom: 12px; border-color: #fb7185; padding: 12px;">{errorMsg}</div>
  {/if}

  {#if activeShare}
    <div style="display: flex; justify-content: space-between; align-items: center; gap: 10px; flex-wrap: wrap; margin-bottom: 10px;">
      <div>
        <strong>{activeShare.name}</strong>
        <div class="muted">
          ID: <code>{activeShare.shareId}</code> · MC Data v{activeShare.dataVersion} ·
          {Object.keys(activeShare.settings).length} portable keys
        </div>
      </div>
      <div style="display: flex; gap: 8px;">
        <button class="btn" onclick={() => copyContent(optionsTxtPreview, 'options.txt snippet')}>Copy options.txt</button>
        <button class="btn" onclick={() => copyContent(JSON.stringify(activeShare, null, 2), 'JSON')}>Copy JSON</button>
      </div>
    </div>
    <pre style="background: rgba(9, 13, 24, 0.9); padding: 14px; border-radius: 10px; overflow-x: auto; border: 1px solid var(--border);">{optionsTxtPreview}</pre>
  {/if}
</div>
