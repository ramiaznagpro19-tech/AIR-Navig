/* AIR Navig pour Windows — moteur Chromium (Electron) sous l'interface AIR.
 * Joue le rôle de MainActivity.java : onglets, bloqueur, HTTPS d'abord, autorisations, bac à sable, test des sites. */
'use strict';
const { app, BaseWindow, BrowserWindow, WebContentsView, Menu, Notification, clipboard, desktopCapturer, dialog, ipcMain, nativeTheme, net, protocol, screen, session, shell } = require('electron');
const crypto = require('crypto');
const fs = require('fs');
const path = require('path');
const { pathToFileURL } = require('url');
const { Vault, originOf, bare, strong, hello } = require('./passwords.js');
const { Translator } = require('./translate.js');
const { Updater } = require('./updater.js');
const { Extensions } = require('./extensions.js');

const SMOKE = process.argv.includes('--smoke');
const REPO = 'ramiaznagpro19-tech/AIR-Navig';
const BASE = 'airnavig://app/';
const GEN = path.join(__dirname, 'gen');
const PAGES = ['home.html', 'blocked.html', 'error.html'];
const STRIP = 40;
const LIST_URL = 'https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts';
const PRIVATE_HOST = /^(localhost|.*\.localhost|.*\.local|.*\.lan|.*\.home\.arpa|.*\.internal|.*\.test|127\..*|10\..*|192\.168\..*|169\.254\..*|172\.(1[6-9]|2\d|3[01])\..*|\[::1\]|[^.]+)$/;

protocol.registerSchemesAsPrivileged([{ scheme: 'airnavig', privileges: { standard: true, secure: true } }]);
if (SMOKE) app.setPath('userData', fs.mkdtempSync(path.join(app.getPath('temp'), 'airnavig-smoke-')));
if (!SMOKE && !app.requestSingleInstanceLock()) app.exit(0);

/* ======================= Réglages gardés sur le PC ======================= */
const cfgFile = () => path.join(app.getPath('userData'), 'air.json');
let vault = null;
let tr = null;
let updater = null;
let exts = null;
let unlocked = 0;
let cfg = { sites: {}, translate: 'offer', trLang: '' };
function saveCfg() { try { fs.writeFileSync(cfgFile(), JSON.stringify(cfg)); } catch (e) { console.error(e); } }

/* ======================= Liste de blocage ======================= */
const list = { hosts: new Set(), date: '?', origin: 'incluse dans l’appli', sha: '' };
let rules = new Set();
let blockOn = true;
let verdicts = new Map();
const HOST_RE = /^[a-z0-9_][a-z0-9_-]{0,62}(\.[a-z0-9_][a-z0-9_-]{0,62})+$/;
const listFile = () => path.join(app.getPath('userData'), 'blocklist.txt');
function parseList(text) {
  const out = new Set();
  for (const raw of text.split('\n')) {
    const l = raw.trim();
    if (!l || l[0] === '#') continue;
    const h = l.split('#')[0].trim().split(/\s+/).pop().toLowerCase();
    if (h !== '0.0.0.0' && HOST_RE.test(h)) out.add(h);
  }
  return out;
}
function useList(text, origin) {
  const hosts = parseList(text);
  if (hosts.size < 20000 || hosts.size > 600000) return false;
  list.hosts = hosts;
  list.origin = origin;
  list.date = (text.match(/^# Date: (.+)$/m) || [0, '?'])[1];
  list.sha = crypto.createHash('sha256').update(text).digest('hex');
  verdicts = new Map();
  return true;
}
function loadList() {
  try { if (useList(fs.readFileSync(listFile(), 'utf8'), 'mise à jour en ligne')) return; } catch (e) { /* pas encore de copie */ }
  useList(fs.readFileSync(path.join(GEN, 'blocklist.txt'), 'utf8'), 'incluse dans l’appli');
}
async function updateList() {
  try {
    const r = await net.fetch(LIST_URL);
    if (!r.ok) throw new Error('HTTP ' + r.status);
    const text = await r.text();
    if (text.length > 12 * 1024 * 1024 || !useList(text, 'mise à jour en ligne')) throw new Error('liste invalide');
    fs.writeFileSync(listFile(), text);
    return 'Liste de blocage à jour : ' + list.hosts.size + ' domaines';
  } catch (e) {
    return 'Mise à jour de la liste impossible (' + e.message + ')';
  }
}
function isTracker(h) {
  let v = verdicts.get(h);
  if (v !== undefined) return v;
  v = list.hosts.has(h);
  for (let d = h; !v && d; d = d.includes('.') ? d.slice(d.indexOf('.') + 1) : '') v = rules.has(d);
  if (verdicts.size > 4000) verdicts.clear();
  verdicts.set(h, v);
  return v;
}

/* ======================= Outils ======================= */
const parse = (u) => { try { return new URL(u); } catch (e) { return null; } };
const hostOf = (u) => { const p = parse(u); return p ? p.hostname.toLowerCase() : ''; };
const isPrivate = (h) => PRIVATE_HOST.test(h);
const isInternal = (u) => typeof u === 'string' && u.startsWith(BASE) && PAGES.includes(u.slice(BASE.length).split(/[?#]/)[0]);
const isWeb = (u) => /^https?:\/\//i.test(u || '');
const q = JSON.stringify;
const PAGE_PREFS = { preload: path.join(GEN, 'page-preload.js'), sandbox: true, contextIsolation: true, nodeIntegration: false, plugins: true, spellcheck: true };

const MIME = { html: 'text/html; charset=utf-8', js: 'text/javascript; charset=utf-8', css: 'text/css; charset=utf-8' };
const CSP = "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src * data: blob:; object-src 'none'; frame-src 'none'";
function serve(ses, files) {
  ses.protocol.handle('airnavig', (req) => {
    const name = new URL(req.url).pathname.slice(1);
    if (!files.includes(name)) return new Response('', { status: 404 });
    return new Response(fs.readFileSync(path.join(GEN, 'app', name)), { headers: { 'content-type': MIME[name.split('.').pop()], 'content-security-policy': CSP } });
  });
}

/* Agent utilisateur : celui de Chrome, sans « Electron », sinon des sites refusent la connexion. */
let UA = '';

/* ======================= Pages : qui appartient à quelle fenêtre ======================= */
const owners = new Map(); // id du webContents → { win: Shell, tab } | { probe }
const uis = new Map(); // id du webContents de l'interface → Shell
const shells = new Set();
let seq = 0;

/* Filtre commun : bloqueur, HTTPS d'abord, vérification du site avant ouverture. */
function filter(ses, opts) {
  ses.webRequest.onBeforeRequest((d, cb) => {
    const u = parse(d.url);
    if (!u || !/^(https?|wss?):$/.test(u.protocol)) return cb({});
    const h = u.hostname.toLowerCase();
    const o = owners.get(d.webContentsId);
    if (d.resourceType !== 'mainFrame') {
      if (blockOn && isTracker(h)) {
        if (o && o.win) o.win.blocked(h);
        return cb({ cancel: true });
      }
      return cb({});
    }
    if (u.protocol === 'http:' && d.method === 'GET' && !isPrivate(h) && !(opts.httpAllowed && opts.httpAllowed.has(h))) {
      u.protocol = 'https:';
      if (o && o.tab) o.tab.upgraded = u.href;
      return cb({ redirectURL: u.href });
    }
    if (o && o.win && o.tab) return o.win.check(o.tab, d.url).then((ok) => cb({ cancel: !ok }));
    cb({});
  });
}

const PERM_NAMES = { mic: 'au micro', cam: 'à la caméra', geo: 'à ta position', notifications: 'aux notifications', clipboard: 'au presse-papiers' };
function permKeys(perm, details) {
  if (perm === 'media') {
    const t = details.mediaTypes || (details.mediaType ? [details.mediaType] : []);
    const k = [];
    if (t.includes('audio')) k.push('mic');
    if (t.includes('video')) k.push('cam');
    return k.length ? k : ['mic', 'cam'];
  }
  return { geolocation: ['geo'], notifications: ['notifications'], 'clipboard-read': ['clipboard'] }[perm] || null;
}
const ALWAYS = ['fullscreen', 'pointerLock', 'clipboard-sanitized-write', 'mediaKeySystem'];

/* ======================= Fenêtre ======================= */
class Shell {
  constructor(o = {}) {
    this.incog = !!o.incog;
    this.initSettings = o.initSettings || '';
    this.tabs = new Map();
    this.cur = null;
    this.barH = 58;
    this.pos = 'top';
    this.overlay = false;
    this.full = false;
    this.perms = { mic: 1, cam: 1, geo: 1, popups: 0, dl: 1, local: 1 };
    this.sites = this.incog ? {} : cfg.sites;
    this.look = { dark: false, force: false };
    this.httpAllowed = new Set();
    this.tested = new Set();
    this.pending = new Map();
    this.queue = [];
    this.ready = false;
    this.blockedQ = [];
    const n = ++seq;
    this.ses = this.incog ? session.fromPartition('prive-' + n) : session.fromPartition('persist:web');
    this.uiSes = this.incog ? session.fromPartition('prive-ui-' + n) : session.fromPartition('persist:air-ui');
    this.setup();

    const b = (!this.incog && cfg.bounds) || {};
    const area = screen.getPrimaryDisplay().workAreaSize;
    const seen = b.width && screen.getAllDisplays().some((d) => b.x < d.bounds.x + d.bounds.width - 80 && b.x + b.width > d.bounds.x + 80 && b.y >= d.bounds.y - 10 && b.y < d.bounds.y + d.bounds.height - 60);
    this.win = new BaseWindow(Object.assign({
      width: Math.min(1280, area.width), height: Math.min(820, area.height), minWidth: 520, minHeight: 400,
      frame: false, title: this.incog ? 'AIR Navig — Navigation privée' : 'AIR Navig', icon: path.join(__dirname, 'build', 'icon.png'),
      backgroundColor: nativeTheme.shouldUseDarkColors ? '#000000' : '#ffffff',
    }, seen ? { x: b.x, y: b.y, width: b.width, height: b.height } : {}));
    if (seen && b.max) this.win.maximize();
    if (this.incog && !SMOKE) this.win.setContentProtection(true);

    this.ui = new WebContentsView({ webPreferences: { preload: path.join(__dirname, 'ui-preload.js'), session: this.uiSes, sandbox: true, contextIsolation: true, spellcheck: false } });
    this.ui.setBackgroundColor('#00000000');
    this.uiId = this.ui.webContents.id;
    uis.set(this.uiId, this);
    this.win.contentView.addChildView(this.ui);
    const uwc = this.ui.webContents;
    uwc.setWindowOpenHandler(() => ({ action: 'deny' }));
    uwc.on('will-navigate', (e) => e.preventDefault());
    uwc.on('before-input-event', (e, i) => this.key(e, i));
    uwc.on('context-menu', (_e, p) => { if (p.isEditable) Menu.buildFromTemplate(this.editMenu(p)).popup({ window: this.win }); });
    if (SMOKE) uwc.on('console-message', (e) => { if ((e.level === 'error' || e.level === 'warning') && !/inline event handler/.test(e.message)) console.log('UI', e.level, e.message, e.sourceId + ':' + e.lineNumber); });
    const init = { sysDark: nativeTheme.shouldUseDarkColors, incog: this.incog, initSettings: this.initSettings, about: this.about(), translate: cfg.translate };
    uwc.loadURL(BASE + 'chrome.html?i=' + encodeURIComponent(JSON.stringify(init)) + (o.url ? '#' + encodeURIComponent(o.url) : ''));

    for (const ev of ['resize', 'maximize', 'unmaximize', 'enter-full-screen', 'leave-full-screen']) this.win.on(ev, () => this.layout());
    this.win.on('leave-full-screen', () => { if (this.full && this.cur) this.cur.wc.executeJavaScript('document.exitFullscreen&&document.fullscreenElement&&document.exitFullscreen()').catch(() => {}); });
    this.win.on('focus', () => { if (!this.overlay && this.cur) this.cur.wc.focus(); });
    this.win.on('close', () => {
      if (this.incog) return;
      cfg.bounds = Object.assign(this.win.getNormalBounds(), { max: this.win.isMaximized() });
      saveCfg();
    });
    this.win.on('closed', () => this.dispose());
    shells.add(this);
    this.layout();
  }

  dispose() {
    shells.delete(this);
    uis.delete(this.uiId);
    for (const t of this.tabs.values()) { t.gone = true; owners.delete(t.wcId); if (!t.wc.isDestroyed()) t.wc.close(); }
    this.tabs.clear();
    if (!this.ui.webContents.isDestroyed()) this.ui.webContents.close();
    if (this.incog) { this.ses.clearStorageData(); this.ses.clearCache(); }
  }

  /* ----- Session : autorisations, téléchargements ----- */
  setup() {
    const s = this.ses;
    if (!this.uiSes.airReady) { this.uiSes.airReady = true; serve(this.uiSes, ['chrome.html', 'chrome.js', 'bridge.js', 'desktop.js', 'desktop-plus.js', 'desktop.css']); this.uiSes.setPermissionRequestHandler((_w, _p, cb) => cb(false)); }
    s.setUserAgent(UA);
    if (!s.airReady) { s.airReady = true; s.registerPreloadScript({ id: 'air-page', type: 'frame', filePath: PAGE_PREFS.preload }); serve(s, ['home.html', 'home.js', 'blocked.html', 'blocked.js', 'error.html', 'error.js']); }
    filter(s, this);
    s.setPermissionRequestHandler((wc, perm, cb, details) => {
      this.askPerm(wc, perm, details).then(cb, () => cb(false));
    });
    s.setPermissionCheckHandler((_wc, perm, origin, details) => {
      if (ALWAYS.includes(perm)) return true;
      const keys = permKeys(perm, details || {});
      if (!keys) return false;
      const h = hostOf(origin);
      return keys.every((k) => this.perms[k] !== 0 && (this.sites[h + '|' + k] === 'oui' || (perm === 'media' && this.sites[h + '|' + k] !== 'non')));
    });
    s.setDisplayMediaRequestHandler(async (req, cb) => {
      try {
        const src = (await desktopCapturer.getSources({ types: ['screen', 'window'] })).slice(0, 8);
        const r = await dialog.showMessageBox(this.win, { type: 'question', title: 'Partage d’écran', message: hostOf(req.securityOrigin) + ' veut voir ton écran. Que partager ?', buttons: src.map((x) => x.name.slice(0, 60)).concat('Refuser'), cancelId: src.length, defaultId: src.length, noLink: false });
        cb(r.response < src.length ? { video: src[r.response] } : {});
      } catch (e) { cb({}); }
    });
    if (this.onDl) return;
    this.onDl = (e, item) => {
      const name = item.getFilename();
      if (!this.perms.dl) { e.preventDefault(); this.call('onDlBlocked', item.getURL()); return; }
      item.setSaveDialogOptions({ defaultPath: path.join(app.getPath('downloads'), name) });
      let told = false;
      item.on('updated', () => {
        if (!told && item.getSavePath()) { told = true; this.call('onNotice', 'Téléchargement lancé : ' + path.basename(item.getSavePath())); }
        if (!this.win.isDestroyed()) this.win.setProgressBar(item.getTotalBytes() ? item.getReceivedBytes() / item.getTotalBytes() : 2);
      });
      item.once('done', (_e, state) => {
        if (this.win.isDestroyed()) return;
        this.win.setProgressBar(-1);
        if (state === 'completed') this.call('onNotice', 'Téléchargement terminé : ' + item.getSavePath());
        else if (state === 'interrupted') this.call('onNotice', 'Téléchargement interrompu : ' + name);
      });
    };
    if (this.incog) s.on('will-download', this.onDl);
    else { if (s.airDl) s.off('will-download', s.airDl); s.airDl = this.onDl; s.on('will-download', this.onDl); }
  }

  async askPerm(wc, perm, details) {
    if (ALWAYS.includes(perm)) return true;
    const origin = details.requestingUrl || (wc && wc.getURL()) || '';
    const h = hostOf(origin);
    if (perm === 'openExternal') {
      const u = details.externalURL || '';
      if (/^(air|airnavig|javascript|file|data|ms-msdt|search-ms):/i.test(u)) return false;
      const r = await dialog.showMessageBox(this.win, { type: 'question', title: 'Ouvrir une autre appli ?', message: (h || 'Ce site') + ' veut ouvrir une autre appli.', detail: u.slice(0, 300), buttons: ['Ouvrir', 'Annuler'], defaultId: 1, cancelId: 1, noLink: true });
      return r.response === 0;
    }
    const keys = permKeys(perm, details);
    if (!keys || !h || keys.some((k) => this.perms[k] === 0)) return false;
    if (keys.some((k) => this.sites[h + '|' + k] === 'non')) return false;
    if (keys.every((k) => this.sites[h + '|' + k] === 'oui')) return true;
    const what = keys.map((k) => PERM_NAMES[k]).join(' et ');
    const r = await dialog.showMessageBox(this.win, { type: 'question', title: 'Autorisation', message: h + ' demande l’accès ' + what + '.', buttons: ['Autoriser cette fois', 'Toujours autoriser', 'Refuser', 'Toujours refuser'], defaultId: 2, cancelId: 2, noLink: true });
    const ok = r.response < 2;
    if (r.response === 1 || r.response === 3) { keys.forEach((k) => { this.sites[h + '|' + k] = ok ? 'oui' : 'non'; }); if (!this.incog) saveCfg(); }
    this.call('onPerm', 'https://' + h + '|' + (ok ? what : 'refusé'));
    return ok;
  }

  /* ----- Interface ----- */
  js(code) {
    if (!this.ready) { if (this.queue.length < 300) this.queue.push(code); return; }
    const wc = this.ui.webContents;
    if (!wc.isDestroyed()) wc.executeJavaScript('void(' + code + ')').catch((e) => console.error('AIR js', code.slice(0, 120), e.message));
  }
  call(fn, ...args) { this.js('window.' + fn + '&&' + fn + '(' + args.map((a) => q(a === undefined ? '' : a)).join(',') + ')'); }
  about() {
    return { creator: 'Rami', brand: 'AIR', version: app.getVersion() + ' (Windows)', signer: 'Exécutable non signé : Windows peut afficher un avertissement au premier lancement.', listSource: 'StevenBlack/hosts (licence MIT)', listHome: 'https://github.com/StevenBlack/hosts', listCount: list.hosts.size, listDate: list.date, listOrigin: list.origin, listSha: list.sha, appUpdate: updateStatus, webview: 'Chromium ' + process.versions.chrome + ' (Electron ' + process.versions.electron + ')', engine: 'Chromium', passwords: vault ? vault.items.length : 0 };
  }
  pushAbout() { if (!this.ui.webContents.isDestroyed()) this.ui.webContents.send('about', this.about()); }

  layout() {
    if (this.win.isDestroyed()) return;
    const { width, height } = this.win.getContentBounds();
    this.ui.setBounds({ x: 0, y: 0, width, height });
    if (!this.cur) return;
    const n = this.barH;
    let r = { x: 0, y: STRIP + n, width, height: height - STRIP - n };
    if (this.full) r = { x: 0, y: 0, width, height };
    else if (this.pos === 'bottom') r.y = STRIP;
    else if (this.pos === 'right') r = { x: 0, y: STRIP, width: width - n, height: height - STRIP };
    this.cur.view.setBounds(r);
  }
  /* Panneau ouvert : l'interface (transparente) passe au-dessus de la page. */
  setOverlay(on) {
    if (this.overlay === on) return;
    this.overlay = on;
    if (on) { this.win.contentView.addChildView(this.ui); this.ui.webContents.focus(); }
    else if (this.cur) { this.win.contentView.addChildView(this.cur.view); this.cur.wc.focus(); }
  }

  blocked(h) {
    this.blockedQ.push(h);
    if (this.blockedT) return;
    this.blockedT = setTimeout(() => {
      this.blockedT = 0;
      this.call('onBlockedBatch', this.blockedQ.splice(0).slice(0, 300));
    }, 600);
  }

  /* ----- Onglets ----- */
  addTab(id, wcExisting) {
    const view = new WebContentsView(wcExisting ? { webContents: wcExisting } : { webPreferences: Object.assign({}, PAGE_PREFS, { session: this.ses, preload: undefined }) });
    view.setBackgroundColor('#ffffff');
    const wc = view.webContents;
    const t = { id, view, wc, wcId: wc.id, url: '', title: '', loading: false, lastInput: 0 };
    this.tabs.set(id, t);
    owners.set(wc.id, { win: this, tab: t });
    if (exts && !this.incog) exts.add(wc, this.win);
    this.wire(t);
    return t;
  }

  shown(t, url) { return url.startsWith(BASE + 'error.html') ? t.errUrl || url : url; }
  nav(t) {
    if (t.wc.isDestroyed()) return;
    if (t !== this.cur) { this.call('onTabInfo', JSON.stringify({ id: t.id, url: t.url, title: t.title })); return; }
    const hist = t.wc.navigationHistory;
    this.call('onNav', t.url, hist.canGoBack(), hist.canGoForward(), t.loading);
  }

  wire(t) {
    const wc = t.wc;
    wc.on('did-start-navigation', (d) => {
      if (!d.isMainFrame || d.isSameDocument || !d.url || d.url === 'about:blank') return;
      if (!d.url.startsWith(BASE + 'error.html')) t.errUrl = '';
      t.loading = true;
      t.url = this.shown(t, d.url);
      if (t === this.cur) this.call('onProgress', 12);
      this.nav(t);
    });
    wc.on('did-redirect-navigation', (d) => { if (d.isMainFrame) { t.url = d.url; this.nav(t); } });
    wc.on('did-navigate', (_e, url) => {
      if (url.startsWith(BASE + 'error.html')) {
        // La page en erreur ne doit pas piéger le bouton Précédent.
        const h = wc.navigationHistory;
        const i = h.getActiveIndex() - 1;
        const prev = i >= 0 && h.getEntryAtIndex(i);
        if (prev && prev.url === t.errUrl) h.removeEntryAtIndex(i);
      }
      t.url = this.shown(t, url);
      t.host = hostOf(url);
      if (isInternal(url)) t.title = '';
      this.nav(t);
      const was = t.translated;
      t.route = null;
      t.guess = '';
      t.translated = /\.translate\.goog$/.test(t.host);
      if (t.translated !== !!was && t === this.cur) this.call('onTranslateState', JSON.stringify({ on: t.translated }));
      t.pw = 0;
      this.pwState(t);
      if (t.cred && !t.cred.nav) { const c = t.cred; c.nav = true; setTimeout(() => { if (t.cred === c) this.pwOffer(t); }, 1600); }
    });
    wc.on('did-navigate-in-page', (_e, url, main) => { if (main) { t.url = this.shown(t, url); this.nav(t); } });
    wc.on('dom-ready', () => { if (t === this.cur && t.loading) this.call('onProgress', 70); });
    wc.on('did-stop-loading', () => {
      t.loading = false;
      const u = wc.getURL();
      if (u && u !== 'about:blank') t.url = this.shown(t, u);
      this.nav(t);
      // Une navigation refusée ne doit pas faire perdre le titre de la page restée ouverte.
      if (t === this.cur && t.title && isWeb(t.url) && !t.errUrl) this.call('onTitle', t.title);
      if (t === this.cur) { this.call('onProgress', 100); setTimeout(() => this.thumb(t), 700); }
    });
    wc.on('page-title-updated', (_e, title) => {
      if (isInternal(wc.getURL())) return;
      t.title = title;
      if (t === this.cur) this.call('onTitle', title); else this.nav(t);
    });
    wc.on('page-favicon-updated', (_e, icons) => { const u = icons.find((x) => /^(https:|data:image\/)/.test(x)); if (u) this.call('onFavicon', t.id, u); });
    wc.on('did-fail-load', (_e, code, _desc, url, main) => {
      if (!main || code === -3 || code === -20 || !isWeb(url)) return;
      const h = hostOf(url);
      let kind = 'net';
      let show = url;
      if (code === -310) { kind = 'http'; show = url.replace(/^https:/, 'http:'); }
      else if (t.upgraded && hostOf(t.upgraded) === h && code !== -105 && code !== -106) { kind = 'https'; show = url.replace(/^https:/, 'http:'); }
      else if (code <= -200 && code > -300) kind = 'ssl';
      else if (isPrivate(h)) kind = 'local';
      t.upgraded = '';
      t.errUrl = url;
      wc.loadURL(BASE + 'error.html#t=' + (this.theme || 'dark') + '&k=' + kind + '&u=' + encodeURIComponent(show)).catch(() => {});
    });
    /* Un site ne peut jamais ouvrir les pages internes ni utiliser leurs liens air://. */
    const guard = (e) => {
      const url = e.url;
      const inside = isInternal(wc.getURL());
      if (/^air:/i.test(url)) {
        e.preventDefault();
        if (inside && e.isMainFrame !== false) this.air(t, url);
      } else if (/^airnavig:/i.test(url) && !(inside && isInternal(url))) e.preventDefault();
      else if (/^file:/i.test(url) && !/^file:/i.test(wc.getURL())) e.preventDefault();
    };
    wc.on('will-navigate', guard);
    wc.on('will-frame-navigate', (e) => { if (!e.isMainFrame) guard(e); });
    wc.on('will-redirect', guard);
    wc.on('input-event', (_e, i) => { if (/^(mouseDown|mouseUp|rawKeyDown|keyDown|touchEnd|gestureTap)$/.test(i.type)) t.lastInput = Date.now(); });
    wc.setWindowOpenHandler((d) => {
      if (!isWeb(d.url) && d.url !== 'about:blank' && d.url !== '' && !/^blob:/.test(d.url)) return { action: 'deny' };
      if (Date.now() - t.lastInput > 2000 && !this.perms.popups) {
        if (!t.asking && isWeb(d.url)) {
          t.asking = true;
          dialog.showMessageBox(this.win, { type: 'question', title: 'Fenêtre pop-up', message: (t.host || 'Ce site') + ' veut ouvrir une fenêtre sans que tu aies cliqué.', detail: d.url.slice(0, 200), buttons: ['Bloquer', 'Ouvrir'], defaultId: 0, cancelId: 0, noLink: true })
            .then((r) => { t.asking = false; if (r.response === 1) this.call('openUrl', d.url); });
        }
        return { action: 'deny' };
      }
      const active = d.disposition !== 'background-tab';
      return {
        action: 'allow',
        outlivesOpener: true,
        createWindow: (o) => {
          const n = this.addTab('w' + Date.now().toString(36) + (++seq), o.webContents);
          n.url = d.url;
          if (active) this.select(n);
          this.call('onNewTab', JSON.stringify({ id: n.id, url: d.url, opener: t.id, active }));
          return n.wc;
        },
      };
    });
    wc.on('destroyed', () => {
      owners.delete(t.wcId);
      if (t.gone || this.win.isDestroyed()) return;
      this.drop(t);
      this.call('onTabClosed', t.id);
    });
    wc.on('render-process-gone', (_e, d) => { if (d.reason !== 'clean-exit') this.call('onNotice', 'La page a planté (' + d.reason + '). Actualise pour la rouvrir.'); });
    wc.on('enter-html-full-screen', () => { this.full = true; this.win.setFullScreen(true); this.layout(); });
    wc.on('leave-html-full-screen', () => { this.full = false; this.win.setFullScreen(false); this.layout(); });
    wc.on('found-in-page', (_e, r) => { if (r.finalUpdate) this.call('onFound', r.activeMatchOrdinal, r.matches); });
    wc.on('before-input-event', (e, i) => this.key(e, i));
    wc.on('context-menu', (_e, p) => this.pageMenu(t, p));
  }

  drop(t) {
    this.tabs.delete(t.id);
    if (this.cur === t) this.cur = null;
    try { this.win.contentView.removeChildView(t.view); } catch (e) { /* déjà retirée */ }
  }
  closeTab(id) {
    const t = this.tabs.get(id);
    if (!t) return;
    t.gone = true;
    this.drop(t);
    owners.delete(t.wcId);
    if (!t.wc.isDestroyed()) t.wc.close();
  }
  select(t) {
    const old = this.cur;
    if (old === t) return;
    this.cur = t;
    this.win.contentView.addChildView(t.view, this.overlay ? 0 : undefined);
    this.layout();
    if (old) this.win.contentView.removeChildView(old.view);
    if (exts && !this.incog) exts.active(t.wc);
    this.pwState(t);
    if (!this.overlay) t.wc.focus();
  }
  /* Onglet ouvert par l'appli elle-même ou par une extension. */
  openTab(url, active) {
    const t = this.addTab('x' + Date.now().toString(36) + (++seq));
    t.url = url;
    if (active) this.select(t);
    this.call('onNewTab', JSON.stringify({ id: t.id, url, opener: '', active }));
    if (isWeb(url) || /^chrome-extension:/i.test(url)) t.wc.loadURL(url).catch(() => {});
    else t.wc.loadURL(BASE + 'home.html').catch(() => {});
    return t;
  }
  switchTab(id, url) {
    let t = this.tabs.get(id);
    const fresh = !t;
    if (fresh) t = this.addTab(id);
    this.select(t);
    if (fresh) this.go(url || BASE + 'home.html');
    else { this.js('st.title=' + q(isInternal(t.wc.getURL()) ? '' : t.title)); this.nav(t); if (t.title && !isInternal(t.url)) this.call('onTitle', t.title); this.call('onProgress', t.loading ? 40 : 100); }
    this.call('onTranslateState', JSON.stringify({ on: !!t.translated }));
  }
  async thumb(t) {
    if (t !== this.cur || t.wc.isDestroyed() || this.win.isMinimized()) return;
    try {
      const img = await t.wc.capturePage();
      if (!img.isEmpty()) this.call('onThumb', t.id, 'data:image/jpeg;base64,' + img.resize({ width: 420 }).toJPEG(72).toString('base64'));
    } catch (e) { /* page fermée entre-temps */ }
  }

  /* ----- Navigation ----- */
  go(url) {
    const t = this.cur;
    if (!t || !url) return;
    const wc = t.wc;
    if (isInternal(url)) {
      const home = BASE + 'home.html';
      if (url.startsWith(home) && wc.getURL().startsWith(home)) wc.executeJavaScript('location.replace(' + q(url) + ')').catch(() => {});
      else wc.loadURL(url).catch(() => {});
      return;
    }
    if (/^file:/i.test(url)) {
      if (!this.perms.local) { this.call('onNotice', 'Fichiers locaux coupés dans Autorisations des sites'); return; }
    } else if (!isWeb(url) && !/^chrome-extension:/i.test(url) && url !== 'about:blank') return;
    wc.loadURL(url).catch(() => {});
  }
  reload() {
    const t = this.cur;
    if (!t) return;
    if (t.errUrl) this.go(t.errUrl); else t.wc.reload();
  }
  air(t, url) {
    const u = parse(url.replace(/^air:\/\//i, 'https://air/'));
    if (u && u.pathname.startsWith('/insecure')) {
      const target = u.searchParams.get('u') || '';
      if (!/^http:\/\//i.test(target)) return;
      this.httpAllowed.add(hostOf(target));
      t.wc.loadURL(target).catch(() => {});
      return;
    }
    if (t === this.cur) this.call('onAir', url);
  }

  /* L'interface juge l'adresse (imitations de marques…) avant l'ouverture d'un nouveau site. */
  check(t, url) {
    const h = hostOf(url);
    if (t !== this.cur || !this.ready || !h || h === t.host || isPrivate(h) || this.tested.has(h) || /(\.translate\.goog|^translate\.google\..*)$/.test(h)) return Promise.resolve(true);
    const id = 'c' + (++seq);
    return new Promise((done) => {
      const end = (ok) => { const p = this.pending.get(id); if (!p) return; clearTimeout(p.timer); this.pending.delete(id); done(ok); };
      this.pending.set(id, { end, url, timer: setTimeout(() => end(true), 2500) });
      this.call('checkNav', id, url, false);
    });
  }
  async onCheck(m) {
    const p = this.pending.get(m.id);
    if (!p) return;
    if (m.v !== 'probe') return p.end(m.v !== 'block');
    clearTimeout(p.timer);
    p.timer = setTimeout(() => p.end(true), 16000);
    this.call('onProbeStart', hostOf(p.url));
    const facts = await probe(p.url);
    if (this.pending.has(m.id)) this.call('probeVerdict', m.id, facts);
  }

  /* ----- Messages des pages (content.js) ----- */
  page(t, m) {
    if (this.pwPage(t, m)) return;
    if ('langguess' in m) { t.guess = String(m.langguess || ''); return; }
    if (t !== this.cur) return;
    if ('readerable' in m) {
      this.call('onReaderable', !!m.readerable);
      this.offer(t, String(m.lang || ''));
    }
    if (m.reading) this.call('onReading', true);
    if (m.readerFail) this.call('onNotice', 'Pas d’article à lire sur cette page');
    if (m.scan && m.scan.scam && m.scan.scam.length && isWeb(t.url)) this.call('onScamWarn', m.scan);
  }
  trTarget() { return cfg.trLang || app.getLocale().split('-')[0] || 'fr'; }
  async offer(t, lang) {
    const to = this.trTarget();
    const l = (t.guess || lang).toLowerCase().split('-')[0];
    t.lang = /^[a-z]{2,3}$/.test(l) ? l : '';
    if (!t.lang || l === to.toLowerCase().split('-')[0] || t.translated || cfg.translate === 'off' || !isWeb(t.url)) return;
    if (cfg.translate === 'auto') {
      // En automatique, uniquement sur le PC : rien n'est envoyé à Google sans que tu le demandes.
      if (await tr.route(l, to).catch(() => null) && t === this.cur && !t.translated) this.translate('do:' + to);
      return;
    }
    const names = new Intl.DisplayNames(['fr'], { type: 'language' });
    this.call('onTranslateOffer', names.of(l), names.of(to));
  }
  async translate(a) {
    const i = a.indexOf(':');
    const op = i < 0 ? a : a.slice(0, i);
    const v = i < 0 ? '' : a.slice(i + 1);
    if (op === 'mode') { cfg.translate = v; saveCfg(); }
    if (op === 'lang') { cfg.trLang = v; saveCfg(); }
    const t = this.cur;
    if (!t) return;
    if (op === 'restore') {
      if (t.route) t.wc.reload(); else if (t.original) this.go(t.original);
      return;
    }
    if (op !== 'do') return;
    if (!isWeb(t.url)) { this.call('onNotice', 'Ouvre un site web pour le traduire'); return; }
    const to = v || this.trTarget();
    if (t.route) { t.again = to; t.wc.reload(); return; }
    const url = t.wc.getURL();
    let route = null;
    try { if (t.lang) route = await tr.route(t.lang, to); } catch (e) { console.error('Catalogue', e.message); tr.lastError = e.stack; this.call('onNotice', 'Langues de traduction injoignables : vérifie ta connexion'); return; }
    if (route) {
      try {
        const mo = Math.round(await tr.size(route) / 1048576);
        this.call('onNotice', mo ? 'Téléchargement de la langue (' + mo + ' Mo, une seule fois)…' : 'Traduction sur ton PC…');
        await tr.prepare(route);
        if (t.wc.isDestroyed() || t.wc.getURL() !== url) return;
        t.route = route;
        t.translated = true;
        t.wc.send('page', { trstart: 1 });
        if (t === this.cur) this.call('onTranslateState', JSON.stringify({ on: true, doc: t.lang }));
      } catch (e) { console.error('Traduction', e); tr.lastError = e.stack; this.call('onNotice', 'Traduction impossible : ' + e.message); }
      return;
    }
    this.call('onNotice', 'Langue inconnue du traducteur du PC : traduction par Google');
    t.original = t.translated ? t.original : t.url;
    this.go('https://translate.google.com/translate?sl=auto&tl=' + encodeURIComponent(to) + '&u=' + encodeURIComponent(t.original || t.url));
  }

  /* ----- Mots de passe ----- */
  pwState(t) { if (t === this.cur) this.call('onPwState', { fields: t.pw || 0, count: t.pw && isWeb(t.url) ? vault.near(originOf(t.url)).length : 0 }); }
  pwPage(t, m) {
    if ('pwfields' in m) {
      t.pw = +m.pwfields || 0;
      // Le formulaire est revenu après l'envoi : connexion refusée, on n'enregistre pas.
      if (t.pw && t.cred && t.cred.nav && !t.cred.shown && t.cred.host === t.host) t.cred = null;
      this.pwState(t);
      return true;
    }
    if (m.creduser) { t.credUser = { user: String(m.creduser).slice(0, 300), at: Date.now() }; return true; }
    if (m.cred && typeof m.cred.pass === 'string') {
      const o = originOf(t.wc.getURL());
      if (!o || !m.cred.pass) return true;
      const user = String(m.cred.user || '') || (t.credUser && Date.now() - t.credUser.at < 300000 ? t.credUser.user : '');
      t.cred = { origin: o, host: t.host, user, pass: m.cred.pass };
      return true;
    }
    if (m.credgone) { if (t.cred && !t.cred.nav) this.pwOffer(t); return true; }
    return false;
  }
  pwOffer(t) {
    const c = t.cred;
    if (!c || c.shown || this.incog || vault.error || cfg.pwSave === false || vault.never.has(c.origin)) return;
    const same = vault.exact(c.origin).find((l) => l.u === c.user);
    if (same && same.p === c.pass) { vault.used(same); t.cred = null; return; }
    c.shown = true;
    this.cred = c;
    this.call('onPwOffer', { host: bare(c.origin), user: c.user, update: !!same });
  }
  /* Réponse donnée au seul document qui l'a demandée. */
  pwAsk(t, what, origin) {
    origin = originOf(origin);
    if (!origin) return null;
    if (what === 'grant') {
      const g = t.grant;
      t.grant = null;
      return g && g.origin === origin && Date.now() - g.at < 5000 ? g.value : null;
    }
    if (cfg.pwFill === false) return null;
    const l = vault.exact(origin)[0];
    return l ? { user: l.u, pass: l.p } : null;
  }
  pwGive(t, value) { t.grant = { origin: originOf(t.wc.getURL()), at: Date.now(), value }; t.wc.send('page', { pwask: 1 }); }
  pwMenu(t) {
    const o = isWeb(t.url) ? originOf(t.wc.getURL()) : '';
    const near = o ? vault.near(o) : [];
    return near.slice(0, 12).map((l) => ({ label: (l.u || '(sans identifiant)') + (bare(l.o) === bare(o) ? '' : ' — ' + bare(l.o)), click: () => { vault.used(l); this.pwGive(t, { user: l.u, pass: l.p }); } }))
      .concat(near.length ? [{ type: 'separator' }] : [])
      .concat(o ? [{ label: 'Proposer un mot de passe fort', click: () => this.pwGive(t, { fresh: strong() }) }] : [])
      .concat([{ label: 'Gérer les mots de passe…', click: () => this.call('show', 'pass') }]);
  }
  async unlock() {
    if (Date.now() - unlocked < 120000) return true;
    const h = await hello();
    if (h.v === 'non') return false;
    if (h.v === 'absent') {
      const r = await dialog.showMessageBox(this.win, { type: 'warning', title: 'Mots de passe', message: 'Afficher tes mots de passe ?', detail: 'Windows Hello (code, visage ou empreinte) n’est pas configuré sur ce PC : vérifie que personne ne regarde ton écran.', buttons: ['Continuer', 'Annuler'], defaultId: 1, cancelId: 1, noLink: true });
      if (r.response !== 0) return false;
    }
    unlocked = Date.now();
    return true;
  }
  pwList() { this.call('onPwList', { items: vault.list(), error: vault.error, save: cfg.pwSave !== false, fill: cfg.pwFill !== false }); shells.forEach((s) => s.pushAbout()); }
  async pw(m) {
    const l = m.id && vault.byId(m.id);
    switch (m.op) {
      case 'list': this.pwList(); break;
      case 'save': if (this.cred) { vault.put(this.cred.origin, this.cred.user, this.cred.pass); this.cred = null; this.call('onNotice', 'Mot de passe enregistré'); this.pwList(); } break;
      case 'never': if (this.cred) { vault.never.add(this.cred.origin); vault.save(); } this.cred = null; break;
      case 'no': this.cred = null; break;
      case 'menu': if (this.cur) Menu.buildFromTemplate(this.pwMenu(this.cur)).popup({ window: this.win }); break;
      case 'copyuser': if (l) { clipboard.writeText(l.u); this.call('onNotice', 'Identifiant copié'); } break;
      case 'copy':
        if (l && await this.unlock()) {
          clipboard.writeText(l.p);
          setTimeout(() => { if (clipboard.readText() === l.p) clipboard.clear(); }, 45000);
          this.call('onNotice', 'Mot de passe copié (effacé du presse-papiers dans 45 secondes)');
        }
        break;
      case 'show': if (l && await this.unlock()) this.call('onPwShow', l.g, l.p); break;
      case 'del': vault.remove(m.id); this.pwList(); break;
      case 'add':
        if (!vault.put(m.url, String(m.user || ''), String(m.pass || ''))) this.call('onNotice', vault.error || 'Indique une adresse et un mot de passe');
        this.pwList();
        break;
      case 'strong': this.call('onPwStrong', strong()); break;
      case 'opt': cfg[m.k === 'fill' ? 'pwFill' : 'pwSave'] = !!m.v; saveCfg(); break;
      case 'import': {
        const r = await dialog.showOpenDialog(this.win, { title: 'Importer un fichier CSV (Chrome, Edge, Firefox, Bitwarden…)', filters: [{ name: 'CSV', extensions: ['csv'] }], properties: ['openFile'] });
        if (!r.filePaths[0]) break;
        try { this.call('onNotice', vault.importCsv(fs.readFileSync(r.filePaths[0], 'utf8')) + ' mot(s) de passe importé(s). Pense à supprimer le fichier CSV : il n’est pas chiffré.'); }
        catch (e) { this.call('onNotice', 'Import impossible : ' + e.message); }
        this.pwList();
        break;
      }
      case 'export': {
        if (!await this.unlock()) break;
        const r = await dialog.showSaveDialog(this.win, { title: 'Exporter (fichier NON chiffré)', defaultPath: path.join(app.getPath('documents'), 'mots-de-passe-air-navig.csv'), filters: [{ name: 'CSV', extensions: ['csv'] }] });
        if (r.filePath) { fs.writeFileSync(r.filePath, vault.exportCsv()); this.call('onNotice', 'Exporté. Attention : ce fichier n’est pas chiffré.'); }
        break;
      }
      default: break;
    }
  }

  /* ----- Commandes de l'interface (les mêmes que sur Android) ----- */
  cmd(c, a) {
    const t = this.cur;
    const wc = t && t.wc;
    switch (c) {
      case 'ready':
        this.ready = true;
        this.queue.splice(0).forEach((x) => this.js(x));
        break;
      case 'go': this.go(a.trim()); break;
      case 'back': if (wc) wc.navigationHistory.goBack(); break;
      case 'fwd': if (wc) wc.navigationHistory.goForward(); break;
      case 'reload': this.reload(); break;
      case 'stop': if (wc) wc.stop(); break;
      case 'tab': {
        const m = JSON.parse(a);
        if (m.op === 'switch') this.switchTab(String(m.id), m.url);
        if (m.op === 'close') this.closeTab(m.id);
        if (m.op === 'keep') for (const id of [...this.tabs.keys()]) if (!m.ids.includes(id)) this.closeTab(id);
        if (m.op === 'thumbs' && t) this.thumb(t);
        break;
      }
      case 'bar': {
        const n = Math.max(0, Math.min(400, parseInt(a, 10) || 0));
        if (n) this.barH = n;
        this.setOverlay(!n);
        this.layout();
        break;
      }
      case 'overlay': this.setOverlay(false); break;
      case 'focusui': this.ui.webContents.focus(); break;
      case 'pos': if (['top', 'bottom', 'right'].includes(a)) { this.pos = a; this.layout(); } break;
      case 'theme': this.theme = a === 'light' ? 'light' : 'dark'; this.win.setBackgroundColor(a === 'light' ? '#ffffff' : '#000000'); break;
      case 'source': if (['dark', 'light', 'system'].includes(a)) nativeTheme.themeSource = a; break;
      case 'dark': case 'force': {
        const on = a === '1';
        if (this.look[c] === on) break;
        this.look[c] = on;
        clearTimeout(this.lookT);
        this.lookT = setTimeout(() => { if (this.cur && isWeb(this.cur.url)) this.reload(); }, 60);
        break;
      }
      case 'block': blockOn = a === '1'; break;
      case 'rules': rules = new Set(a.split(',').map((r) => r.trim().toLowerCase().replace(/^\./, '')).filter((r) => /^[a-z0-9.-]{3,253}$/.test(r)).slice(0, 5000)); verdicts = new Map(); break;
      case 'perms': a.split(',').forEach((x) => { const [k, v] = x.split('='); if (k in this.perms) this.perms[k] = v === '1' ? 1 : 0; }); break;
      case 'forgetperms':
        Object.keys(this.sites).forEach((k) => delete this.sites[k]);
        this.httpAllowed.clear();
        if (!this.incog) saveCfg();
        this.call('onNotice', 'Autorisations des sites oubliées');
        break;
      case 'clear':
        Promise.all([this.ses.clearStorageData(), this.ses.clearCache(), this.ses.clearAuthCache()]).catch(console.error);
        Object.keys(this.sites).forEach((k) => delete this.sites[k]);
        this.httpAllowed.clear();
        if (!this.incog) saveCfg();
        for (const x of this.tabs.values()) x.wc.navigationHistory.clear();
        break;
      case 'incognito': new Shell({ incog: true, initSettings: a }); break;
      case 'sandbox': if (isWeb(a)) sandbox(a); break;
      case 'openfile':
        dialog.showOpenDialog(this.win, { title: 'Ouvrir un fichier', filters: [{ name: 'Pages, images et PDF', extensions: ['html', 'htm', 'xhtml', 'svg', 'pdf', 'txt', 'png', 'jpg', 'jpeg', 'gif', 'webp'] }, { name: 'Tous les fichiers', extensions: ['*'] }], properties: ['openFile'] })
          .then((r) => { if (r.filePaths[0]) this.go(pathToFileURL(r.filePaths[0]).href); });
        break;
      case 'share': clipboard.writeText(a); this.call('onNotice', 'Lien copié'); this.call('collapse'); break;
      case 'toast': if (Notification.isSupported()) new Notification({ title: 'AIR Navig', body: a.slice(0, 200), silent: true }).show(); break;
      case 'exit': this.win.close(); break;
      case 'win':
        if (a === 'min') this.win.minimize();
        if (a === 'max') { if (this.win.isMaximized()) this.win.unmaximize(); else this.win.maximize(); }
        if (a === 'full') this.win.setFullScreen(!this.win.isFullScreen());
        if (a === 'close') this.win.close();
        break;
      case 'updlist':
        this.call('onNotice', 'Mise à jour de la liste de blocage…');
        updateList().then((m) => { this.call('onNotice', m); shells.forEach((s) => s.pushAbout()); });
        break;
      case 'update': checkUpdate(this, true); break;
      case 'restart': if (updater.ready && updater.install(true)) app.quit(); break;
      case 'autoupd': cfg.autoUpdate = a === '1'; saveCfg(); break;
      case 'passwords': this.call('show', 'pass'); break;
      case 'pw': this.pw(JSON.parse(a)).catch((e) => { console.error(e); this.call('onNotice', 'Mots de passe : ' + e.message); }); break;
      case 'addons': {
        if (!exts || this.incog) { this.call('onAddons', '[]'); break; }
        const m = a[0] === '{' ? JSON.parse(a) : { op: a };
        if (m.op === 'list') this.call('onAddons', JSON.stringify(exts.list()));
        else exts.cmd(this, m).catch((e) => { console.error(e); this.call('onNotice', 'Extension : ' + e.message.slice(0, 150)); });
        break;
      }
      case 'reader': if (wc) wc.send('page', { reader: 1 }); break;
      case 'pip':
        if (wc) wc.executeJavaScript("(async()=>{if(document.pictureInPictureElement){await document.exitPictureInPicture();return 1}const v=[...document.querySelectorAll('video')].filter(x=>x.readyState>1).sort((a,b)=>(!b.paused-!a.paused)||b.clientWidth-a.clientWidth)[0];if(!v)return 0;await v.requestPictureInPicture();return 1})()", true)
          .then((ok) => { if (!ok) this.call('onNotice', 'Aucune vidéo sur cette page'); }, () => this.call('onNotice', 'Ce site ne permet pas la vidéo en incrustation'));
        break;
      case 'translate': this.translate(a); break;
      case 'print': if (wc) wc.print({}, () => {}); break;
      case 'search': {
        if (!wc) break;
        const m = JSON.parse(a || '{}');
        if (m.q) wc.findInPage(m.q, { forward: m.forward !== false, findNext: !m.next }); else wc.stopFindInPage('clearSelection');
        break;
      }
      case 'navcheck': this.onCheck(JSON.parse(a)); break;
      case 'probeverdict': {
        const m = JSON.parse(a);
        if (m.ok && m.host) { this.tested.add(m.host); this.tested.add('www.' + m.host); }
        const p = this.pending.get(m.id);
        if (p) p.end(m.ok !== false);
        break;
      }
      case 'probe':
        if (!isWeb(a)) break;
        this.call('onProbeStart', hostOf(a));
        probe(a).then((f) => this.call('probeReport', f));
        break;
      default: break; // Commandes propres à Android : ignorées.
    }
  }

  /* ----- Clavier et menus ----- */
  key(e, i) {
    if (i.type !== 'keyDown') return;
    const k = i.key.toLowerCase();
    const ctrl = i.control || i.meta;
    let act = null;
    if (ctrl && !i.alt) {
      if (i.shift) act = { t: 'reopen', n: 'incognito', p: 'incognito', tab: 'prev', o: 'bookmarks', r: '!hard', i: '!dev' }[k];
      else act = { t: 'newtab', w: 'close', l: 'address', k: 'address', f: 'find', d: 'bookmark', h: 'history', n: 'newtab', p: '!print', r: '!reload', o: '!open', tab: 'next', '+': '!in', '=': '!in', '-': '!out', 0: '!zero', 'à': '!zero' }[k];
      if (!act && /^Digit[1-9]$/.test(i.code)) act = 'tab' + i.code[5];
      if (!act && i.code === 'NumpadAdd') act = '!in';
      if (!act && i.code === 'NumpadSubtract') act = '!out';
    } else if (i.alt && !ctrl) act = { arrowleft: '!back', arrowright: '!fwd', home: 'home', d: 'address' }[k];
    else act = { f5: '!reload', f6: 'address', f11: '!full', f12: '!dev', f3: 'find' }[k];
    if (!act) return;
    e.preventDefault();
    if (act[0] !== '!') { this.call('onKey', act); return; }
    const wc = this.cur && this.cur.wc;
    if (!wc) return;
    const zoom = (d) => wc.setZoomLevel(d === 0 ? 0 : Math.max(-4, Math.min(6, wc.getZoomLevel() + d)));
    ({
      '!reload': () => this.reload(), '!hard': () => wc.reloadIgnoringCache(), '!dev': () => wc.toggleDevTools(), '!print': () => this.cmd('print', ''),
      '!open': () => this.cmd('openfile', ''), '!in': () => zoom(0.5), '!out': () => zoom(-0.5), '!zero': () => zoom(0),
      '!back': () => this.cmd('back', ''), '!fwd': () => this.cmd('fwd', ''), '!full': () => this.cmd('win', 'full'),
    })[act]();
  }
  editMenu(p) {
    const f = p.editFlags;
    return [
      { label: 'Annuler', role: 'undo', enabled: f.canUndo }, { type: 'separator' },
      { label: 'Couper', role: 'cut', enabled: f.canCut }, { label: 'Copier', role: 'copy', enabled: f.canCopy }, { label: 'Coller', role: 'paste', enabled: f.canPaste },
      { type: 'separator' }, { label: 'Tout sélectionner', role: 'selectAll' },
    ];
  }
  pageMenu(t, p) {
    const wc = t.wc;
    const m = [];
    const sep = () => { if (m.length && m[m.length - 1].type !== 'separator') m.push({ type: 'separator' }); };
    if (isWeb(p.linkURL)) {
      m.push({ label: 'Ouvrir dans un nouvel onglet', click: () => this.call('openUrlBg', p.linkURL) },
        { label: 'Ouvrir dans le bac à sable', click: () => sandbox(p.linkURL) },
        { label: 'Copier l’adresse du lien', click: () => clipboard.writeText(p.linkURL) });
      sep();
    }
    if (p.mediaType === 'image' && p.srcURL) {
      m.push({ label: 'Enregistrer l’image…', click: () => wc.downloadURL(p.srcURL) }, { label: 'Copier l’image', click: () => wc.copyImageAt(p.x, p.y) });
      sep();
    }
    if (p.isEditable) {
      (p.dictionarySuggestions || []).slice(0, 4).forEach((s) => m.push({ label: s, click: () => wc.replaceMisspelling(s) }));
      sep();
      if (p.formControlType === 'input-password' || t.pw) { m.push({ label: 'Mots de passe', submenu: this.pwMenu(t) }); sep(); }
      m.push(...this.editMenu(p));
    } else if (p.selectionText.trim()) {
      const s = p.selectionText.trim();
      m.push({ label: 'Copier', role: 'copy' }, { label: 'Rechercher « ' + s.slice(0, 30) + (s.length > 30 ? '…' : '') + ' »', click: () => this.call('searchText', s.slice(0, 500)) });
    } else if (!isWeb(p.linkURL)) {
      const h = wc.navigationHistory;
      m.push({ label: 'Précédent', enabled: h.canGoBack(), click: () => h.goBack() }, { label: 'Suivant', enabled: h.canGoForward(), click: () => h.goForward() }, { label: 'Actualiser', click: () => this.reload() },
        { type: 'separator' }, { label: 'Imprimer…', click: () => this.cmd('print', '') });
    }
    if (exts && !this.incog) { const x = exts.ece.getContextMenuItems(wc, p); if (x.length) { sep(); m.push(...x); } }
    sep();
    m.push({ label: 'Inspecter', click: () => wc.inspectElement(p.x, p.y) });
    Menu.buildFromTemplate(m).popup({ window: this.win });
  }
}

/* ======================= Bac à sable ======================= */
function sandbox(url) {
  const ses = session.fromPartition('bac-' + (++seq));
  ses.setUserAgent(UA);
  filter(ses, { httpAllowed: new Set([hostOf(url)]) });
  ses.setPermissionRequestHandler((_w, _p, cb) => cb(false));
  ses.setPermissionCheckHandler(() => false);
  ses.on('will-download', (e) => e.preventDefault());
  const w = new BrowserWindow({ width: 1100, height: 760, autoHideMenuBar: true, icon: path.join(__dirname, 'build', 'icon.png'), title: 'Bac à sable', webPreferences: { session: ses, sandbox: true, contextIsolation: true, nodeIntegration: false } });
  w.removeMenu();
  const wc = w.webContents;
  const title = () => w.setTitle('Bac à sable (rien n’est gardé) — ' + (hostOf(wc.getURL()) || hostOf(url)));
  w.on('page-title-updated', (e) => { e.preventDefault(); title(); });
  wc.on('did-navigate', title);
  wc.on('will-navigate', (e) => { if (!isWeb(e.url)) e.preventDefault(); });
  wc.setWindowOpenHandler((d) => { if (isWeb(d.url)) wc.loadURL(d.url).catch(() => {}); return { action: 'deny' }; });
  w.on('closed', () => { ses.clearStorageData(); ses.clearCache(); });
  wc.loadURL(url).catch(() => {});
  return w;
}

/* ======================= Test d'un site avant ouverture ======================= */
function probe(url) {
  return new Promise((done) => {
    const ses = session.fromPartition('sonde-' + (++seq));
    ses.setUserAgent(UA);
    const f = { url, final: url, redirects: 0, hosts: [hostOf(url)], apps: [], popups: 0, downloads: [], apk: false, fullscreen: false, perms: [], alerts: 0, beforeUnload: false, error: false, loaded: false };
    const add = (l, v) => { if (v && !l.includes(v)) l.push(v); };
    filter(ses, { httpAllowed: new Set([hostOf(url)]) });
    ses.setPermissionRequestHandler((_w, p, cb, d) => {
      cb(false);
      if (p === 'openExternal') add(f.apps, String(d.externalURL || '').split(':')[0]);
      else if (p === 'fullscreen') f.fullscreen = true;
      else (permKeys(p, d) || []).forEach((k) => add(f.perms, { mic: 'micro', cam: 'caméra', geo: 'position', notifications: 'notifications', clipboard: 'presse-papiers' }[k]));
    });
    ses.setPermissionCheckHandler(() => false);
    ses.on('will-download', (e, item) => { e.preventDefault(); add(f.downloads, item.getFilename()); if (/\.(exe|msi|msix|bat|cmd|scr|ps1|vbs|js|jar|lnk|iso|img|apk)$/i.test(item.getFilename())) f.apk = true; });
    const w = new BrowserWindow({ show: false, width: 1100, height: 760, webPreferences: Object.assign({}, PAGE_PREFS, { session: ses, disableDialogs: true, plugins: false }) });
    const wc = w.webContents;
    const id = wc.id;
    wc.setAudioMuted(true);
    let over = false;
    const finish = () => {
      if (over) return;
      over = true;
      clearTimeout(max);
      if (!w.isDestroyed()) { f.final = wc.getURL() || f.final; w.destroy(); }
      owners.delete(id);
      ses.clearStorageData();
      done(f);
    };
    const max = setTimeout(finish, 9000);
    owners.set(id, { probe: (m) => { if (m.scan) f.scan = m.scan; } });
    wc.setWindowOpenHandler(() => { f.popups++; return { action: 'deny' }; });
    wc.on('will-navigate', (e) => { if (!isWeb(e.url)) e.preventDefault(); });
    wc.on('did-redirect-navigation', (d) => { if (d.isMainFrame) { f.redirects++; add(f.hosts, hostOf(d.url)); } });
    wc.on('did-navigate', (_e, u) => add(f.hosts, hostOf(u)));
    wc.on('did-finish-load', () => { f.loaded = true; setTimeout(finish, 2500); });
    wc.on('did-fail-load', (_e, code, _d, _u, main) => { if (main && code !== -3) { f.error = true; finish(); } });
    wc.loadURL(url).catch(() => {});
  });
}

/* ======================= Mises à jour de l'exe ======================= */
let updateStatus = 'versions Windows publiées sur GitHub';
/* Notifications Windows + barre dans l'application. */
let told = '';
const toasts = new Set();
function toast(title, body, click) {
  if (!Notification.isSupported()) return null;
  const n = new Notification({ title, body, icon: path.join(__dirname, 'build', 'icon.png') });
  toasts.add(n); // gardée en mémoire, sinon le clic peut se perdre
  const end = () => toasts.delete(n);
  n.on('click', () => { end(); const s = [...shells].find((x) => !x.incog) || [...shells][0]; if (s) { if (s.win.isMinimized()) s.win.restore(); s.win.focus(); if (click) click(s); } });
  n.on('close', end);
  n.show();
  return n;
}
const engineText = (u) => (u.engine ? ' avec le moteur Chromium ' + u.engine : '');
function announce(u) {
  if (told === u.v) return;
  told = u.v;
  toast('Mise à jour prête', 'AIR Navig ' + u.v + engineText(u) + ' s’installera à la fermeture. Clique pour redémarrer maintenant.', (s) => askRestart(s));
  shells.forEach((s) => s.call('onUpdateReady', { v: u.v, engine: u.engine || '' }));
}
/* Premier lancement après une mise à jour : on le dit. */
function sayUpdated(win) {
  const now = app.getVersion();
  const old = cfg.lastVersion;
  const oldEngine = cfg.lastEngine;
  if (old === now) return;
  cfg.lastVersion = now;
  cfg.lastEngine = process.versions.chrome;
  saveCfg();
  if (!old) return;
  const m = 'Version ' + now + (oldEngine && oldEngine !== process.versions.chrome ? ', moteur Chromium ' + process.versions.chrome : '');
  toast('AIR Navig est à jour', m);
  win.call('onNotice', 'AIR Navig mis à jour : ' + m);
}
async function checkUpdate(win, manual) {
  const say = (m) => win.call('onNotice', m);
  try {
    if (updater.ready && manual) { askRestart(win); return; }
    const u = await updater.find();
    if (!u) { updateStatus = 'à jour'; if (manual) say('AIR Navig est à jour (' + app.getVersion() + ')'); }
    else if (updater.can() && u.file && (manual || cfg.autoUpdate !== false)) {
      updateStatus = 'téléchargement de la version ' + u.v;
      if (manual) say('Téléchargement de la version ' + u.v + '…');
      shells.forEach((s) => s.pushAbout());
      await updater.download(u);
      updateStatus = 'version ' + u.v + ' prête, installée à la fermeture';
      announce(u);
      if (manual) askRestart(win);
    } else {
      updateStatus = 'version ' + u.v + ' disponible';
      if (!manual) { if (told !== u.v) { told = u.v; toast('Nouvelle version disponible', 'AIR Navig ' + u.v + engineText(u) + '. Clique pour ouvrir la page.', () => win.call('openUrl', 'https://github.com/' + REPO + '/releases/tag/' + u.tag)); say('Nouvelle version ' + u.v + ' disponible (Menu › À propos)'); } }
      else win.call('openUrl', 'https://github.com/' + REPO + '/releases/tag/' + u.tag);
    }
  } catch (e) {
    updateStatus = 'vérification impossible';
    if (manual) say('Mise à jour impossible (' + e.message + ')');
  }
  shells.forEach((s) => s.pushAbout());
}
async function askRestart(win) {
  const r = await dialog.showMessageBox(win.win, { type: 'info', title: 'Mise à jour', message: 'AIR Navig ' + updater.ready.v + ' est prêt.', detail: 'Tes onglets, réglages et mots de passe sont gardés.', buttons: ['Redémarrer maintenant', 'À la fermeture'], cancelId: 1, noLink: true });
  if (r.response === 0 && updater.install(true)) app.quit();
}
app.on('quit', () => { if (updater && updater.ready && !SMOKE && cfg.autoUpdate !== false) updater.install(false); });

/* ======================= Messages ======================= */
ipcMain.on('ui', (e, c, a) => {
  const s = uis.get(e.sender.id);
  if (!s || e.senderFrame !== e.sender.mainFrame) return;
  try { s.cmd(c, a); } catch (err) { console.error('Commande ' + c, err); }
});
ipcMain.on('page', (e, m) => {
  const o = owners.get(e.sender.id);
  if (!o || !m || typeof m !== 'object') return;
  if (m.readerPrefs && typeof m.readerPrefs === 'object') {
    const p = m.readerPrefs;
    cfg.reader = { size: Math.max(14, Math.min(32, +p.size || 19)), theme: ['light', 'sepia', 'dark'].includes(p.theme) ? p.theme : 'light', serif: !!p.serif };
    saveCfg();
  } else if (o.probe) o.probe(m);
  else o.win.page(o.tab, m);
});
ipcMain.handle('page-ask', (e, what) => {
  const o = owners.get(e.sender.id);
  if (!e.senderFrame || e.senderFrame !== e.sender.mainFrame) return null;
  if (what === 'login' || what === 'grant') return o && o.win ? o.win.pwAsk(o.tab, what, e.senderFrame.url) : null;
  if (what === 'reader') return cfg.reader || null;
  return what === 'look' && o && o.win ? o.win.look : null;
});

ipcMain.handle('page-tr', async (e, texts) => {
  const o = owners.get(e.sender.id);
  if (!o || !o.tab || !o.tab.route || !Array.isArray(texts)) return null;
  return tr.translate(o.tab.route, texts.slice(0, 200).map((x) => String(x).slice(0, 20000))).catch((err) => { tr.lastError = err.stack; throw err; });
});

/* ======================= Démarrage ======================= */
function argUrl(argv) {
  for (const a of argv.slice(1).reverse()) {
    if (isWeb(a)) return a;
    if (/\.(html?|xhtml|svg|pdf)$/i.test(a) && fs.existsSync(a)) return pathToFileURL(path.resolve(a)).href;
  }
  return '';
}
app.on('second-instance', (_e, argv) => {
  const s = [...shells].find((x) => !x.incog) || new Shell();
  if (s.win.isMinimized()) s.win.restore();
  s.win.focus();
  const u = argUrl(argv);
  if (u) s.call('openUrl', u);
});
app.on('window-all-closed', () => { if (!SMOKE) app.quit(); });
process.on('uncaughtException', (e) => { console.error(e); if (SMOKE) app.exit(1); });

app.whenReady().then(() => {
  app.setAppUserModelId('app.airnavig.windows');
  Menu.setApplicationMenu(null);
  try { cfg = Object.assign(cfg, JSON.parse(fs.readFileSync(cfgFile(), 'utf8'))); } catch (e) { /* premier lancement */ }
  UA = session.defaultSession.getUserAgent().replace(/ (Electron|AIR Navig|AIRNavig|air-navig-windows)\/[^ ]+/gi, '');
  loadList();
  if (SMOKE && process.platform === 'linux') require('electron').safeStorage.setUsePlainTextEncryption(true);
  vault = new Vault(path.join(app.getPath('userData'), 'logins.bin'));
  tr = new Translator(app.getPath('userData'), __dirname);
  updater = new Updater(REPO);
  const byWc = (wc) => { const o = owners.get(wc.id); return o && o.win ? o : null; };
  const normal = () => [...shells].filter((s) => !s.incog);
  exts = new Extensions(session.fromPartition('persist:web'), path.join(app.getPath('userData'), 'Extensions'), {
    cfg, save: saveCfg,
    byWindow: (id) => normal().find((s) => s.win.id === id),
    focused: () => normal().find((s) => s.win.isFocused()) || normal()[0],
    select: (wc) => { const o = byWc(wc); if (o && o.win.cur !== o.tab) o.win.call('selectTab', o.tab.id); },
    remove: (wc) => { const o = byWc(wc); if (o && o.win.tabs.has(o.tab.id)) o.win.call('onTabClosed', o.tab.id); },
    changed: () => normal().forEach((s) => s.call('onAddons', JSON.stringify(exts.list()))),
  });
  exts.start().catch((e) => console.error('Extensions', e));
  nativeTheme.on('updated', () => { if (nativeTheme.themeSource === 'system') shells.forEach((s) => s.call('onSysDark', nativeTheme.shouldUseDarkColors)); });
  const u = argUrl(process.argv);
  const main = new Shell({ url: isWeb(u) ? u : '' });
  if (u && !isWeb(u)) main.call('openUrl', u);
  if (SMOKE) { require('./smoke.js').run({ main, Shell, probe, sandbox, UA, list, shells, vault, tr, exts, toast, Updater, hello, cfg }); return; }
  setTimeout(() => sayUpdated(main), 2500);
  const stale = () => { try { return Date.now() - fs.statSync(listFile()).mtimeMs > 7 * 864e5; } catch (e) { return true; } };
  setInterval(() => { if (shells.size && !updater.ready) checkUpdate([...shells][0], false); }, 6 * 3600e3);
  setTimeout(() => { checkUpdate(main, false); if (stale()) updateList().then(() => shells.forEach((s) => s.pushAbout())); }, 8000);
});
