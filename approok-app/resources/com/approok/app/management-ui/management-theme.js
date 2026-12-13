// Run before the stylesheet so the sign-in page and console share the first paint.
const managementTheme = (() => {
  const key = 'approok.management.theme.v1';
  const root = document.documentElement;
  const system = window.matchMedia('(prefers-color-scheme: dark)');

  function read() {
    try {
      const saved = window.localStorage.getItem(key);
      if (saved === 'light' || saved === 'dark') return saved;
    } catch {
      // Browser privacy settings can block access to storage itself.
    }
    return 'system';
  }

  function apply(mode) {
    root.dataset.theme = mode;
    root.dataset.appearance = mode === 'system' ? (system.matches ? 'dark' : 'light') : mode;
  }

  function refresh(mode) {
    apply(mode);
    window.dispatchEvent(new Event('managementthemechange'));
  }

  apply(read());
  system.addEventListener('change', () => {
    if (root.dataset.theme === 'system') refresh('system');
  });

  return {
    get mode() { return root.dataset.theme; },
    select(mode) {
      refresh(mode);
      try {
        if (mode === 'system') window.localStorage.removeItem(key);
        else window.localStorage.setItem(key, mode);
        return true;
      } catch {
        return false;
      }
    },
  };
})();
