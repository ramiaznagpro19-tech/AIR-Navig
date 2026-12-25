/* Extensions Chrome : installation depuis le Chrome Web Store, activation, options, fenêtre du bouton. */
'use strict';
const { BrowserWindow, dialog, nativeImage } = require('electron');
const { ElectronChromeExtensions } = require('electron-chrome-extensions');
const { installChromeWebStore, uninstallExtension } = require('electron-chrome-web-store');
const fs = require('fs');
const path = require('path');

const RISK = [
  [/^(<all_urls>|\*:\/\/\*\/|https?:\/\/\*\/)/, 'lire et modifier tous les sites que tu visites'],
  [/^cookies$/, 'lire tes cookies (tes connexions)'], [/^history$/, 'lire ton historique'], [/^(webRequest|declarativeNetRequest)/, 'voir ou bloquer les requêtes des sites'],
  [/^clipboardRead$/, 'lire ce que tu copies'], [/^tabs$/, 'voir les adresses de tes onglets'], [/^nativeMessaging$/, 'parler à d’autres programmes du PC'], [/^downloads$/, 'gérer tes téléchargements'],
];
class Extensions {
  /* host : { cfg, save, shellOf(win), focused(), changed() } */
  constructor(ses, dir, host) {
    this.ses = ses;
    this.dir = dir;
    this.host = host;
    this.quiet = 0;
    this.known = new Map(); // extensions désactivées : id → fiche
    this.api = ses.extensions;
    this.ece = new ElectronChromeExtensions({
      session: ses,
      createTab: async (d) => {
        const s = (d.windowId && host.byWindow(d.windowId)) || host.focused();
        const t = s.openTab(d.url || '', d.active !== false);
        return [t.wc, s.win];
      },
      selectTab: (wc) => { if (!this.quiet) host.select(wc); },
      removeTab: (wc) => { if (!this.quiet) host.remove(wc); },
      createWindow: async (d) => {
        const w = new BrowserWindow({ width: Math.max(320, Math.min(1400, d.width || 900)), height: Math.max(240, Math.min(1000, d.height || 650)), autoHideMenuBar: true, webPreferences: { session: ses, sandbox: true, contextIsolation: true, nodeIntegration: false } });
        w.removeMenu();
        const u = Array.isArray(d.url) ? d.url[0] : d.url;
        if (u && /^(https?|chrome-extension):/i.test(u)) w.loadURL(u).catch(() => {});
        return w;
      },
      requestPermissions: async (ext, p) => {
        const r = await dialog.showMessageBox(host.focused().win, { type: 'question', title: 'Extension', message: ext.name + ' demande une autorisation de plus.', detail: this.explain((p.permissions || []).concat(p.origins || [])), buttons: ['Autoriser', 'Refuser'], defaultId: 1, cancelId: 1, noLink: true });
        return r.response === 0;
      },
    });
    for (const ev of ['extension-loaded', 'extension-unloaded']) this.api.on(ev, () => { clearTimeout(this.t); this.t = setTimeout(host.changed, 150); });
  }
  explain(list) {
    const l = [...new Set(list.map((p) => (RISK.find(([re]) => re.test(p)) || [0, /:\/\//.test(p) ? 'lire et modifier ' + p : ''])[1]).filter(Boolean))].slice(0, 9);
    return l.length ? 'Elle pourra :\n• ' + l.join('\n• ') : 'Elle ne demande aucun accès sensible.';
  }
  async start() {
    await installChromeWebStore({
      session: this.ses, extensionsPath: this.dir, allowUnpackedExtensions: false,
      beforeInstall: async (d) => {
        const m = d.manifest;
        const p = [].concat(m.permissions || [], m.host_permissions || [], ...(m.content_scripts || []).map((c) => c.matches || []));
        const r = await dialog.showMessageBox(this.host.focused().win, { type: 'question', icon: d.icon, title: 'Ajouter une extension', message: 'Ajouter « ' + d.localizedName + ' » à AIR Navig ?', detail: this.explain(p), buttons: ['Ajouter', 'Annuler'], defaultId: 1, cancelId: 1, noLink: true });
        return { action: r.response === 0 ? 'allow' : 'deny' };
      },
    });
    for (const p of this.host.cfg.extDirs || []) await this.api.loadExtension(p).catch((e) => console.error('Extension', p, e.message));
    for (const id of Object.keys(this.host.cfg.extOff || {})) { const x = this.api.getExtension(id); if (x) { this.known.set(id, this.card(x, false)); this.api.removeExtension(id); } }
    this.host.changed();
  }
  silently(fn) { this.quiet++; try { return fn(); } finally { this.quiet--; } }
  add(wc, win) { this.silently(() => this.ece.addTab(wc, win)); }
  active(wc) { this.silently(() => this.ece.selectTab(wc)); }

  card(x, on) {
    const m = x.manifest;
    const a = m.action || m.browser_action;
    const icons = Object.assign({}, m.icons, a && typeof a.default_icon === 'object' ? a.default_icon : {});
    const k = Object.keys(icons).map(Number).sort((p, q) => p - q);
    const best = icons[k.find((n) => n >= 48) || k[k.length - 1]] || (a && typeof a.default_icon === 'string' && a.default_icon);
    let icon = '';
    if (best) {
      const p = path.join(x.path, best);
      const img = p.startsWith(x.path + path.sep) && fs.existsSync(p) ? nativeImage.createFromPath(p) : null;
      if (img && !img.isEmpty()) icon = img.resize({ height: 40 }).toDataURL();
    }
    const opt = m.options_page || (m.options_ui && m.options_ui.page) || '';
    return { id: x.id, name: x.name, version: x.version, desc: String(m.description || '').startsWith('__MSG') ? '' : m.description || '', icon, on, action: a ? (String(a.default_title || '').startsWith('__MSG') ? '' : a.default_title) || x.name : '', options: opt ? x.url + opt.replace(/^\//, '') : '', path: x.path };
  }
  list() {
    const live = this.api.getAllExtensions().map((x) => this.card(x, true));
    return live.concat([...this.known.values()].filter((x) => !live.some((y) => y.id === x.id)));
  }
  async cmd(shell, m) {
    const x = this.list().find((e) => e.id === m.id);
    const cfg = this.host.cfg;
    if (m.op === 'browse') return shell.openTab('https://chromewebstore.google.com/category/extensions', true);
    if (m.op === 'folder') {
      const r = await dialog.showOpenDialog(shell.win, { title: 'Dossier de l’extension (il contient manifest.json)', properties: ['openDirectory'] });
      if (!r.filePaths[0]) return 0;
      try { const e = await this.api.loadExtension(r.filePaths[0]); cfg.extDirs = [...new Set((cfg.extDirs || []).concat(r.filePaths[0]))]; this.host.save(); shell.call('onNotice', 'Extension ajoutée : ' + e.name); }
      catch (e) { shell.call('onNotice', 'Extension refusée : ' + e.message.slice(0, 150)); }
      return 0;
    }
    if (!x) return 0;
    if (m.op === 'toggle') {
      cfg.extOff = cfg.extOff || {};
      if (x.on) { cfg.extOff[x.id] = 1; this.known.set(x.id, Object.assign(x, { on: false })); this.api.removeExtension(x.id); }
      else { delete cfg.extOff[x.id]; this.known.delete(x.id); await this.api.loadExtension(x.path).catch((e) => shell.call('onNotice', e.message.slice(0, 150))); }
      this.host.save();
      this.host.changed();
    }
    if (m.op === 'options' && x.options) shell.openTab(x.options, true);
    if (m.op === 'action' && x.on && shell.cur) {
      const w = shell.win.getContentBounds().width;
      try { this.ece.api.browserAction.activateClick({ extensionId: x.id, tabId: shell.cur.wcId, alignment: 'bottom left', anchorRect: { x: w - 130, y: 48, width: 40, height: 40 } }); }
      catch (e) { shell.call('onNotice', 'Cette extension n’a pas pu s’ouvrir ici'); }
    }
    if (m.op === 'remove') {
      const r = await dialog.showMessageBox(shell.win, { type: 'question', title: 'Extension', message: 'Supprimer « ' + x.name + ' » ?', buttons: ['Supprimer', 'Annuler'], defaultId: 1, cancelId: 1, noLink: true });
      if (r.response !== 0) return 0;
      if ((cfg.extDirs || []).includes(x.path)) { cfg.extDirs = cfg.extDirs.filter((p) => p !== x.path); this.api.removeExtension(x.id); }
      else await uninstallExtension(x.id, { session: this.ses, extensionsPath: this.dir });
      this.known.delete(x.id);
      if (cfg.extOff) delete cfg.extOff[x.id];
      this.host.save();
      this.host.changed();
    }
    return 0;
  }
}
module.exports = { Extensions };
