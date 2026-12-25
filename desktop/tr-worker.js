/* Fil séparé qui fait tourner Bergamot, le moteur de traduction de Firefox (WebAssembly, MPL-2.0).
 * On réutilise le travailleur officiel ; seules ses entrées/sorties « Node » sont refaites pour marcher aussi sous Windows. */
'use strict';
const { parentPort, workerData } = require('worker_threads');
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const dir = workerData.dir;
const load = (f) => vm.runInThisContext(fs.readFileSync(path.join(dir, f), 'utf8'), { filename: f });
global.require = require;
global.self = {
  location: 'file:///moteur/',
  addEventListener: (ev, fn) => parentPort.on(ev, (data) => fn({ data })),
  postMessage: (m) => parentPort.postMessage(m),
  importScripts: (...f) => f.forEach(load),
  fetch: async (url) => new Response(fs.readFileSync(path.join(dir, path.basename(new URL(url).pathname))), { headers: { 'content-type': 'application/wasm' } }),
};
load('translator-worker.js');
