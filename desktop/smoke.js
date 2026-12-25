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

exports.run = async ({ main, Shell, probe, sandbox, UA, list, shells }) => {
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
  setTimeout(() => { log('ECHEC essai trop long'); app.exit(1); }, 150000);

  const srv = http.createServer((q, r) => {
    r.setHeader('content-type', 'text/html; charset=utf-8');
    if (q.url === '/fichier') { r.setHeader('content-disposition', 'attachment; filename=virus.exe'); return r.end('x'); }
    if (q.url === '/sonde') return r.end('<title>PayPal</title><h1>Ton ordinateur est infecté</h1><input type=password><script>window.open("/b");alert(1);location.href="/fichier"</script>');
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
    ok('menu ouvert', await ev("!!document.querySelector('#tools .tool') && !/Mots de passe|Extensions/.test(document.querySelector('#tools').textContent)"));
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
      await ev("go('https://expired.badssl.com/')");
      ok('certificat invalide refusé', await until(() => pg("location.pathname==='/error.html'"), 20000), main.cur.wc.getURL());
    }
  } catch (e) { bad++; log('ECHEC exception ' + (e && e.stack)); }
  log(bad ? bad + ' échec(s)' : 'TOUT EST BON');
  if (process.env.AIR_SMOKE_HOLD) await wait(+process.env.AIR_SMOKE_HOLD);
  app.exit(bad ? 1 : 0);
};
