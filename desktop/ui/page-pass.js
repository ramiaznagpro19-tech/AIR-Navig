/* Mots de passe dans les pages : repère les formulaires, remplit, et signale un identifiant à enregistrer. */
(function () {
  if (window.top !== window || !/^https?:$/.test(location.protocol)) return;
  const ask = (w) => ipcRenderer.invoke('page-ask', w);
  const tell = (m) => ipcRenderer.send('page', m);
  const seen = (e) => { const r = e.getBoundingClientRect(); return r.width > 20 && r.height > 8 && getComputedStyle(e).visibility !== 'hidden' && !e.disabled; };
  const passes = () => [...document.querySelectorAll('input[type=password]')].filter(seen);
  const isUser = (e) => /^(text|email|tel|)$/.test(e.getAttribute('type') || '') && !/search|otp|one-time|captcha|code/i.test((e.name || '') + (e.id || '') + (e.autocomplete || ''));
  const strongUser = (e) => /username|email/.test(e.autocomplete || '') || e.type === 'email' || /user|login|email|identifiant|courriel/i.test((e.name || '') + (e.id || ''));
  function userFor(pw) {
    const all = [...(pw && pw.form ? pw.form : document).querySelectorAll('input')].filter((e) => isUser(e) && seen(e));
    if (!pw) return all.find(strongUser) || null;
    const before = all.filter((e) => e.compareDocumentPosition(pw) & Node.DOCUMENT_POSITION_FOLLOWING);
    return before.reverse().find(strongUser) || before[0] || null;
  }
  const isNew = (pw, list) => /new-password/.test(pw.autocomplete || '') || (list.length > 1 && !/current-password/.test(pw.autocomplete || ''));
  const typed = new WeakSet();
  const filled = new WeakSet();
  function put(e, v) {
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set.call(e, v);
    for (const t of ['input', 'change']) e.dispatchEvent(new Event(t, { bubbles: true }));
  }
  function fill(c, force) {
    const list = passes();
    const pw = list.find((p) => !isNew(p, list)) || (force ? list[0] : null);
    if (pw && pw.form && location.protocol === 'https:' && /^http:/.test(pw.form.action || '')) return;
    const user = userFor(pw);
    if (user && c.user && (force || !user.value)) put(user, c.user);
    if (pw && (force || !pw.value)) { put(pw, c.pass); filled.add(pw); }
  }

  let last = '';
  let timer = 0;
  async function look() {
    timer = 0;
    const list = passes();
    const u = list.length ? null : userFor(null);
    const key = list.length + '|' + !!(u && strongUser(u)) + '|' + location.pathname;
    if (key === last) return;
    last = key;
    tell({ pwfields: list.length, pwnew: list.some((p) => isNew(p, list)) });
    if (!list.length && !(u && strongUser(u))) return;
    const c = await ask('login').catch(() => null);
    if (c) fill(c, false);
  }
  const later = () => { if (!timer) timer = setTimeout(look, 350); };
  const start = () => { look(); new MutationObserver(later).observe(document.documentElement, { childList: true, subtree: true, attributes: true, attributeFilter: ['type', 'style', 'class', 'hidden'] }); };
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start, { once: true }); else start();

  let sent = '';
  function grab() {
    const list = passes().filter((p) => p.value);
    if (!list.length) {
      const u = userFor(null);
      if (u && u.value && strongUser(u)) tell({ creduser: u.value.slice(0, 300) });
      return;
    }
    if (!list.some((p) => typed.has(p))) return;
    let pw = list[0];
    const fresh = list.filter((p) => /new-password/.test(p.autocomplete || ''));
    if (fresh.length) pw = fresh[0];
    else if (list.length === 3) pw = list[1];
    else if (list.length === 2 && list[0].value !== list[1].value) pw = list[1];
    const u = userFor(list[0]);
    const c = { user: ((u && u.value) || '').slice(0, 300), pass: pw.value.slice(0, 1000) };
    const k = c.user + '\0' + c.pass;
    if (k === sent) return;
    sent = k;
    tell({ cred: c });
    setTimeout(() => { if (!passes().length) tell({ credgone: 1 }); }, 1800);
  }
  document.addEventListener('input', (e) => { if (e.isTrusted && e.target && e.target.type === 'password') typed.add(e.target); }, true);
  document.addEventListener('submit', grab, true);
  document.addEventListener('keydown', (e) => { if (e.isTrusted && e.key === 'Enter' && e.target && e.target.tagName === 'INPUT') grab(); }, true);
  document.addEventListener('click', (e) => { if (e.isTrusted && e.target.closest && e.target.closest('button,[type=submit],[role=button],a')) grab(); }, true);

  airListeners.push(async (m) => {
    if (!m || !m.pwask) return;
    const c = await ask('grant').catch(() => null);
    if (!c) return;
    if (c.fresh) passes().forEach((p) => { put(p, c.fresh); typed.add(p); }); else fill(c, true);
  });
})();
