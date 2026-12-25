/* Traduction sur le PC : moteur Bergamot + modèles de Firefox Translations, téléchargés une fois depuis Mozilla.
 * Le texte des pages ne quitte jamais l'ordinateur. */
'use strict';
const { net } = require('electron');
const crypto = require('crypto');
const fs = require('fs');
const path = require('path');
const zlib = require('zlib');
const { Worker } = require('worker_threads');

// Catalogue public de Mozilla (https://github.com/mozilla/translations) ; modèles sous licence MPL-2.0.
const REGISTRY = 'https://storage.googleapis.com/moz-fx-translations-data--303e-prod-translations-data/db/models.json';
const HOST = 'https://storage.googleapis.com/';
const ARCH = ['base-memory', 'tiny', 'base'];
const ALIAS = { 'zh-cn': ['zh-hans', 'zh'], 'zh-tw': ['zh-hant'], zh: ['zh-hans', 'zh'], no: ['nb', 'no', 'nn'], nb: ['nb', 'no'], tl: ['tl', 'fil'], he: ['he', 'iw'] };
const names = (l) => { l = String(l || '').toLowerCase(); return ALIAS[l] || [l, l.split('-')[0]]; };
const real = (dir) => dir.replace(/app\.asar(?=[\\/])/, 'app.asar.unpacked');

class Translator {
  constructor(dataDir, appDir) {
    this.dir = path.join(dataDir, 'traduction');
    this.app = real(appDir + path.sep);
    this.seq = 0;
    this.wait = new Map();
    this.ready = new Map();
  }

  async get(url) {
    const r = await net.fetch(url, { credentials: 'omit' });
    if (!r.ok) throw new Error('HTTP ' + r.status);
    return Buffer.from(await r.arrayBuffer());
  }

  /* Catalogue des langues : gardé une semaine. */
  catalog() {
    if (!this.cat) this.cat = this.loadCatalog().catch((e) => { this.cat = null; throw e; });
    return this.cat;
  }
  async loadCatalog() {
    fs.mkdirSync(this.dir, { recursive: true });
    const f = path.join(this.dir, 'catalogue.json');
    let data = null;
    try { if (Date.now() - fs.statSync(f).mtimeMs < 7 * 864e5) data = JSON.parse(fs.readFileSync(f, 'utf8')); } catch (e) { /* à télécharger */ }
    if (!data || !data.models) {
      try { data = JSON.parse((await this.get(REGISTRY)).toString('utf8')); fs.writeFileSync(f, JSON.stringify(data)); }
      catch (e) { try { data = JSON.parse(fs.readFileSync(f, 'utf8')); } catch (x) { throw e; } }
    }
    const base = String(data.baseUrl || '').replace(/\/?$/, '/');
    if (!base.startsWith(HOST)) throw new Error('catalogue inattendu');
    const best = new Map();
    for (const e of Object.values(data.models).flat()) {
      const F = e.files || {};
      if (!/^Release/.test(e.releaseStatus || '') || !ARCH.includes(e.architecture) || !F.model || !F.lexicalShortlist || !(F.vocab || (F.srcVocab && F.trgVocab))) continue;
      const key = (e.sourceLanguage + '>' + e.targetLanguage).toLowerCase();
      const rank = ARCH.indexOf(e.architecture);
      if (best.has(key) && best.get(key).rank <= rank) continue;
      const one = (x) => x && { url: base + x.path, id: crypto.createHash('sha256').update(x.path).digest('hex').slice(0, 32), hash: x.uncompressedHash || '', size: x.uncompressedSize || 0 };
      best.set(key, { rank, name: F.model.path, files: [F.model, F.lexicalShortlist].concat(F.vocab ? [F.vocab] : [F.srcVocab, F.trgVocab]).map(one) });
    }
    return best;
  }

  /* Chemin de traduction : direct, ou en passant par l'anglais. null si la langue n'est pas connue. */
  async route(from, to) {
    const cat = await this.catalog();
    const find = (a, b) => { for (const x of names(a)) for (const y of names(b)) if (cat.has(x + '>' + y)) return { from: x, to: y }; return null; };
    const direct = find(from, to);
    if (direct) return [direct];
    const a = find(from, 'en');
    const b = find('en', to);
    return a && b ? [a, b] : null;
  }
  /* Taille approximative du téléchargement (les fichiers voyagent compressés). */
  async size(route) {
    const cat = await this.catalog();
    let n = 0;
    for (const m of route) for (const f of cat.get(m.from + '>' + m.to).files) if (!fs.existsSync(path.join(this.dir, f.id))) n += f.size;
    return n * 0.75;
  }
  async file(f) {
    const p = path.join(this.dir, f.id);
    const good = (b) => b.length > 1000 && (!f.hash || crypto.createHash('sha256').update(b).digest('hex') === f.hash);
    let b = null;
    try { b = fs.readFileSync(p); } catch (e) { /* pas encore téléchargé */ }
    if (!b || !good(b)) {
      b = await this.get(f.url);
      if (b[0] === 0x1f && b[1] === 0x8b) b = zlib.gunzipSync(b);
      if (!good(b)) throw new Error('fichier de langue abîmé');
      fs.writeFileSync(p + '.tmp', b);
      fs.renameSync(p + '.tmp', p);
    }
    return b.buffer.slice(b.byteOffset, b.byteOffset + b.length);
  }

  start() {
    if (this.worker) return;
    const w = new Worker(path.join(this.app, 'tr-worker.js'), { workerData: { dir: path.join(this.app, 'gen', 'bergamot') } });
    this.worker = w;
    this.ready.clear();
    const dead = this.dead = (e) => { if (this.worker !== w) return; this.worker = null; this.init = null; this.ready.clear(); for (const p of this.wait.values()) p.reject(e); this.wait.clear(); };
    w.on('message', (m) => { const p = this.wait.get(m.id); if (!p) return; this.wait.delete(m.id); if (m.error) p.reject(new Error(m.error.message)); else p.resolve(m.result); });
    w.on('error', dead);
    w.on('exit', () => dead(new Error('traducteur arrêté')));
    w.unref();
    this.init = this.call('initialize', { cacheSize: 0 });
  }
  call(name, ...args) {
    clearTimeout(this.idle);
    this.idle = setTimeout(() => this.stop(), 5 * 60000); // libère la mémoire
    return new Promise((resolve, reject) => { const id = ++this.seq; this.wait.set(id, { resolve, reject }); this.worker.postMessage({ id, name, args }); });
  }
  stop() { if (this.worker) this.worker.terminate(); }

  prepare(route) {
    this.start();
    this.free(route);
    return Promise.all(route.map((m) => {
      const key = m.from + '>' + m.to;
      if (this.ready.has(key)) return this.ready.get(key);
      const job = (async () => {
        const s = (await this.catalog()).get(key);
        const [model, shortlist, ...vocabs] = await Promise.all(s.files.map((f) => this.file(f)));
        await this.init;
        await this.call('loadTranslationModel', m, { model, shortlist, vocabs, config: /intgemm8\.bin/.test(s.name) ? { 'gemm-precision': 'int8shiftAll' } : {} });
      })();
      this.ready.set(key, job);
      job.catch(() => this.ready.delete(key));
      return job;
    }));
  }
  /* Le moteur a peu de mémoire : on ne garde que trois langues chargées à la fois. */
  free(route) {
    const need = route.map((m) => m.from + '>' + m.to);
    const extra = need.filter((k) => !this.ready.has(k)).length;
    for (const k of [...this.ready.keys()]) {
      if (this.ready.size + extra <= 3) break;
      if (need.includes(k)) continue;
      const [from, to] = k.split('>');
      this.ready.delete(k);
      this.call('freeTranslationModel', { from, to }).catch(() => {});
    }
  }
  async run(route, texts) {
    await this.prepare(route);
    const r = await this.call('translate', { models: route, texts: texts.map((text) => ({ text, html: true, qualityScores: false })) });
    return r.map((x) => x.target.text);
  }
  async translate(route, texts) {
    const w = this.worker;
    try { return await this.run(route, texts); } catch (e) {
      // Moteur planté : on en relance un neuf, une seule fois.
      if (this.worker && (!w || this.worker === w)) { const old = this.worker; this.dead(new Error('traducteur relancé')); old.terminate(); }
      return this.run(route, texts);
    }
  }
}
module.exports = { Translator };
