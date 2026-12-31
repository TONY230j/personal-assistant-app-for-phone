// Tests the browser page. First start Google's Firebase database emulator on port 9000 and run the app tests with EMULATOR=http://127.0.0.1:9000
const { chromium } = require('playwright'), http = require('http'), fs = require('fs'), path = require('path');
const D = path.join(__dirname, '../docs'), S = process.argv[2] || '.', j = JSON.parse(fs.readFileSync(path.join(__dirname, '../app/build/link-sample.json')));
const T = { html: 'text/html', js: 'text/javascript', css: 'text/css', json: 'application/json', svg: 'image/svg+xml' }; let n = 0; const ok = (c, m) => { console.log(c ? 'ok  ' : 'FAIL', m); if (!c) n++; };
(async () => {
  const srv = http.createServer((q, r) => { let p = q.url.split('?')[0]; if (p === '/') p = '/index.html'; const f = path.join(D, p); if (!fs.existsSync(f)) { r.writeHead(404); return r.end(); } r.writeHead(200, { 'content-type': T[f.split('.').pop()] || 'text/plain' }); r.end(fs.readFileSync(f)); }).listen(8123);
  const b = await chromium.launch(), W = 'http://localhost:8123/', emu = 'http://127.0.0.1:9000';
  const mk = async o => { const x = await b.newContext(o); let down = false; const errs = [], hosts = new Set();
    x.on('request', r => hosts.add(new URL(r.url()).host));
    await x.route('https://*.firebaseio.com/**', async r => { if (down) return r.abort(); const a = await fetch(emu + new URL(r.request().url()).pathname + '?ns=demo'); r.fulfill({ status: a.status, body: await a.text(), headers: { 'access-control-allow-origin': '*', 'content-type': 'application/json' } }); });
    const p = await x.newPage(); p.on('pageerror', e => errs.push(e.message)); p.on('console', m => m.type() === 'error' && !/Failed to load/.test(m.text()) && errs.push(m.text())); return { x, p, errs, hosts, down: v => down = v }; };
  const has = (p, t) => p.getByText(t).first().waitFor({ timeout: 6000 }).then(() => true, () => false);
  // phone: scanned code
  const a = await mk({ viewport: { width: 390, height: 844 } }); await a.p.goto(W + '#demo.firebaseio.com/' + j.code);
  ok(await has(a.p, 'Send logo to Asha <b>today</b>'), 'scanned link opens the data, and mail text is never run as HTML'); ok(!a.p.url().includes(j.code.slice(0, 9)), 'code leaves the address bar'); ok(await has(a.p, 'Overdue: Asha తెలుగు, ₹5,000'), 'Telugu, rupees and overdue');
  await a.p.screenshot({ path: S + '/p1.png' }); await a.p.getByRole('button', { name: 'Money' }).click(); ok(await has(a.p, 'OVERDUE, was due'), 'invoices'); await a.p.getByRole('button', { name: 'Job' }).click(); ok(await a.p.getByRole('button', { name: 'Money' }).count() === 0, 'money is hidden in Job'); await a.p.getByRole('button', { name: 'Memory' }).click(); ok(await has(a.p, 'Nothing saved here.'), 'spaces are not mixed');
  ok(await a.p.evaluate(() => document.documentElement.scrollWidth <= innerWidth), 'no sideways scrolling');
  await a.p.waitForTimeout(500); a.down(true); await a.x.setOffline(true); await a.p.reload(); ok(await has(a.p, 'No internet. This is the last saved copy.') && await has(a.p, 'Send logo to Asha'), 'opens with no internet'); await a.x.setOffline(false); a.down(false);
  const raw = await a.p.evaluate(() => localStorage.getItem('day-copy')); ok(!/logo|Asha/.test(raw), 'saved copy is locked text');
  // laptop: typed code
  const l = await mk({ viewport: { width: 1280, height: 800 }, colorScheme: 'dark' }); await l.p.goto(W + '#demo.firebaseio.com'); ok(await l.p.locator('#host').inputValue() === 'demo.firebaseio.com', 'address filled in from the page link');
  await l.p.fill('#code', 'ABCD'); await l.p.getByRole('button', { name: 'Link this device' }).click(); ok(await has(l.p, 'The code has 20 letters'), 'short code explained'); await l.p.fill('#code', 'ABCD-EFGH-JKLM-NPQR-STUV'); await l.p.getByRole('button', { name: 'Link this device' }).click(); ok(await has(l.p, 'Nothing was found for this code'), 'wrong code explained');
  await l.p.screenshot({ path: S + '/p3.png' }); await l.p.fill('#code', j.code.toLowerCase().replace(/-/g, ' ')); await l.p.getByRole('button', { name: 'Link this device' }).click(); ok(await has(l.p, 'Call the bank'), 'typed code opens the data'); await l.p.screenshot({ path: S + '/p2.png' });
  const e = await mk({}); await e.p.goto(W + '#evil.com/' + j.code); await e.p.waitForTimeout(600); ok(![...e.hosts].some(h => h.includes('evil')) && await has(e.p, 'Link this device'), 'another address is refused');
  // removed on the main phone
  for (const body of [JSON.stringify({ k: j.key }), 'null']) await fetch(`${emu}/s/${j.id}.json?ns=demo`, { method: 'PUT', body });
  await l.p.getByRole('button', { name: 'Refresh' }).click(); ok(await has(l.p, 'This device was removed'), 'removed device is told'); ok(await l.p.evaluate(() => !localStorage.getItem('day-copy') && !localStorage.getItem('day-link')), 'and its copy and code are deleted');
  for (const y of [a, l, e]) ok(!y.errs.length, 'no page errors ' + y.errs.join(' | ')); ok([...a.hosts, ...l.hosts].every(h => /^(localhost:8123|demo\.firebaseio\.com)$/.test(h)), 'talks only to the page and Firebase');
  await b.close(); srv.close(); console.log(n ? n + ' FAILED' : 'ALL OK');
})();
