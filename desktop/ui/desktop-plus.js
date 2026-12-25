/* AIR Navig pour Windows — extensions, mots de passe et mises à jour dans l'interface. Chargé après desktop.js. */
'use strict';
(function () {
  window.selectTab = (id) => { const i = tabs.findIndex((t) => t.id === id); if (i >= 0 && i !== cur) { collapse(); switchTo(i); } };
  const newTab0 = onNewTab;
  window.onNewTab = (js) => { newTab0(js); if (!JSON.parse(js).opener) $('#notice').hidden = true; };

  /* ----- Mises à jour ----- */
  const about0 = drawAbout;
  window.drawAbout = function () {
    about0();
    if ($('#abAuto')) return;
    const r = swRow('Chercher les mises à jour tout seul', 'AIR Navig te prévient quand une nouvelle version existe. Rien n’est installé sans ton accord.', () => set.autoUpdate !== false, (v) => { set.autoUpdate = v; saveSet(); A('autoupd', v ? 1 : 0); });
    r.id = 'abAuto';
    $('#abUpdApp').after(r);
  };

  const upd = el('div', '', ICON.reload + '<span></span><button class="yes">Installer</button><button class="no">Plus tard</button>');
  upd.id = 'updBar';
  upd.className = 'pbar';
  upd.hidden = true;
  bar.append(upd);
  upd.querySelector('.yes').onclick = () => { upd.hidden = true; saveTabsNow(); A('install'); };
  upd.querySelector('.no').onclick = () => { upd.hidden = true; };
  window.onUpdate = (u) => {
    upd.querySelector('span').textContent = 'Mise à jour ' + u.v + ' disponible' + (u.engine ? ' (moteur Chromium ' + u.engine + ')' : '') + '. L’installer maintenant ?';
    upd.hidden = false;
  };

  /* ----- Extensions ----- */
  const addons0 = drawAddonsList;
  window.drawAddonsList = function () {
    addons0();
    $$('#addonBody .set').forEach((r) => { if (/^En navigation privée/.test(r.textContent)) r.remove(); });
    if (INCOG) return;
    const b = el('button', 'btn ghost', 'Charger un dossier…');
    b.title = 'Pour une extension que tu développes (dossier avec manifest.json)';
    b.onclick = () => A('addons', 'folder');
    $('#addonBody').firstChild.append(b);
  };

  /* ----- Mots de passe : bouton clé et proposition d'enregistrement ----- */
  let PW = { fields: 0, count: 0 };
  const ext0 = drawExtBtns;
  window.drawExtBtns = function () {
    ext0();
    if (!PW.fields) return;
    const b = el('button', 'xb' + (PW.count ? ' on' : ''), ICON.key);
    b.title = PW.count ? PW.count + ' compte(s) pour ce site' : 'Mots de passe';
    b.onclick = (e) => { e.stopPropagation(); cmd('menu'); };
    $('#extBtns').prepend(b);
  };
  window.onPwState = (s) => { PW = s; drawExtBtns(); };
  const cmd = (op, x) => A('pw', JSON.stringify(Object.assign({ op }, x)));
  const offer = el('div', '', ICON.key + '<span></span><button class="yes">Enregistrer</button><button class="nev">Jamais ici</button><button class="no" aria-label="Fermer">✕</button>');
  offer.id = 'pwBar';
  offer.className = 'pbar';
  offer.hidden = true;
  bar.append(offer);
  const answer = (op) => { offer.hidden = true; cmd(op); };
  offer.querySelector('.yes').onclick = () => answer('save');
  offer.querySelector('.nev').onclick = () => answer('never');
  offer.querySelector('.no').onclick = () => answer('no');
  window.onPwOffer = (o) => {
    const q = (o.update ? 'Mettre à jour' : 'Enregistrer') + ' le mot de passe' + (o.user ? ' de ' + o.user : '') + ' pour ' + o.host + ' ?';
    offer.querySelector('span').textContent = q;
    offer.querySelector('.yes').textContent = o.update ? 'Mettre à jour' : 'Enregistrer';
    if (set.pos === 'right') { cmd(confirm(q) ? 'save' : 'no'); return; }
    offer.hidden = false;
  };

  /* ----- Mots de passe : écran de gestion ----- */
  TITLES.pass = 'Mots de passe';
  const sec = el('section', 'sec', '<div id="passBody"></div>');
  sec.dataset.s = 'pass';
  $('.fbody').append(sec);
  let LIST = { items: [], save: true, fill: true, error: '' };
  let filter = '';
  const EYE = '<svg viewBox="0 0 24 24"><path d="M2 12s4-7 10-7 10 7 10 7-4 7-10 7S2 12 2 12z"/><circle cx="12" cy="12" r="3"/></svg>';
  window.onPwList = (l) => { LIST = l; if (curSec === 'pass') drawPass(); };
  window.onPwShow = (id, p) => {
    const n = document.querySelector('.pwi[data-id="' + id + '"] code');
    if (!n) return;
    n.textContent = p;
    n.hidden = false;
    setTimeout(() => { n.textContent = ''; n.hidden = true; }, 30000);
  };
  window.onPwStrong = (p) => { const i = $('#pwNew'); if (i) { i.type = 'text'; i.value = p; } };
  function drawPass() {
    const b = $('#passBody');
    b.innerHTML = '';
    if (LIST.error) { b.append(el('p', 'muted', esc(LIST.error))); return; }
    const top = el('div', 'pwtop', '<button class="btn">+ Ajouter</button><button class="btn ghost">Importer (CSV)</button><button class="btn ghost">Exporter</button>');
    top.children[1].onclick = () => cmd('import');
    top.children[2].onclick = () => cmd('export');
    const form = card();
    form.id = 'pwForm';
    form.hidden = true;
    form.innerHTML = '<input class="inp" id="pwUrl" placeholder="Site (exemple.fr)" spellcheck="false"><input class="inp" id="pwUser" placeholder="Identifiant ou e-mail" spellcheck="false" autocomplete="off"><input class="inp" id="pwNew" type="password" placeholder="Mot de passe" autocomplete="off"><div class="pwtop"><button class="btn">Enregistrer</button><button class="btn ghost">Mot de passe fort</button></div>';
    const [ok, gen] = form.querySelectorAll('button');
    ok.onclick = () => cmd('add', { url: $('#pwUrl').value, user: $('#pwUser').value, pass: $('#pwNew').value });
    gen.onclick = () => cmd('strong');
    top.children[0].onclick = () => {
      form.hidden = !form.hidden;
      if (!form.hidden) { $('#pwUrl').value = /^https?:/.test(st.url) ? host(st.url) : ''; $('#pwUrl').focus(); }
    };
    const f = el('input', 'inp');
    f.placeholder = 'Chercher parmi ' + LIST.items.length + ' mot(s) de passe';
    f.value = filter;
    f.style.marginBottom = '12px';
    const l = card();
    const rows = () => {
      filter = f.value;
      const k = filter.trim().toLowerCase();
      l.innerHTML = '';
      const it = LIST.items.filter((x) => !k || (x.host + ' ' + x.user).toLowerCase().includes(k));
      if (!it.length) l.append(el('p', 'muted small', LIST.items.length ? 'Aucun résultat.' : 'Aucun mot de passe. AIR Navig te proposera de les enregistrer quand tu te connecteras à un site.'));
      it.slice(0, 300).forEach((x) => {
        const r = el('div', 'set pwi', '<span class="t">' + esc(x.host) + '<small>' + esc(x.user || '(sans identifiant)') + '</small><code hidden></code></span><button title="Copier l’identifiant">' + ICON.note + '</button><button title="Copier le mot de passe">' + ICON.key + '</button><button title="Voir le mot de passe">' + EYE + '</button><button title="Supprimer">' + ICON.trash + '</button>');
        r.dataset.id = x.id;
        const [cu, cp, vo, de] = r.querySelectorAll('button');
        cu.onclick = () => cmd('copyuser', { id: x.id });
        cp.onclick = () => cmd('copy', { id: x.id });
        vo.onclick = () => cmd('show', { id: x.id });
        de.onclick = () => { if (confirm('Supprimer le mot de passe de ' + x.host + ' (' + (x.user || 'sans identifiant') + ') ?')) cmd('del', { id: x.id }); };
        l.append(r);
      });
    };
    f.oninput = rows;
    rows();
    b.append(top, form, f, l, card(
      swRow('Proposer d’enregistrer', 'Après une connexion réussie, jamais en navigation privée.', () => LIST.save, (v) => { LIST.save = v; cmd('opt', { k: 'save', v }); }),
      swRow('Remplir automatiquement', 'Uniquement sur le site exact où le mot de passe a été enregistré.', () => LIST.fill, (v) => { LIST.fill = v; cmd('opt', { k: 'fill', v }); })
    ), el('p', 'muted small', 'Tes mots de passe sont chiffrés par Windows et restent sur ce PC. Pour les voir, les copier ou les exporter, AIR Navig demande Windows Hello s’il est configuré.'));
  }
  const show0 = window.show;
  window.show = function (s) { show0(s); if (s === 'pass') { drawPass(); cmd('list'); } };
})();
