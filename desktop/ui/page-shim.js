/* Adaptateur : content.js parle à l'API « browser » de Firefox ; ici on la relie à Electron. */
const { ipcRenderer } = require('electron');
const airListeners = [];
ipcRenderer.on('page', (_e, m) => airListeners.forEach((fn) => fn(m)));
// Au tout début du chargement, la page n'a pas encore de <head> : on attend qu'il existe avant d'y poser un style.
const airHead = new Promise((ok) => {
  const seen = () => document.head || document.readyState !== 'loading';
  if (seen()) { ok(); return; }
  const done = () => { if (seen()) { mo.disconnect(); ok(); } };
  const mo = new MutationObserver(done);
  mo.observe(document, { childList: true, subtree: true });
  document.addEventListener('DOMContentLoaded', done, { once: true });
});
const browser = {
  runtime: {
    sendMessage: (m) => ipcRenderer.invoke('page-ask', m && m.q === 'look' ? 'look' : '').then((r) => airHead.then(() => r)),
    connectNative: () => ({
      postMessage: (m) => ipcRenderer.send('page', m),
      onMessage: { addListener: (fn) => airListeners.push(fn) },
      onDisconnect: { addListener: () => {} },
    }),
  },
  storage: { local: {
    get: () => ipcRenderer.invoke('page-ask', 'reader').then((r) => ({ airReader: r })),
    set: (o) => ipcRenderer.send('page', { readerPrefs: o.airReader }),
  } },
};
