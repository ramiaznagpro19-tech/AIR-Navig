/* Mise à jour, après accord de l'utilisateur : télécharge le nouvel installateur depuis les « Releases » du dépôt, vérifie son
 * empreinte SHA-256 annoncée par GitHub, puis l'installe et relance AIR Navig. */
'use strict';
const { app, net } = require('electron');
const { spawn } = require('child_process');
const crypto = require('crypto');
const fs = require('fs');
const path = require('path');

const num = (v) => v.split('.').reduce((n, x) => n * 100000 + (parseInt(x, 10) || 0), 0);
class Updater {
  constructor(repo, opts = {}) {
    this.api = opts.api || 'https://api.github.com/repos/' + repo + '/releases?per_page=50';
    this.prefix = opts.prefix || 'https://github.com/' + repo + '/releases/download/';
    this.version = opts.version || app.getVersion();
    this.dir = path.join(app.getPath('userData'), 'maj');
    this.portable = !!process.env.PORTABLE_EXECUTABLE_FILE;
    this.ready = null;
  }
  can() { return process.platform === 'win32' && app.isPackaged && !this.portable; }
  async find() {
    const r = await net.fetch(this.api, { headers: { accept: 'application/vnd.github+json' }, cache: 'no-store' });
    if (!r.ok) throw new Error('HTTP ' + r.status);
    const best = (await r.json())
      .filter((x) => !x.draft && /^windows-v\d+\.\d+\.\d+$/.test(x.tag_name))
      .map((x) => ({ v: x.tag_name.slice(9), tag: x.tag_name, engine: (/Chromium (\d+(?:\.\d+)+)/.exec(x.body || '') || [])[1] || '', file: (x.assets || []).find((a) => /^AIR-Navig-Installateur-.*\.exe$/.test(a.name)) }))
      .sort((a, b) => num(b.v) - num(a.v))[0];
    return best && num(best.v) > num(this.version) ? best : null;
  }
  download(u) {
    if (this.ready && this.ready.v === u.v) return Promise.resolve(this.ready);
    if (!this.job) this.job = this.fetchFile(u).finally(() => { this.job = null; });
    return this.job;
  }
  async fetchFile(u) {
    const want = u.file && /^sha256:([0-9a-f]{64})$/.exec(u.file.digest || '');
    if (!want || !u.file.browser_download_url.startsWith(this.prefix)) throw new Error('fichier sans empreinte');
    fs.mkdirSync(this.dir, { recursive: true });
    const p = path.join(this.dir, 'AIR-Navig-' + u.v + '.exe');
    const sha = (f) => new Promise((ok, no) => { const h = crypto.createHash('sha256'); fs.createReadStream(f).on('data', (d) => h.update(d)).on('end', () => ok(h.digest('hex'))).on('error', no); });
    if (!fs.existsSync(p) || (await sha(p)) !== want[1]) {
      for (const f of fs.readdirSync(this.dir)) fs.rmSync(path.join(this.dir, f), { force: true });
      const r = await net.fetch(u.file.browser_download_url);
      if (!r.ok) throw new Error('HTTP ' + r.status);
      const out = fs.createWriteStream(p + '.tmp');
      const { Readable } = require('stream');
      await require('stream/promises').pipeline(Readable.fromWeb(r.body), out);
      if ((await sha(p + '.tmp')) !== want[1]) { fs.rmSync(p + '.tmp', { force: true }); throw new Error('empreinte incorrecte, fichier refusé'); }
      fs.renameSync(p + '.tmp', p);
    }
    this.ready = { v: u.v, path: p };
    return this.ready;
  }
  /* Installe sans question ; relance AIR Navig si demandé. */
  install(relaunch) {
    if (!this.ready || this.done) return false;
    this.done = true;
    spawn(this.ready.path, ['--updated', '/S'].concat(relaunch ? ['--force-run'] : []), { detached: true, stdio: 'ignore' }).unref();
    return true;
  }
}
module.exports = { Updater };
