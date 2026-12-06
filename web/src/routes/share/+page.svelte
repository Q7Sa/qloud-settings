<script lang="ts">
  let shareJson = $state(
    JSON.stringify(
      {
        name: 'Q7 Competitive PvP Keybinds',
        dataVersion: 4850,
        settings: {
          fov: '0.35',
          mouseSensitivity: '0.42',
          toggleSprint: 'true',
          autoJump: 'false',
          'key_key.sprint': 'key.keyboard.r'
        }
      },
      null,
      2
    )
  );
</script>

<div class="card">
  <h1 style="margin-top: 0; font-size: 1.3rem;">Public Profile Share</h1>
  <p class="muted">
    Public share links are opt-in and contain <strong>only portable global vanilla keys</strong> (never mod configs,
    never per-device GPU/monitor settings, and never private tokens).
  </p>
  <pre style="background: rgba(9, 13, 24, 0.9); padding: 14px; border-radius: 10px; overflow-x: auto; border: 1px solid var(--border);">{shareJson}</pre>
</div>
