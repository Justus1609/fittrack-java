// Setzt das gespeicherte Farbschema vor dem ersten Zeichnen (verhindert kurzes Aufblitzen).
// Als eigene Datei, weil die Content-Security-Policy keine Inline-Skripte erlaubt.
try {
  var theme = localStorage.getItem('fittrack-theme');
  if (theme === 'light' || theme === 'dark') document.documentElement.setAttribute('data-theme', theme);
} catch (e) { /* localStorage nicht verfügbar */ }
