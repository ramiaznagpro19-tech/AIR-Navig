/* Essai automatique (« AIR Navig.exe --smoke ») : lance le vrai navigateur et vérifie ses fonctions. Données temporaires uniquement. */
'use strict';
const { app } = require('electron');
const fs = require('fs');
const http = require('http');
const path = require('path');
const OUT = process.env.AIR_SMOKE_OUT || path.join(app.getPath('temp'), 'airnavig-essai');
const run = require('child_process').execFileSync;
const tool = (file, ...args) => (process.platform === 'win32' ? run('powershell', ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', file, ...args]) : run(file, args));
const wait = (ms) => new Promise((r) => setTimeout(r, ms));

exports.run = async ({ main, Shell, probe, sandbox, UA, list, shells, vault, tr, exts, toast, Updater, hello, cfg }) => {
  fs.mkdirSync(OUT, { recursive: true });
  const lines = [];
  const log = (s) => { lines.push(s); console.log(s); fs.writeFileSync(path.join(OUT, 'essai.txt'), lines.join('\n') + '\n'); };
  let bad = 0;
  const ok = (name, v, info) => { if (!v) bad++; log((v ? 'OK    ' : 'ECHEC ') + name + (info !== undefined && !v ? ' → ' + JSON.stringify(info) : '')); };
  const until = async (fn, ms = 8000) => { const end = Date.now() + ms; for (;;) { let v; try { v = await fn(); } catch (e) { v = false; } if (v || Date.now() > end) return v; await wait(120); } };
  const uiw = main.ui.webContents;
  const ev = (c) => uiw.executeJavaScript(c);
  const pg = (c) => main.cur.wc.executeJavaScript(c);
  const shot = async (name) => {
    await wait(500);
    if (process.env.AIR_SMOKE_SHOTS) tool(process.env.AIR_SMOKE_SHOTS, path.join(OUT, name + '.png'));
    else fs.writeFileSync(path.join(OUT, name + '.png'), (await uiw.capturePage()).toPNG());
  };
  setTimeout(() => { log('ECHEC essai trop long'); app.exit(1); }, 540000);

  const srv = http.createServer((q, r) => {
    r.setHeader('content-type', 'text/html; charset=utf-8');
    if (q.url === '/fichier') { r.setHeader('content-disposition', 'attachment; filename=virus.exe'); return r.end('x'); }
    if (q.url === '/sonde') return r.end('<title>PayPal</title><h1>Ton ordinateur est infecté</h1><input type=password><script>window.open("/b");alert(1);location.href="/fichier"</script>');
    if (q.url === '/connexion') return r.end('<title>Connexion</title><form action="/membre" method=get><input name=email type=email id=u style="width:200px;height:30px"><br><input type=password name=p id=p style="width:200px;height:30px"><br><button id=ok style="width:200px;height:40px">Entrer</button></form>');
    if (q.url.startsWith('/membre')) return r.end('<title>Membre</title>Bienvenue');
    if (q.url === '/fr') return r.end('<!doctype html><html lang=fr><title>Le chat dort</title><body><h1>Bonjour le monde</h1><p id=t>Le chat dort sur le toit de la <a id=x href="/b">maison rouge</a> et il est content.</p><button id=z onclick="this.dataset.ok=1">Envoyer le message</button><code>npm install</code><p>La météo est belle et les enfants jouent dans le jardin avec une balle pour le plaisir.</p></body></html>');
    if (q.url === '/en') return r.end('<!doctype html><html lang=en><title>The cat</title><body><h1>Hello world</h1><p id=t>The cat is sleeping on the roof of the <a id=x href="/b">red house</a> and it is happy.</p></body></html>');
    if (q.url === '/b') return r.end('<title>Page B</title>page b');
    r.end('<!doctype html><html lang=en><title>Page A</title><body style="background:#fff"><h1>Bonjour AIR</h1><img src="https://doubleclick.net/x.gif" onerror="document.title=\'Page A bloque\'"><a id=l target=_blank href="/b" style="position:fixed;left:0;top:200px;width:300px;height:100px;background:#eee">lien</a><p>' + 'Un paragraphe de texte assez long pour le mode lecture, avec plusieurs mots et des virgules, pour que ce soit un vrai article. '.repeat(30) + '</p></body></html>');
  });
  await new Promise((r) => srv.listen(0, '127.0.0.1', r));
  const B = 'http://127.0.0.1:' + srv.address().port;
  try {
    ok('interface prête', await until(() => main.ready));
    ok('accueil affiché', await until(() => pg("location.href.startsWith('airnavig://app/home.html') && !!document.getElementById('q')")));
    ok('agent utilisateur sans Electron', !/electron/i.test(UA) && /Chrome\/\d+/.test(UA), UA);
    ok('liste de blocage chargée', list.hosts.size > 20000, list.hosts.size);
    await shot('1-accueil');

    await ev('go(' + JSON.stringify(B + '/a') + ')');
    ok('page ouverte et traqueur bloqué', await until(() => pg("document.title==='Page A bloque'")), await pg('document.title'));
    ok('compteur du bouclier', await until(() => ev('K.blocked>0')));
    ok('titre dans l’onglet', await until(() => ev("document.querySelector('.stab.cur .n').textContent==='Page A bloque'")));
    ok('la page n’a pas accès au pont', await pg("typeof airNative==='undefined' && typeof AIR==='undefined' && typeof require==='undefined'"));
    await pg("location.href='airnavig://app/home.html'").catch(() => {});
    await pg("location.href='air://settings/home'").catch(() => {});
    await wait(600);
    ok('un site ne peut pas ouvrir les pages internes', main.cur.wc.getURL() === B + '/a' && await ev('curSec===null'), main.cur.wc.getURL());

    const wc = main.cur.wc;
    for (const type of ['mouseDown', 'mouseUp']) wc.sendInputEvent({ type, x: 60, y: 240, button: 'left', clickCount: 1 });
    ok('lien « nouvel onglet »', await until(() => ev('tabs.length===2 && cur===1')) && await until(() => pg("document.title==='Page B'")));
    ok('script de page aussi dans ces onglets', await until(() => main.cur.wc.executeJavaScriptInIsolatedWorld(999, [{ code: 'window.__airPage===1' }])));
    await ev("onKey('newtab')");
    ok('nouvel onglet (Ctrl+T) et recherche', await until(() => ev("tabs.length===3 && curSec==='search' && document.activeElement.id==='sInput'")));
    ok('recherche au-dessus de la page', main.overlay && main.win.contentView.children.at(-1) === main.ui);
    await ev("document.getElementById('sInput').value='meteo';drawSugs()");
    await shot('2-recherche');
    await ev('collapse()');
    ok('panneau refermé', await until(() => !main.overlay && main.win.contentView.children.at(-1) === main.cur.view));
    await ev("onKey('close')");
    ok('fermer un onglet', await until(() => ev('tabs.length===2') ) && main.tabs.size === 2, main.tabs.size);
    await ev('switchTo(0)');
    ok('changer d’onglet garde la page', await until(() => pg("document.title==='Page A bloque'")));

    await ev("A('reader')");
    ok('mode lecture', await until(() => pg("!!document.getElementById('air-reader')")));
    await ev("A('reload')");
    await until(() => pg("!document.getElementById('air-reader') && document.title==='Page A bloque'"));
    await ev("set.siteForce=true;set.siteDark='on';saveSet();applySettings('dark')");
    ok('sites forcés en noir', await until(() => pg("getComputedStyle(document.body).backgroundColor==='rgb(0, 0, 0)'")), [main.look, await pg("[getComputedStyle(document.body).backgroundColor,!!document.getElementById('__airforce'),document.title]")]);
    ok('titres des onglets', await ev("tabs.map(t=>t.title).join()==='Page A bloque,Page B'"), await ev('tabs.map(t=>t.title)'));
    await ev("set.siteForce=false;set.siteDark='off';saveSet();applySettings('dark')");
    await wait(700);
    await ev("show('menu')");
    ok('menu ouvert', await ev("!!document.querySelector('#tools .tool') && !/Version ordi/.test(document.querySelector('#tools').textContent)"));
    await shot('3-menu');
    await ev("show('settings')");
    await shot('4-reglages');
    await ev("collapse();set.theme='aurora';saveSet();applySettings('theme');A('go',homeUrl())");
    await until(() => pg("location.href.includes('th=aurora')"));
    await wait(500);
    await shot('5-theme');
    for (const p of ['right', 'bottom', 'top']) {
      await ev("set.pos='" + p + "';applySettings('pos')");
      await wait(350);
      const b = main.cur.view.getBounds(), c = main.win.getContentBounds(), r = await ev('(()=>{const b=bar.getBoundingClientRect();return [b.left,b.top,b.right,b.bottom]})()');
      ok('barre « ' + p + ' » sans recouvrir la page', p === 'top' ? Math.abs(b.y - r[3]) <= 1 : p === 'bottom' ? Math.abs(b.y + b.height - r[1]) <= 1 : Math.abs(b.width - r[0]) <= 1, [b, c, r]);
      if (p === 'right') await shot('6-barre-droite');
    }
    await ev("go('http://airnavig-essai.invalid/x')");
    ok('page d’erreur', await until(() => pg("location.pathname==='/error.html' && document.getElementById('title').textContent.length>5"), 15000), main.cur.wc.getURL());
    await ev("go('https://paypal-verification.xyz/login')");
    ok('imitation de marque bloquée', await until(() => pg("location.pathname==='/blocked.html'")), main.cur.wc.getURL());
    await shot('7-bloque');

    const f = await probe(B + '/sonde');
    ok('test d’un site douteux', f.popups > 0 && f.apk, f);
    await ev('openIncognito()');
    const priv = [...shells].find((s) => s.incog);
    ok('navigation privée', priv && await until(() => priv.ready && priv.cur && priv.cur.wc.getURL().includes('p=1')) && !priv.ses.isPersistent());
    if (priv) priv.win.close();
    const sb = sandbox(B + '/b');
    ok('bac à sable', await until(() => sb.webContents.getTitle() === 'Page B') && !sb.webContents.session.isPersistent());
    sb.close();

    /* --- Mots de passe --- */
    const clic = async (x, y) => { for (const type of ['mouseDown', 'mouseUp']) main.cur.wc.sendInputEvent({ type, x, y, button: 'left', clickCount: 1 }); await wait(150); };
    const tape = async (s) => { for (const c of s) main.cur.wc.sendInputEvent({ type: 'char', keyCode: c }); await wait(150); };
    const centre = (id) => pg("(()=>{const r=document.getElementById('" + id + "').getBoundingClientRect();return [Math.round(r.left+20),Math.round(r.top+r.height/2)]})()");
    await ev('collapse();go(' + JSON.stringify(B + '/connexion') + ')');
    await until(() => pg("document.title==='Connexion'"));
    await wait(700);
    await clic(...await centre('u')); await tape('rami@exemple.fr');
    await clic(...await centre('p')); await tape('Secret-42!');
    ok('saisie du formulaire', await pg("document.getElementById('p').value==='Secret-42!'"));
    await clic(...await centre('ok'));
    ok('enregistrement proposé', await until(() => ev("!document.getElementById('pwBar').hidden && /rami@exemple.fr/.test(document.querySelector('#pwBar span').textContent)")));
    await shot('9-mot-de-passe');
    await ev("document.querySelector('#pwBar .yes').click()");
    ok('mot de passe enregistré', await until(() => vault.items.length === 1 && vault.items[0].p === 'Secret-42!' && vault.items[0].u === 'rami@exemple.fr'), vault.error || vault.items.length);
    const brut = fs.readFileSync(vault.file).toString('latin1');
    if (process.platform === 'win32') ok('fichier chiffré', !/Secret-42|rami@/.test(brut));
    ok('relecture du fichier', new vault.constructor(vault.file).items.length === 1);
    await ev('go(' + JSON.stringify(B + '/connexion') + ')');
    ok('remplissage automatique', await until(() => pg("document.getElementById('p').value==='Secret-42!' && document.getElementById('u').value==='rami@exemple.fr'")));
    await ev('go(' + JSON.stringify(B.replace('127.0.0.1', 'localhost') + '/connexion') + ')');
    await until(() => pg("location.hostname==='localhost' && document.readyState==='complete'"));
    await wait(900);
    ok('rien de rempli sur un autre site', await pg("document.getElementById('p').value===''"));
    vault.importCsv('url,username,password\n"https://exemple.fr/x","a,b","p""q"\nhttps://deux.fr,moi,zzz\n');
    ok('import et export CSV', vault.items.some((l) => l.u === 'a,b' && l.p === 'p"q' && l.o === 'https://exemple.fr') && vault.exportCsv().includes('"p""q"'));
    ok('https jamais rempli en http', vault.exact('http://exemple.fr').length === 0 && vault.exact('https://www.exemple.fr').length === 1);
    await ev("A('passwords')");
    ok('écran des mots de passe', await until(() => ev("document.querySelectorAll('.pwi').length===3 && !/Secret-42/.test(document.body.innerHTML)")));
    await shot('10-gestion-mots-de-passe');
    await ev('collapse()');
    const wh = await hello();
    log('      Windows Hello : ' + wh.v + ' (' + wh.info.slice(0, 160).replace(/\s+/g, ' ') + ')');
    if (process.platform === 'win32') ok('Windows Hello interrogé', /ABSENT|RESULTAT/.test(wh.info), wh.info);

    /* --- Extensions --- */
    const xd = path.join(OUT, 'extension');
    fs.mkdirSync(xd, { recursive: true });
    fs.writeFileSync(path.join(xd, 'manifest.json'), JSON.stringify({ manifest_version: 3, name: 'Essai AIR', version: '1.0', permissions: ['storage', 'tabs'], host_permissions: ['<all_urls>'], action: { default_popup: 'p.html', default_title: 'Essai' }, options_page: 'o.html', background: { service_worker: 's.js' }, content_scripts: [{ matches: ['<all_urls>'], js: ['c.js'] }] }));
    fs.writeFileSync(path.join(xd, 'c.js'), "chrome.runtime.sendMessage('ping').then(r=>{document.documentElement.dataset.ext=r}).catch(e=>{document.documentElement.dataset.ext='err '+e.message});");
    fs.writeFileSync(path.join(xd, 's.js'), "chrome.runtime.onMessage.addListener((m,s,r)=>{chrome.storage.local.set({n:1}).then(()=>chrome.storage.local.get('n')).then(v=>r(m==='ping'&&v.n===1?'pong':'non'));return true});");
    fs.writeFileSync(path.join(xd, 'p.html'), '<body style="width:220px"><h3>Fenêtre</h3><p id=a></p><script src=p.js></script>');
    fs.writeFileSync(path.join(xd, 'p.js'), "chrome.tabs.query({active:true,currentWindow:true}).then(t=>{document.getElementById('a').textContent=t[0]&&t[0].url;document.title='lu '+(t[0]&&t[0].url)});");
    fs.writeFileSync(path.join(xd, 'o.html'), '<title>Options essai</title>options');
    await exts.api.loadExtension(xd);
    ok('extension listée', await until(() => ev("ADDONS.length===1 && ADDONS[0].name==='Essai AIR' && ADDONS[0].on")));
    await ev('go(' + JSON.stringify(B + '/a') + ')');
    ok('extension active dans les pages', await until(() => pg("document.documentElement.dataset.ext==='pong'")), await pg('document.documentElement.dataset.ext'));
    const id = await ev('ADDONS[0].id');
    await ev("A('addons',JSON.stringify({op:'action',id:ADDONS[0].id}))");
    const popup = await until(() => { const p = exts.ece.api.browserAction.popup; return p && !p.isDestroyed() && p.browserWindow.webContents.getTitle().startsWith('lu http') && p.browserWindow; });
    ok('fenêtre de l’extension et onglet actif', !!popup && popup.webContents.getTitle() === 'lu ' + B + '/a', popup && popup.webContents.getTitle());
    await shot('11-extension');
    if (popup) exts.ece.api.browserAction.popup.destroy();
    const avant = await ev('tabs.length');
    await ev("A('addons',JSON.stringify({op:'options',id:ADDONS[0].id}))");
    ok('options de l’extension', await until(() => pg("document.title==='Options essai'")) && await ev('tabs.length') === avant + 1);
    await ev("onKey('close')");
    await until(() => ev('tabs.length===' + avant));
    await ev("A('addons',JSON.stringify({op:'toggle',id:'" + id + "'}))");
    ok('désactiver une extension', await until(() => ev('ADDONS.length===1 && !ADDONS[0].on')) && !exts.api.getExtension(id));

    /* --- Traduction --- */
    const modeles = process.env.AIR_SMOKE_MODELS;
    if (modeles) {
      const h = (f) => require('crypto').createHash('sha256').update(fs.readFileSync(path.join(modeles, f))).digest('hex');
      const fic = (n) => ({ path: 'm/' + n + '.gz', uncompressedHash: h(n), uncompressedSize: fs.statSync(path.join(modeles, n)).size });
      const cat = { baseUrl: 'https://storage.googleapis.com/x', models: { 'fr-en': [{ architecture: 'base-memory', releaseStatus: 'Release', sourceLanguage: 'fr', targetLanguage: 'en', files: { model: fic('model.fren.intgemm.alphas.bin'), lexicalShortlist: fic('lex.50.50.fren.s2t.bin'), vocab: fic('vocab.fren.spm') } }] } };
      tr.get = async (u) => (/models\.json$/.test(u) ? Buffer.from(JSON.stringify(cat)) : require('zlib').gzipSync(fs.readFileSync(path.join(modeles, path.basename(u, '.gz'))), { level: 1 }));
    }
    if (modeles || process.env.AIR_SMOKE_NET) {
      const vers = modeles ? 'en' : 'fr';
      await ev("set.trTarget='" + vers + "';A('translate','lang:" + vers + "')");
      await ev('go(' + JSON.stringify(B + (modeles ? '/fr' : '/en')) + ')');
      ok('traduction proposée', await until(() => ev("!document.getElementById('trBar').hidden")), await ev("document.getElementById('trText').textContent"));
      const lien = await pg("window.__x=document.getElementById('x');window.__x.dataset.garde='1';1");
      await ev("document.getElementById('trDo').click()");
      const attendu = modeles ? /cat.*roof.*red house/i : /chat.*toit.*maison rouge/i;
      ok('page traduite sur le PC', lien && await until(async () => attendu.test(await pg("document.getElementById('t').textContent")), 60000), await pg("document.body.innerText.slice(0,300)"));
      if (tr.lastError) log('      Erreur du traducteur : ' + tr.lastError);
      log('      « ' + await pg("document.getElementById('t').textContent") + ' »');
      ok('liens d’origine gardés', await pg("document.getElementById('x')===window.__x && window.__x.dataset.garde==='1' && window.__x.textContent.length>3"));
      if (modeles) ok('code non traduit', await pg("document.querySelector('code').textContent==='npm install'"));
      await shot('12-traduction');
      await ev("A('translate','restore')");
      ok('page d’origine', await until(() => pg(modeles ? "/Bonjour le monde/.test(document.body.innerText)" : "/Hello world/.test(document.body.innerText)")));
    }

    if (process.env.AIR_SMOKE_NET) {
      log('      Langues sur le PC : ' + (await tr.catalog()).size + ' sens de traduction');
      for (const [de, texte] of [['es', 'La casa es grande y tiene un jardín.'], ['de', 'Das Haus ist groß und hat einen Garten.'], ['ja', '家は大きくて、庭があります。'], ['ar', 'البيت كبير وله حديقة.']]) {
        let r = '';
        try { r = (await tr.translate(await tr.route(de, 'fr'), [texte]))[0]; } catch (e) { r = 'erreur ' + e.message; }
        log('      ' + de + ' : « ' + r + ' »');
        ok('traduction ' + de + ' → fr', /maison/i.test(r) && /jardin/i.test(r), r);
      }
    }

    /* --- Mise à jour --- */
    const faux = Buffer.from('nouvelle version');
    const sha = require('crypto').createHash('sha256').update(faux).digest('hex');
    const maj = http.createServer((q, r) => {
      if (q.url === '/f/x.exe') return r.end(faux);
      const fiche = (v, digest) => ({ tag_name: v, body: 'Moteur : Chromium 150.0.1.2 (Electron 46)', assets: [{ name: 'AIR-Navig-Installateur-x.exe', digest, browser_download_url: M + '/f/x.exe' }] });
      r.end(JSON.stringify([{ tag_name: 'v9.9.9', assets: [] }, fiche('windows-v1.0.2', 'sha256:' + sha), fiche(q.url === '/mauvais' ? 'windows-v8.0.0' : 'windows-v1.0.10', 'sha256:' + (q.url === '/mauvais' ? 'a'.repeat(64) : sha))]));
    });
    await new Promise((r) => maj.listen(0, '127.0.0.1', r));
    const M = 'http://127.0.0.1:' + maj.address().port;
    const U = (p, version) => new Updater('x/y', { api: M + p, prefix: M + '/f/', version });
    const up = U('/bon', '1.0.9');
    const tr1 = await up.find();
    ok('nouvelle version trouvée (sans confondre avec Android)', tr1 && tr1.v === '1.0.10', tr1);
    ok('version du moteur lue', tr1.engine === '150.0.1.2', tr1.engine);
    await ev("onUpdateReady({v:'1.0.10',engine:'150.0.1.2'})");
    ok('mise à jour annoncée dans l’application', await until(() => ev("document.getElementById('updBar').getBoundingClientRect().height>20")));
    const note = toast('Essai AIR Navig', 'Notification de mise à jour');
    if (process.platform === 'win32') ok('notification Windows affichée', note && await new Promise((r) => { note.on('show', () => r(true)); note.on('failed', (_e, x) => { log('      ' + x); r(false); }); setTimeout(() => r(false), 6000); }));
    await shot('15-mise-a-jour');
    await ev("document.querySelector('#updBar .no').click()");
    ok('téléchargement vérifié', fs.readFileSync((await up.download(tr1)).path).equals(faux));
    ok('déjà à jour', await U('/bon', '1.0.10').find() === null);
    const mv = U('/mauvais', '1.0.0');
    ok('fichier falsifié refusé', await mv.download(await mv.find()).then(() => false, () => true));
    maj.close();

    if (process.env.AIR_SMOKE_DRAG) {
      main.win.setBounds({ x: 40, y: 40, width: 900, height: 600 });
      main.win.focus();
      await wait(800);
      await new Promise((r) => require('child_process').execFile('powershell', ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', process.env.AIR_SMOKE_DRAG, '650', '58', '730', '108'], r));
      const p = main.win.getBounds();
      ok('déplacer la fenêtre par la bande d’onglets', p.x > 90 && p.y > 60, p);
      await ev("document.getElementById('wMax').click()");
      ok('agrandir la fenêtre', await until(() => main.win.isMaximized()));
      await ev("document.getElementById('wMax').click()");
      ok('restaurer la fenêtre', await until(() => !main.win.isMaximized()));
    }
    if (process.env.AIR_SMOKE_NET) {
      await ev("go('http://example.com/')");
      ok('HTTPS d’abord (site réel)', await until(() => main.cur.wc.getURL() === 'https://example.com/' && pg("/Example Domain/.test(document.title)"), 20000), main.cur.wc.getURL());
      await shot('8-site-reel');
      await require('electron-chrome-web-store').installExtension('ddkjiahejlhfcafbddmgiahcphecmpfh', { session: main.ses, extensionsPath: exts.dir });
      ok('extension du Chrome Web Store installée (uBlock Origin Lite)', await until(() => ev("ADDONS.some(x=>/uBlock/.test(x.name) && x.on && x.icon)"), 20000), await ev('ADDONS.map(x=>x.name)'));
      await ev("A('addons',JSON.stringify({op:'action',id:'ddkjiahejlhfcafbddmgiahcphecmpfh'}))");
      ok('fenêtre d’uBlock Origin Lite', await until(() => { const p = exts.ece.api.browserAction.popup; return p && !p.isDestroyed() && p.browserWindow.webContents.getURL().includes('popup') && p.browserWindow.isVisible(); }));
      await shot('13-ublock');
      if (exts.ece.api.browserAction.popup) exts.ece.api.browserAction.popup.destroy();
      await ev("A('addons','browse')");
      await wait(9000);
      log('      Chrome Web Store : ' + main.cur.wc.getURL() + ' « ' + main.cur.wc.getTitle() + ' »');
      await shot('14-web-store');
      await ev("go('https://expired.badssl.com/')");
      ok('certificat invalide refusé', await until(() => pg("location.pathname==='/error.html'"), 20000), main.cur.wc.getURL());
    }
  } catch (e) { bad++; log('ECHEC exception ' + (e && e.stack)); }
  if (process.env.AIR_SMOKE_UPDATE) {
    // Vraie mise à jour : l'installateur est servi comme une version plus récente, puis lancé à la fermeture.
    try {
      const f = process.env.AIR_SMOKE_UPDATE;
      const digest = 'sha256:' + require('crypto').createHash('sha256').update(fs.readFileSync(f)).digest('hex');
      let M = '';
      const s = http.createServer((q, r) => (q.url === '/f.exe' ? fs.createReadStream(f).pipe(r) : r.end(JSON.stringify([{ tag_name: 'windows-v99.0.0', assets: [{ name: 'AIR-Navig-Installateur-99.exe', digest, browser_download_url: M + '/f.exe' }] }]))));
      await new Promise((r) => s.listen(0, '127.0.0.1', r));
      M = 'http://127.0.0.1:' + s.address().port;
      const u = new Updater('x/y', { api: M + '/', prefix: M });
      u.dir = path.join(app.getPath('temp'), 'airnavig-maj');
      ok('mise à jour automatique possible', u.can());
      await u.download(await u.find());
      ok('installation lancée', u.install(false));
    } catch (e) { bad++; log('ECHEC mise à jour ' + e.stack); }
  }
  log(bad ? bad + ' échec(s)' : 'TOUT EST BON');
  if (process.env.AIR_SMOKE_HOLD) await wait(+process.env.AIR_SMOKE_HOLD);
  app.exit(bad ? 1 : 0);
};
