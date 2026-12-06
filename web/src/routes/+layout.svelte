<script lang="ts">
  import '../app.css';
  let { children } = $props();
</script>

<div class="shell">
  <header class="topbar">
    <div class="brand">
      <div class="brand-mark">Q</div>
      <div>
        <div style="font-weight: 700; font-size: 1.05rem;">Qloud Settings</div>
        <div class="muted" style="font-size: 0.78rem;">End-to-End Encrypted Minecraft Settings Vault</div>
      </div>
    </div>
    <nav class="nav-links">
      <a class="btn" href="/">Dashboard</a>
      <a class="btn" href="/share">Public Share</a>
      <a class="btn" href="/support">Support</a>
    </nav>
  </header>

  {@render children()}
</div>
