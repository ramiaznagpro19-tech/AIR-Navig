/* AIR Navig pour Windows — même pont « AIR » que sur Android, relié à main.js. */
(function () {
  'use strict';
  window.AIR_BASE = 'airnavig://app/';
  let init = {};
  try { init = JSON.parse(new URLSearchParams(location.search).get('i') || '{}') || {}; } catch (e) { init = {}; }
  let about = init.about || {};
  airNative.onAbout((a) => { about = a; if (window.onAbout) onAbout(); });
  window.AIR = Object.freeze({
    cmd: (c, a) => airNative.send(c, a == null ? '' : a),
    sysDark: () => !!init.sysDark,
    incog: () => !!init.incog,
    initSettings: () => init.initSettings || '',
    pos: () => 'top',
    about: () => JSON.stringify(about),
  });
  document.addEventListener('error', (ev) => {
    const t = ev.target;
    if (t && t.tagName === 'IMG') t.style.visibility = 'hidden';
  }, true);
  window.addEventListener('DOMContentLoaded', () => airNative.send('ready', ''));
})();
