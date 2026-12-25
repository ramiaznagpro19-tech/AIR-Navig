/* Traduction de la page sur place : le texte est envoyé au moteur du PC par petits lots, et les liens, images
 * et boutons d'origine sont gardés (seuls les textes changent). */
(function () {
  if (window.top !== window) return;
  const SKIP = /^(SCRIPT|STYLE|NOSCRIPT|CODE|PRE|TEXTAREA|INPUT|SELECT|SVG|MATH|CANVAS|VIDEO|AUDIO|IFRAME|OBJECT|EMBED|TEMPLATE|KBD|SAMP)$/i;
  const LETTER = /\p{L}{2}/u;
  const skip = (e) => SKIP.test(e.tagName) || e.translate === false || e.isContentEditable || e.classList.contains('notranslate') || e.id === 'air-reader-bar';
  let on = false;
  const done = new WeakSet();
  const units = new Map();
  let queue = [];
  let busy = 0;
  const inline = (e) => { const d = getComputedStyle(e).display; return d.startsWith('inline') || d === 'contents'; };
  const esc = (s) => s.replace(/[&<>]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;' })[c]);

  function onlyInline(e) {
    for (const c of e.children) if (!SKIP.test(c.tagName) && c.tagName !== 'IMG' && c.tagName !== 'BR' && (!inline(c) || !onlyInline(c))) return false;
    return true;
  }
  function walk(e) {
    if (skip(e) || done.has(e)) return;
    const text = [...e.childNodes].some((n) => n.nodeType === 3 && LETTER.test(n.data));
    if (onlyInline(e) && (text || inline(e) || [...e.children].some(inline))) {
      if (LETTER.test(e.textContent)) { done.add(e); units.set(e, null); seen.observe(e); }
      return;
    }
    if (text) for (const n of e.childNodes) if (n.nodeType === 3 && LETTER.test(n.data) && !done.has(n)) { done.add(n); if (!units.has(e)) { units.set(e, []); seen.observe(e); } (units.get(e) || []).push(n); }
    for (const c of e.children) walk(c);
    if (e.shadowRoot) for (const c of e.shadowRoot.children) walk(c);
  }
  const seen = new IntersectionObserver((list) => {
    for (const i of list) if (i.isIntersecting) { seen.unobserve(i.target); queue.push(i.target); }
    pump();
  }, { rootMargin: '100% 0px' });

  function pack(e, keep) {
    let s = '';
    for (const n of e.childNodes) {
      if (n.nodeType === 3) s += esc(n.data);
      else if (n.nodeType === 1) {
        const id = keep.push(n) - 1;
        if (skip(n) || !LETTER.test(n.textContent)) s += '<img id="' + id + '">';
        else s += '<b id="' + id + '">' + pack(n, keep) + '</b>';
      }
    }
    return s;
  }
  function unpack(from, into, keep, used) {
    const out = [];
    for (const n of from.childNodes) {
      if (n.nodeType === 3) out.push(document.createTextNode(n.data));
      else if (n.nodeType === 1) {
        const o = keep[+n.id];
        if (!o) { if (n.textContent) out.push(document.createTextNode(n.textContent)); continue; }
        if (n.tagName === 'IMG') { if (!used.has(o)) { used.add(o); out.push(o); } continue; }
        const t = used.has(o) ? o.cloneNode(false) : o;
        used.add(o);
        unpack(n, t, keep, used);
        done.add(t);
        out.push(t);
      }
    }
    into.replaceChildren(...out);
  }
  async function pump() {
    while (on && busy < 2 && queue.length) {
      busy++;
      const jobs = [];
      for (const e of queue.splice(0, 12)) {
        const nodes = units.get(e);
        units.delete(e);
        if (!e.isConnected) continue;
        if (nodes) nodes.forEach((n) => jobs.push({ html: esc(n.data), put: (h) => { const p = new DOMParser().parseFromString(h, 'text/html').body.textContent; n.data = /^\s/.test(n.data) ? ' ' + p.trim() + ' ' : p; } }));
        else {
          const keep = [];
          const html = pack(e, keep);
          jobs.push({ html, put: (h) => unpack(new DOMParser().parseFromString(h, 'text/html').body, e, keep, new Set()) });
        }
      }
      ipcRenderer.invoke('page-tr', jobs.map((j) => j.html)).then((r) => {
        if (on && Array.isArray(r)) { r.forEach((h, i) => { try { jobs[i].put(h); } catch (x) { /* la page a changé entre-temps */ } }); watch.takeRecords(); }
      }, () => {}).finally(() => { busy--; pump(); });
    }
  }
  let t = 0;
  const watch = new MutationObserver(() => { if (on && !t) t = setTimeout(() => { t = 0; if (on) walk(document.body); }, 400); });
  airListeners.push((m) => {
    if (!m || !m.trstart || on || !document.body) return;
    on = true;
    walk(document.body);
    watch.observe(document.body, { childList: true, subtree: true });
    if (LETTER.test(document.title)) ipcRenderer.invoke('page-tr', [esc(document.title)]).then((r) => { if (r) document.title = new DOMParser().parseFromString(r[0], 'text/html').body.textContent; }, () => {});
    const at = [...document.querySelectorAll('input[placeholder],textarea[placeholder]')].filter((e) => LETTER.test(e.placeholder)).slice(0, 60);
    if (at.length) ipcRenderer.invoke('page-tr', at.map((e) => esc(e.placeholder))).then((r) => { if (r) r.forEach((h, i) => { at[i].placeholder = new DOMParser().parseFromString(h, 'text/html').body.textContent; }); }, () => {});
  });

  /* Langue réelle de la page quand elle ne l'annonce pas. */
  const WORDS = { en: 'the and of to is in that for with you this are', fr: 'le la les des et est une dans pour que vous sur', es: 'el los las de que una por con para es del más', de: 'der die und das ist nicht ein mit für auf den sie', it: 'il di che è per una con sono del della non più', pt: 'os de que uma para com não é do da em mais', nl: 'de het een van en is dat op voor met niet zijn' };
  function guess() {
    const s = (document.body ? document.body.innerText : '').slice(0, 5000);
    const n = (re) => (s.match(re) || []).length;
    const scripts = [['ja', n(/[\u3040-\u30ff]/g)], ['ko', n(/[\uac00-\ud7af]/g)], ['ar', n(/[\u0600-\u06ff]/g)], ['he', n(/[\u0590-\u05ff]/g)], ['el', n(/[\u0370-\u03ff]/g)], ['th', n(/[\u0e00-\u0e7f]/g)], ['hi', n(/[\u0900-\u097f]/g)], ['ru', n(/[\u0400-\u04ff]/g)], ['zh', n(/[\u4e00-\u9fff]/g) - 1]].sort((a, b) => b[1] - a[1])[0];
    // L'écriture doit dominer la page, pas seulement y figurer (pages en plusieurs langues).
    if (scripts[1] > 60 && scripts[1] > n(/\p{L}/gu) * 0.35) return scripts[0] === 'ru' && /[іїєґ]/i.test(s) ? 'uk' : scripts[0];
    const w = s.toLowerCase().split(/[^\p{L}]+/u);
    const best = Object.entries(WORDS).map(([l, x]) => { const set = new Set(x.split(' ')); return [l, w.filter((y) => set.has(y)).length]; }).sort((a, b) => b[1] - a[1]);
    return best[0][1] >= 8 && best[0][1] > best[1][1] * 1.25 ? best[0][0] : '';
  }
  const say = () => setTimeout(() => ipcRenderer.send('page', { langguess: guess() }), 250);
  if (document.readyState === 'complete') say(); else window.addEventListener('load', say, { once: true });
})();
