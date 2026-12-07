<script lang="ts">
  import '@fontsource/space-grotesk/400.css';
  import '@fontsource/space-grotesk/700.css';
  import '../app.css';
  let { children } = $props();
</script>

<div class="shell">
  <header class="topbar">
    <a class="brand" href="/">
      <img class="brand-logo" src="/logo-dark.svg" alt="Qloud Settings logo" width="38" height="38" />
      <div>
        <div class="wordmark"><strong>Qloud</strong> <span>Settings</span></div>
        <div class="muted" style="font-size: 0.78rem;">End-to-End Encrypted Minecraft Settings Vault</div>
      </div>
    </a>
    <nav class="nav-links">
      <a class="btn" href="/">Dashboard</a>
      <a class="btn" href="/share">Public Share</a>
      <a class="btn" href="/support">Support</a>
    </nav>
  </header>

  {@render children()}
</div>
