/* Gestionnaire de mots de passe : fichier chiffré par Windows (DPAPI, lié à ta session Windows). Équivalent de Passwords.java. */
'use strict';
const { safeStorage } = require('electron');
const { execFile } = require('child_process');
const crypto = require('crypto');
const fs = require('fs');

function originOf(url) {
  url = String(url || '').trim();
  if (!url) return '';
  if (!url.includes('://')) url = 'https://' + url;
  try { const u = new URL(url); return /^https?:$/.test(u.protocol) && u.hostname ? u.protocol + '//' + u.host.toLowerCase() : ''; } catch (e) { return ''; }
}
const bare = (o) => o.replace(/^https?:\/\/(www\.)?/, '');
const domain = (o) => bare(o).replace(/:\d+$/, '');

function csvParse(text) {
  const rows = [];
  let row = [], f = '', quoted = false;
  text = text.replace(/^\uFEFF/, '');
  for (let i = 0; i < text.length; i++) {
    const c = text[i];
    if (quoted) { if (c === '"') { if (text[i + 1] === '"') { f += '"'; i++; } else quoted = false; } else f += c; }
    else if (c === '"') quoted = true;
    else if (c === ',') { row.push(f); f = ''; }
    else if (c === '\n') { row.push(f); rows.push(row); row = []; f = ''; }
    else if (c !== '\r') f += c;
  }
  if (f || row.length) { row.push(f); rows.push(row); }
  return rows;
}

class Vault {
  constructor(file) {
    this.file = file;
    this.items = [];
    this.never = new Set();
    this.error = '';
    if (!safeStorage.isEncryptionAvailable()) { this.error = 'Le chiffrement de Windows n’est pas disponible : les mots de passe ne sont pas enregistrés.'; return; }
    if (!fs.existsSync(file)) return;
    try {
      const j = JSON.parse(safeStorage.decryptString(fs.readFileSync(file)));
      this.items = j.items || [];
      this.never = new Set(j.never || []);
    } catch (e) {
      // On garde le fichier illisible (autre compte Windows, disque copié…) au lieu de l'écraser.
      try { fs.renameSync(file, file + '.illisible-' + Date.now()); } catch (x) { this.error = 'Fichier des mots de passe illisible'; }
    }
  }
  save() {
    if (this.error) return;
    const b = safeStorage.encryptString(JSON.stringify({ items: this.items, never: [...this.never] }));
    fs.writeFileSync(this.file + '.tmp', b);
    fs.renameSync(this.file + '.tmp', this.file);
  }
  list() { return this.items.map((l) => ({ id: l.g, host: bare(l.o), url: l.o, user: l.u })).sort((a, b) => a.host.localeCompare(b.host) || a.user.localeCompare(b.user)); }
  byId(id) { return this.items.find((l) => l.g === id); }
  put(origin, user, pass, noSave) {
    origin = originOf(origin);
    if (!origin || !pass || this.error) return null;
    const now = Date.now();
    let l = this.items.find((x) => x.o === origin && x.u === (user || ''));
    if (!l) { l = { g: crypto.randomUUID(), o: origin, u: user || '', c: now, x: 0 }; this.items.push(l); }
    if (l.p !== pass) { l.p = pass; l.m = now; }
    if (!noSave) this.save();
    return l;
  }
  remove(id) { this.items = this.items.filter((l) => l.g !== id); this.save(); }
  used(l) { l.x = Date.now(); this.save(); }
  /* Même site exactement (à « www. » près), et jamais un mot de passe https sur une page http. */
  exact(origin) {
    const h = bare(origin);
    return this.items.filter((l) => bare(l.o) === h && !(l.o.startsWith('https:') && !origin.startsWith('https:'))).sort((a, b) => (b.x || 0) - (a.x || 0));
  }
  /* Comptes proposés dans le menu : aussi les sous-domaines du même site. */
  near(origin) {
    const d = domain(origin);
    const e = this.exact(origin);
    return e.concat(this.items.filter((l) => !e.includes(l) && !(l.o.startsWith('https:') && !origin.startsWith('https:')) && (domain(l.o).endsWith('.' + d) || (domain(l.o).includes('.') && d.endsWith('.' + domain(l.o))))));
  }
  importCsv(text) {
    const rows = csvParse(text);
    const head = (rows.shift() || []).map((h) => h.trim().toLowerCase());
    const col = (...n) => n.map((x) => head.indexOf(x)).find((i) => i >= 0);
    const cu = col('url', 'login_uri', 'website', 'origin', 'web site', 'site', 'hostname');
    const cn = col('username', 'login_username', 'user', 'login', 'email', 'identifiant');
    const cp = col('password', 'login_password', 'mot de passe', 'pass');
    if (cu === undefined || cp === undefined) throw new Error('colonnes « url » et « password » introuvables');
    let n = 0;
    for (const r of rows) if (r.length > Math.max(cu, cp) && this.put(r[cu].split(',')[0], cn === undefined ? '' : r[cn], r[cp], true)) n++;
    this.save();
    return n;
  }
  exportCsv() {
    const e = (s) => '"' + String(s).replace(/"/g, '""') + '"';
    return '\uFEFFname,url,username,password\r\n' + this.items.map((l) => [bare(l.o), l.o, l.u, l.p].map(e).join(',')).join('\r\n') + '\r\n';
  }
}

function strong() {
  const sets = ['abcdefghijkmnpqrstuvwxyz', 'ABCDEFGHJKLMNPQRSTUVWXYZ', '23456789', '-_!@#*+='];
  const pick = (s) => s[crypto.randomInt(s.length)];
  const out = sets.map(pick);
  while (out.length < 18) out.push(pick(sets.join('')));
  for (let i = out.length - 1; i > 0; i--) { const j = crypto.randomInt(i + 1); [out[i], out[j]] = [out[j], out[i]]; }
  return out.join('');
}

/* Windows Hello (visage, empreinte ou code) : 'oui', 'non', ou 'absent' si le PC n'en a pas. */
const HELLO = `
$ErrorActionPreference='Stop'
Add-Type -AssemblyName System.Runtime.WindowsRuntime
$null=[Windows.Security.Credentials.UI.UserConsentVerifier,Windows.Security.Credentials.UI,ContentType=WindowsRuntime]
$m=[System.WindowsRuntimeSystemExtensions].GetMethods()|?{$_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation\`1'}|select -First 1
function Aw($op,$t){$k=$m.MakeGenericMethod($t).Invoke($null,@($op));$null=$k.Wait(-1);$k.Result}
$a=Aw ([Windows.Security.Credentials.UI.UserConsentVerifier]::CheckAvailabilityAsync()) ([Windows.Security.Credentials.UI.UserConsentVerifierAvailability])
if("$a" -ne 'Available'){"ABSENT $a";exit}
$r=Aw ([Windows.Security.Credentials.UI.UserConsentVerifier]::RequestVerificationAsync('AIR Navig : afficher tes mots de passe')) ([Windows.Security.Credentials.UI.UserConsentVerificationResult])
"RESULTAT $r"`;
function hello() {
  if (process.platform !== 'win32') return Promise.resolve({ v: 'absent', info: 'pas Windows' });
  return new Promise((done) => execFile('powershell.exe', ['-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-EncodedCommand', Buffer.from(HELLO, 'utf16le').toString('base64')], { windowsHide: true, timeout: 120000 }, (err, out) => {
    const s = String(out || '').trim();
    if (/RESULTAT Verified/.test(s)) done({ v: 'oui', info: s });
    else if (/RESULTAT/.test(s) || (err && err.killed)) done({ v: 'non', info: s });
    else done({ v: 'absent', info: s || String(err) });
  }));
}
module.exports = { Vault, originOf, bare, strong, hello, csvParse };
