'use strict';
const { contextBridge, ipcRenderer } = require('electron');
// Pont réservé à l'interface d'AIR Navig : jamais chargé dans les pages web.
contextBridge.exposeInMainWorld('airNative', {
  send: (c, a) => ipcRenderer.send('ui', String(c), String(a)),
  onAbout: (fn) => ipcRenderer.on('about', (_e, a) => fn(a)),
});
