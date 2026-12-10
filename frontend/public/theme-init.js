// Applies the saved theme before first paint so the page never flashes the wrong theme.
try {
  var t = localStorage.getItem('stratum.theme');
  if (t === 'light' || t === 'dark') document.documentElement.dataset.theme = t;
} catch (e) { /* storage unavailable: keep the default */ }
