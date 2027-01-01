'use strict';
// Shows the locked copy that your main phone sends. The code never leaves this device: it only makes the place and the key.
const USER = /^[a-z0-9][a-z0-9-]{0,38}$/i, GIST = /^[0-9a-f]{20,40}$/, CODE = /^[2-9A-HJ-NP-Z]{20}$/;
const SPACES = { JOB: 'Job', FREELANCE: 'Freelancing', CONTENT: 'Content', PERSONAL: 'Personal' };
const app = document.getElementById('app'), enc = new TextEncoder(), keep = localStorage;
let data = null, status = '', bad = false, tab = 'Today', space = null, busy = false;

const tidy = s => s.toUpperCase().replace(/[^A-Z0-9]/g, '');
async function mac(code, what) {
  const k = await crypto.subtle.importKey('raw', enc.encode(code), { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
  return new Uint8Array(await crypto.subtle.sign('HMAC', k, enc.encode('day-assistant ' + what)));
}
const place = async code => [...await mac(code, 'id')].map(b => b.toString(16).padStart(2, '0')).join('').slice(0, 40);
async function unlock(text, code) {
  const b = Uint8Array.from(atob(text), c => c.charCodeAt(0));
  const k = await crypto.subtle.importKey('raw', await mac(code, 'key'), 'AES-GCM', false, ['decrypt']);
  const small = await crypto.subtle.decrypt({ name: 'AES-GCM', iv: b.slice(0, 12), additionalData: enc.encode('DAYLINK2') }, k, b.slice(12));
  return new Response(new Blob([small]).stream().pipeThrough(new DecompressionStream('gzip'))).json();
}
const link = () => { try { const l = JSON.parse(keep.getItem('day-link')); return l && USER.test(l.user) && GIST.test(l.gist) && CODE.test(l.code) ? l : null; } catch { return null; } };
function forget() { keep.removeItem('day-link'); keep.removeItem('day-copy'); data = null; }

/** Reads the newest copy. Without internet, the last saved copy stays on the screen. */
async function load(l, first) {
  const o = { cache: 'no-store', credentials: 'omit', referrerPolicy: 'no-referrer' }; let text = null, gone = false, other = false;
  try {
    const file = `day-${(await place(l.code)).slice(0, 12)}.txt`, r = await fetch(`https://gist.githubusercontent.com/${l.user}/${l.gist}/raw/${file}`, o).catch(() => null);
    if (r && r.ok) text = await r.text();
    else { // asked a second way, so one wrong answer never deletes the copy here
      const a = await fetch(`https://api.github.com/gists/${l.gist}`, o);
      if (a.ok) { const f = (await a.json()).files[file]; if (f && !f.truncated) text = f.content; other = !f; } else gone = a.status === 404 && !!r && r.status === 404;
    }
  } catch { status = first ? 'No connection. Check the internet, then try again.' : 'No internet. This is the last saved copy.'; bad = true; return false; }
  if (!text) {
    if (other && first) status = 'This code is not right. Check each letter on your main phone.';
    else if (!gone) status = 'GitHub did not answer properly. It will be tried again in a few minutes.';
    else if (first) status = 'Nothing was found. On your main phone, open Setup, part 9, tap Show code, and use that page address and code.';
    else { forget(); status = 'This device was removed on your main phone. The saved copy here is deleted.'; }
    bad = true; return false;
  }
  let x; try { x = await unlock(text, l.code); } catch { status = 'This code does not open the copy. Check the code.'; bad = true; return false; }
  status = ''; bad = false; if (!first && data && x.made < data.made) return true; // GitHub sometimes still gives an older copy for a few minutes
  data = x; keep.setItem('day-link', JSON.stringify(l)); keep.setItem('day-copy', text); return true;
}

// ---- drawing: only text is ever inserted, never HTML ----
function el(tag, props = {}, ...kids) { const e = document.createElement(tag); for (const [k, v] of Object.entries(props)) k.startsWith('aria') ? e.setAttribute(k, v) : e[k] = v; e.append(...kids.filter(k => k != null && k !== '')); return e; }
const date = (s, o = { weekday: 'short', day: 'numeric', month: 'short' }) => new Date(s.length === 10 ? s + 'T12:00' : s).toLocaleDateString('en-GB', o).replace(',', '');
const time = s => new Date(s).toLocaleTimeString('en-US', { hour: 'numeric', minute: '2-digit' });
const today = () => { const d = new Date(); return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`; };
const mine = x => !space || x.space === space;
const list = items => el('ul', {}, ...items);
const empty = t => el('p', { className: 'soft' }, t);
function due(t) { if (!t.due) return t.words ? `Due: "${t.words}"` : ''; return 'Due ' + date(t.due) + (t.due.includes('T23:59') ? (t.words ? ` ("${t.words}")` : '') : ', ' + time(t.due)); }
const taskRow = t => el('li', {}, el('strong', {}, t.title), el('span', { className: 'small ' + (t.urgent || (t.due && t.due.slice(0, 10) < today()) ? 'alert' : 'soft') }, [SPACES[t.space], due(t), t.urgent ? 'Urgent' : ''].filter(Boolean).join('  ·  ')));
function grouped(items, row) {
  if (space) return [list(items.map(row))];
  return Object.keys(SPACES).flatMap(s => { const l = items.filter(x => x.space === s); return l.length ? [el('h2', {}, SPACES[s]), list(l.map(row))] : []; });
}
const views = {
  Today() {
    const out = [], ask = data.tasks.filter(t => t.ask && mine(t)), late = data.invoices.filter(i => !i.paid && i.due && i.due < today());
    if (late.length && (!space || space === 'FREELANCE')) out.push(el('p', { className: 'alert' }, late.length === 1 ? `Overdue: ${late[0].client}, ${late[0].amount}` : `${late.length} invoices are overdue`));
    const days = data.days.filter(d => d.date >= today()).map(d => [d, d.items.filter(i => i.calendar || mine(i))]).filter(([, i]) => i.length);
    if (!days.length) out.push(empty('Nothing is planned.'));
    out.push(el('div', { className: 'cols' }, ...days.map(([d, items]) => el('section', {}, el('h2', {}, d.date === today() ? 'Today' : date(d.date)), list(items.map(i => el('li', { className: 'time' + (i.calendar ? ' cal' : '') },
      el('span', { className: 'small' }, i.allDay ? 'All day' : time(i.at)), el('span', {}, el('strong', {}, i.title), el('span', { className: 'small' + (i.late ? ' alert' : '') }, (i.calendar ? 'Calendar' : SPACES[i.space]) + (i.late ? '  ·  After its due time' : ''))))))))));
    const left = data.left.filter(mine); if (left.length) out.push(el('h2', {}, 'No room in the next 7 days'), list(left.map(taskRow)));
    if (ask.length) out.push(el('h2', {}, 'Is this work for you?'), el('p', { className: 'soft small' }, 'Answer these on your main phone.'), list(ask.map(taskRow)));
    return out;
  },
  Tasks() { const l = data.tasks.filter(t => !t.ask && mine(t)); return l.length ? grouped(l, taskRow) : [empty('No open tasks here.')]; },
  Money() {
    const row = i => el('li', {}, el('strong', {}, `${i.client}, ${i.amount}`), el('span', { className: 'small ' + (!i.paid && i.due && i.due < today() ? 'alert' : 'soft') }, [`Invoice ${i.no}`, i.what, i.paid ? 'Paid ' + date(i.paid) : i.due ? (i.due < today() ? 'OVERDUE, was due ' : 'Due ') + date(i.due) : 'Unpaid'].filter(Boolean).join('  ·  ')));
    const open = data.invoices.filter(i => !i.paid), paid = data.invoices.filter(i => i.paid);
    return [el('h2', {}, 'Unpaid'), open.length ? list(open.map(row)) : empty('No unpaid invoices.'), ...(paid.length ? [el('h2', {}, 'Paid'), list(paid.map(row))] : []),
      el('h2', {}, 'Clients'), data.clients.length ? list(data.clients.map(c => el('li', {}, el('strong', {}, c.name)))) : empty('No clients yet.')];
  },
  Content() { return data.posts.length ? [list(data.posts.map(p => el('li', {}, el('strong', {}, p.title), el('span', { className: 'small soft' }, [p.stage, p.date ? date(p.date) : 'No date'].join('  ·  ')))))] : [empty('No content planned.')]; },
  Memory() { const l = data.facts.filter(mine); return l.length ? grouped(l, f => el('li', {}, f.text)) : [empty('Nothing saved here.')]; },
};
function draw() {
  if (!data) return drawForm();
  const tabs = ['Today', 'Tasks', ...(!space || space === 'FREELANCE' ? ['Money'] : []), ...(!space || space === 'CONTENT' ? ['Content'] : []), 'Memory']; if (!tabs.includes(tab)) tab = 'Today';
  const chip = (t, on, f) => el('button', { type: 'button', 'aria-pressed': String(on), onclick: () => { f(); draw(); } }, t);
  const old = Date.now() - new Date(data.made) > 24 * 3600e3;
  app.replaceChildren(
    el('header', {}, el('div', {}, el('h1', {}, date(today(), { weekday: 'long', day: 'numeric', month: 'long' })),
      el('p', { className: 'small ' + (old ? 'alert' : 'soft') }, `From your main phone: ${date(data.made)}, ${time(data.made)}` + (old ? '. This is more than a day old. Open Day Assistant on your main phone.' : ''))),
      el('button', { type: 'button', onclick: refresh, disabled: busy }, busy ? 'Checking...' : 'Refresh')),
    ...(status ? [el('p', { className: bad ? 'alert' : 'soft', role: 'status' }, status)] : []),
    el('nav', { 'aria-label': 'Space' }, chip('All', !space, () => space = null), ...Object.entries(SPACES).map(([k, n]) => chip(n, space === k, () => space = k))),
    el('nav', { 'aria-label': 'Section' }, ...tabs.map(t => chip(t, tab === t, () => tab = t))),
    el('div', {}, ...views[tab]()),
    el('footer', {}, el('button', { type: 'button', onclick: () => { if (confirm('Delete the saved copy and the code from this device?')) { forget(); status = 'This device forgot your data.'; bad = false; draw(); } } }, 'Forget on this device'), el('span', { className: 'soft small' }, 'Viewing only. To change something, use your main phone.')));
}
const fromHash = () => { const m = decodeURIComponent(location.hash.slice(1)).split('/'); return USER.test(m[0]) && GIST.test(m[1] || '') ? { user: m[0], gist: m[1], code: tidy(m[2] || '') } : null; };
function drawForm() {
  const at = fromHash(), say = el('p', { className: bad ? 'alert' : 'soft', role: 'status' }, status), go = el('button', { className: 'main' }, 'Link this device'), c = el('input', { id: 'code', autocomplete: 'off', spellcheck: false, required: true, placeholder: 'ABCD-EFGH-JKLM-NPQR-STUV' });
  app.replaceChildren(el('h1', {}, 'Link this device'), el('p', { className: 'soft' }, 'On your main phone, open Day Assistant > Setup > part 9, and tap Link a device.'),
    at ? el('form', { onsubmit: async e => { e.preventDefault(); const l = { ...at, code: tidy(c.value) };
      if (!CODE.test(l.code)) { say.textContent = 'The code has 20 letters and numbers. It never has 0, 1, I or O.'; say.className = 'alert'; return; }
      go.disabled = true; say.textContent = 'Checking...'; say.className = 'soft'; if (await load(l, true)) { history.replaceState(null, '', location.pathname); draw(); } else { go.disabled = false; say.textContent = status; say.className = 'alert'; } } },
      el('label', {}, 'Code', c), go, say)
      : el('div', {}, el('p', {}, 'Phone or tablet: scan the code shown there. Computer: tap Send page address there, and open that address here.'), say),
    el('p', { className: 'soft small' }, 'Use only your own devices. Anyone who can open this browser can see the data.'));
}
async function refresh() { const l = link(); if (!l || busy) return; busy = true; draw(); await load(l, false); busy = false; draw(); }
async function start() {
  if ('serviceWorker' in navigator) navigator.serviceWorker.register('sw.js').catch(() => {});
  const m = fromHash();
  if (m && CODE.test(m.code)) { // scanned: the code leaves the address bar at once
    history.replaceState(null, '', location.pathname + '#' + m.user + '/' + m.gist); app.replaceChildren(el('p', {}, 'Linking...')); const old = link();
    const won = await load(m, true); if (won) history.replaceState(null, '', location.pathname); if (won || !old) { draw(); return; }
  } else if (location.hash && !link()) { draw(); return; }
  const l = link(); if (!l) { draw(); return; }
  try { data = await unlock(keep.getItem('day-copy'), l.code); } catch { data = null; }
  if (data) draw(); await refresh();
}
document.addEventListener('visibilitychange', () => { if (!document.hidden) refresh(); });
setInterval(() => { if (!document.hidden) refresh(); }, 300e3);
start();
