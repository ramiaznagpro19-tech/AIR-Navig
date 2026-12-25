/* AIR Navig pour Windows — complète l'interface commune (chrome.js) :
 * bande d'onglets, boutons de fenêtre, recherche dans la barre, recherche dans la page. */
'use strict';
(function () {
  const root = document.documentElement;
  const svg = (d) => '<svg viewBox="0 0 24 24">' + d + '</svg>';

  /* ----- Bande d'onglets ----- */
  const strip = el('div', '', '<div id="stabs"></div><button id="sNew" title="Nouvel onglet (Ctrl+T)">' + svg('<path d="M12 5v14M5 12h14"/>') + '</button><div id="sDrag"></div>' +
    '<div id="wbtn"><button id="wMin" aria-label="Réduire"><svg viewBox="0 0 10 10"><path d="M0 5h10"/></svg></button><button id="wMax" aria-label="Agrandir"><svg viewBox="0 0 10 10"><path d="M.5.5h9v9h-9z"/></svg></button><button id="wClose" aria-label="Fermer"><svg viewBox="0 0 10 10"><path d="M0 0l10 10M10 0L0 10"/></svg></button></div>');
  strip.id = 'strip';
  document.body.prepend(strip);
  const scrim = el('div');
  scrim.id = 'scrim';
  document.body.append(scrim);
  scrim.onclick = () => collapse();
  $('#wMin').onclick = () => A('win', 'min');
  $('#wMax').onclick = () => A('win', 'max');
  $('#wClose').onclick = () => A('win', 'close');
  const FAVS = {};
  window.onFavicon = (id, u) => { FAVS[id] = u; drawStrip(); };

  const icon = (u) => { const i = new Image(); i.src = u; i.onerror = () => i.replaceWith(el('span', 'gl', ICON.globe)); return i; };
  let pending = false;
  let dragFrom = -1;
  function drawStrip() {
    if (pending) return;
    pending = true;
    requestAnimationFrame(() => {
      pending = false;
      const box = $('#stabs');
      while (box.children.length > tabs.length) box.lastChild.remove();
      while (box.children.length < tabs.length) {
        const d = el('div', 'stab', '<span class="ic"></span><span class="n"></span><button class="c" aria-label="Fermer l’onglet" tabindex="-1">' + ICON.x + '</button>');
        d.draggable = true;
        box.append(d);
      }
      tabs.forEach((t, i) => {
        const d = box.children[i];
        const on = i === cur;
        const title = (on && st.url.startsWith(BLOCKED) && 'Site bloqué') || t.title || host(t.url) || 'Accueil';
        d.className = 'stab' + (on ? ' cur' : '');
        d.title = title;
        d.querySelector('.n').textContent = title;
        const src = t.url ? (FAVS[t.id] || fav(t.url)) : LOGOS[set.engine];
        const key = on && st.loading && t.url ? 'spin' : src;
        const ic = d.querySelector('.ic');
        if (ic.dataset.k !== key) {
          ic.dataset.k = key;
          ic.style.display = 'flex';
          ic.replaceChildren(key === 'spin' ? el('i', 'spin') : icon(key));
        }
      });
    });
  }
  const at = (e) => { const d = e.target.closest('.stab'); return d ? [...$('#stabs').children].indexOf(d) : -1; };
  $('#stabs').addEventListener('pointerdown', (e) => {
    const i = at(e);
    if (i < 0 || e.button !== 0 || e.target.closest('.c')) return;
    if (i !== cur) { collapse(); switchTo(i); }
  });
  $('#stabs').addEventListener('click', (e) => { if (e.target.closest('.c')) shut(at(e)); });
  $('#stabs').addEventListener('auxclick', (e) => { if (e.button === 1 && at(e) >= 0) shut(at(e)); });
  $('#stabs').addEventListener('dragstart', (e) => { dragFrom = at(e); e.dataTransfer.effectAllowed = 'move'; });
  $('#stabs').addEventListener('dragover', (e) => {
    if (dragFrom < 0) return;
    e.preventDefault();
    const i = at(e);
    [...$('#stabs').children].forEach((c, k) => c.classList.toggle('over', k === i && i !== dragFrom));
  });
  $('#stabs').addEventListener('drop', (e) => {
    e.preventDefault();
    const to = at(e);
    if (dragFrom >= 0 && to >= 0 && to !== dragFrom) {
      const id = tabs[cur].id;
      const [t] = tabs.splice(dragFrom, 1);
      tabs.splice(to, 0, t);
      cur = tabs.findIndex((x) => x.id === id);
      saveTabs();
    }
    dragFrom = -1;
    drawStrip();
  });
  $('#stabs').addEventListener('dragend', () => { dragFrom = -1; drawStrip(); });

  /* Fermer un onglet ; le dernier onglet ferme la fenêtre, comme dans les autres navigateurs. */
  const closed = [];
  function shut(i) {
    if (!tabs[i]) return;
    if (tabs[i].url) closed.push(tabs[i].url);
    delete FAVS[tabs[i].id];
    if (tabs.length === 1) {
      tabs = [{ id: newTabId(), url: '', title: 'Accueil' }];
      cur = 0;
      saveTabsNow();
      A('win', 'close');
      return;
    }
    closeTab(i, i === cur ? Math.min(i + 1, tabs.length - 1) : undefined);
    drawStrip();
  }
  function newTab() { $('#tNew').onclick(); setTimeout(() => openSearch(''), 80); }
  $('#sNew').onclick = newTab;

  /* L'interface commune redessine la barre : on redessine les onglets en même temps. */
  for (const f of ['drawBar', 'onTitle', 'onTabInfo', 'closeTab', 'switchTo']) {
    const old = window[f];
    window[f] = function () { const r = old.apply(this, arguments); drawStrip(); return r; };
  }

  /* ----- Barre : bouton Actualiser, hauteur connue du panneau ----- */
  const reload = el('button', '', ICON.reload);
  reload.id = 'bReload';
  reload.title = 'Actualiser (F5)';
  reload.onclick = () => A(st.loading ? 'stop' : 'reload');
  $('#bFwd').after(reload);
  const measure = () => root.style.setProperty('--barh', Math.ceil(bar.getBoundingClientRect().height) + 'px');
  new ResizeObserver(measure).observe(bar);
  measure();

  /* ----- Panneaux ----- */
  const show0 = show;
  const collapse0 = collapse;
  window.show = function (s) {
    if (s === 'search') {
      const o = $('.omni').getBoundingClientRect();
      const rail = set.pos === 'right';
      const w = rail ? Math.min(680, innerWidth - 120) : o.width + 12;
      root.style.setProperty('--sx', (rail ? (innerWidth - 64 - w) / 2 : o.left - 6) + 'px');
      root.style.setProperty('--sy', (rail ? 60 : o.top + o.height / 2 - 25) + 'px');
      root.style.setProperty('--sw', w + 'px');
    }
    root.classList.toggle('sec-search', s === 'search');
    root.classList.toggle('sec-tabs', s === 'tabs');
    show0(s);
  };
  window.collapse = function () {
    const open = !$('#full').hidden;
    collapse0();
    if (open) A('overlay', '0');
  };
  $('#fClose').onclick = () => collapse();
  // Les boutons de la barre referment le panneau déjà ouvert.
  for (const [id, sec] of [['#bMenu', 'menu'], ['#bTabs', 'tabs'], ['#shieldBtn', 'shield'], ['#engBtn', 'engines']]) {
    $(id).onclick = () => (curSec === sec ? collapse() : show(sec));
  }
  for (const id of ['#bBack', '#bFwd', '#bHome']) {
    const f = $(id).onclick;
    $(id).onclick = () => { if (curSec) collapse(); f(); };
  }
  document.addEventListener('keydown', (e) => {
    if (e.key === 'Escape') {
      if (!$('#full').hidden) { e.preventDefault(); onBack0(); } else if (!find.hidden) closeFind();
    }
    if (curSec === 'search' && (e.key === 'ArrowDown' || e.key === 'ArrowUp')) {
      e.preventDefault();
      const rows = [$('#sInput'), ...$$('#sList .row')];
      const i = rows.indexOf(document.activeElement) + (e.key === 'ArrowDown' ? 1 : -1);
      (rows[(i + rows.length) % rows.length]).focus();
    }
  });
  function onBack0() { if (curSec === 'search') collapse(); else onBack(); }

  /* Fonctions qui n'existent pas (encore) sous Windows : retirées des menus. */
  const HIDE = /^(Mots de passe|Extensions|Version ordi|Version ordinateur des sites)/;
  const menu0 = drawMenu;
  window.drawMenu = function () {
    menu0();
    $$('#tools .tool').forEach((b) => {
      const s = b.querySelector('span');
      if (HIDE.test(s.textContent)) b.remove();
      if (s.textContent === 'Partager') s.textContent = 'Copier le lien';
    });
    const add = (ic, label, fn) => { const b = el('button', 'tool', ICON[ic] + '<span>' + label + '</span>'); b.onclick = () => { collapse(); fn(); }; $('#tools').append(b); };
    add('search', 'Chercher dans la page', openFind);
    add('note', 'Imprimer', () => A('print'));
    add('desk', 'Plein écran', () => A('win', 'full'));
  };
  const settings0 = drawSettings;
  window.drawSettings = function () {
    settings0();
    $$('#setCats .set, #setList .set').forEach((b) => { const t = b.querySelector('.t'); if (t && HIDE.test(t.textContent)) b.remove(); });
    $('#setList').hidden = !$('#setList').children.length;
  };

  /* Couleurs demandées aux sites et à Windows */
  const apply0 = applySettings;
  function sendTheme() {
    A('source', set.siteDark === 'on' ? 'dark' : set.siteDark === 'off' ? 'light' : set.theme === 'auto' ? 'system' : THEMES[set.theme].base);
  }
  window.applySettings = function (k) { apply0(k); if (k === 'theme' || k === 'dark') sendTheme(); drawStrip(); };
  sendTheme();

  /* Chemins Windows dans la barre d'adresse (C:\dossier\page.html) */
  const resolve0 = resolve;
  window.resolve = function (t) {
    t = (t || '').trim().replace(/^"(.*)"$/, '$1');
    if (/^[a-z]:[\\/]/i.test(t)) return 'file:///' + encodeURI(t.replace(/\\/g, '/')).replace(/#/g, '%23').replace(/\?/g, '%3F');
    return resolve0(t);
  };

  /* ----- Rechercher dans la page ----- */
  const find = el('div', '', '<input placeholder="Chercher dans la page" spellcheck="false"><span></span><button title="Précédent">↑</button><button title="Suivant">↓</button><button title="Fermer">✕</button>');
  find.id = 'findBar';
  find.hidden = true;
  bar.append(find);
  const fi = find.querySelector('input');
  const [fPrev, fNext, fClose] = find.querySelectorAll('button');
  const doFind = (forward, next) => A('search', JSON.stringify({ q: fi.value, forward, next }));
  function openFind() { find.hidden = false; A('focusui'); setTimeout(() => { fi.focus(); fi.select(); }, 30); }
  function closeFind() { find.hidden = true; A('search', '{}'); }
  fi.oninput = () => { find.querySelector('span').textContent = ''; doFind(true, false); };
  fi.onkeydown = (e) => { if (e.key === 'Enter') doFind(!e.shiftKey, true); };
  fPrev.onclick = () => doFind(false, true);
  fNext.onclick = () => doFind(true, true);
  fClose.onclick = closeFind;
  window.onFound = (n, total) => { find.querySelector('span').textContent = total ? n + ' / ' + total : 'Introuvable'; };

  /* ----- Raccourcis clavier (envoyés par main.js, où que soit le curseur) ----- */
  window.onKey = function (k) {
    if (k === 'newtab') newTab();
    else if (k === 'close') shut(cur);
    else if (k === 'reopen') { const u = closed.pop(); if (u) openUrl(u); }
    else if (k === 'address') $('#addr').onclick();
    else if (k === 'next' || k === 'prev') { collapse(); switchTo((cur + (k === 'next' ? 1 : tabs.length - 1)) % tabs.length); }
    else if (/^tab\d$/.test(k)) { const n = +k[3]; collapse(); switchTo(n === 9 ? tabs.length - 1 : Math.min(n - 1, tabs.length - 1)); }
    else if (k === 'incognito') openIncognito();
    else if (k === 'bookmark') { toggleBookmark(); notice(bookmarks.some((b) => b.url === st.url) ? 'Ajouté aux favoris' : 'Retiré des favoris'); }
    else if (k === 'history' || k === 'bookmarks') show(k);
    else if (k === 'find') openFind();
    else if (k === 'home') A('go', homeUrl());
  };
  window.searchText = (q) => openUrl(ENGINES[set.engine].search(q));
  drawStrip();
})();
