// Tests the browser page against a pretend GitHub. Run the app tests first: they leave a locked sample in app/build/link-sample.json
const { chromium } = require('playwright'), http = require('http'), fs = require('fs'), path = require('path');
const D = path.join(__dirname, '../docs'), S = process.argv[2] || '.', j = JSON.parse(fs.readFileSync(path.join(__dirname, '../app/build/link-sample.json')));
const T = { html: 'text/html', js: 'text/javascript', css: 'text/css', json: 'application/json', svg: 'image/svg+xml' }, G = 'ab12'.repeat(8), AT = 'me-1/' + G; let n = 0; const ok = (c, m) => { console.log(c ? 'ok  ' : 'FAIL', m); if (!c) n++; };
(async () => {
  const srv = http.createServer((q, r) => { let p = q.url.split('?')[0]; if (p === '/') p = '/index.html'; const f = path.join(D, p); if (!fs.existsSync(f)) { r.writeHead(404); return r.end(); } r.writeHead(200, { 'content-type': T[f.split('.').pop()] || 'text/plain' }); r.end(fs.readFileSync(f)); }).listen(8123);
  const b = await chromium.launch(), W = 'http://localhost:8123/', H = { 'access-control-allow-origin': '*' };
  const mk = async o => { const x = await b.newContext(o), g = { raw: 200, api: 200, down: false, text: j.text }, errs = [], hosts = new Set();
    x.on('request', r => hosts.add(new URL(r.url()).host));
    await x.route('https://gist.githubusercontent.com/**', r => { if (g.down) return r.abort(); const u = new URL(r.request().url()).pathname; const hit = u === `/${AT}/raw/${j.file}`; r.fulfill({ status: hit ? g.raw : 404, body: hit && g.raw === 200 ? g.text : 'no', headers: H }); });
    await x.route('https://api.github.com/**', r => { if (g.down) return r.abort(); const hit = new URL(r.request().url()).pathname === '/gists/' + G; r.fulfill({ status: hit ? g.api : 404, contentType: 'application/json', body: JSON.stringify(hit && g.api === 200 ? { files: { [j.file]: { content: g.text, truncated: false } } } : {}), headers: H }); });
    const p = await x.newPage(); p.on('pageerror', e => errs.push(e.message)); p.on('console', m => m.type() === 'error' && !/Failed to load/.test(m.text()) && errs.push(m.text())); return { x, p, g, errs, hosts }; };
  const has = (p, t) => p.getByText(t).first().waitFor({ timeout: 6000 }).then(() => true, () => false), press = (p, name) => p.getByRole('button', { name }).click();
  // phone: scanned code
  const a = await mk({ viewport: { width: 390, height: 844 } }); await a.p.goto(W + '#' + AT + '/' + j.code);
  ok(await has(a.p, 'Send logo to Asha <b>today</b>'), 'scanned link opens the data, and mail text is never run as HTML'); ok(!a.p.url().includes(j.code.slice(0, 9)) && !a.p.url().includes(G), 'code leaves the address bar'); ok(await has(a.p, 'Overdue: Asha తెలుగు, ₹5,000'), 'Telugu, rupees and overdue');
  await a.p.screenshot({ path: S + '/p1.png' }); await press(a.p, 'Money'); ok(await has(a.p, 'OVERDUE, was due'), 'invoices'); await press(a.p, 'Job'); ok(await a.p.getByRole('button', { name: 'Money' }).count() === 0, 'money is hidden in Job'); await press(a.p, 'Memory'); ok(await has(a.p, 'Nothing saved here.'), 'spaces are not mixed');
  ok(await a.p.evaluate(() => document.documentElement.scrollWidth <= innerWidth), 'no sideways scrolling');
  await a.p.waitForTimeout(500); a.g.down = true; await a.x.setOffline(true); await a.p.reload(); ok(await has(a.p, 'No internet. This is the last saved copy.') && await has(a.p, 'Send logo to Asha'), 'opens with no internet'); await a.x.setOffline(false); a.g.down = false;
  const raw = await a.p.evaluate(() => localStorage.getItem('day-copy')); ok(!/logo|Asha/.test(raw), 'saved copy is locked text');
  // laptop: typed code
  const l = await mk({ viewport: { width: 1280, height: 800 }, colorScheme: 'dark' }); await l.p.goto(W); ok(await has(l.p, 'tap Send page address there') && await l.p.locator('#code').count() === 0, 'without the address it says how to get it'); await l.p.goto(W + '#' + AT); await l.p.reload();
  await l.p.fill('#code', 'ABCD'); await press(l.p, 'Link this device'); ok(await has(l.p, 'The code has 20 letters'), 'short code explained'); await l.p.fill('#code', 'ABCD-EFGH-JKLM-NPQR-STUV'); await press(l.p, 'Link this device'); ok(await has(l.p, 'GitHub did not answer properly') || await has(l.p, 'Nothing was found'), 'wrong code opens nothing');
  await l.p.screenshot({ path: S + '/p3.png' }); await l.p.fill('#code', j.code.toLowerCase().replace(/-/g, ' ')); l.g.raw = 404; await press(l.p, 'Link this device'); ok(await has(l.p, 'Call the bank'), 'typed code opens the data, also when only the second address works'); await l.p.screenshot({ path: S + '/p2.png' });
  const e = await mk({}); for (const h of ['evil.com/' + G, 'me-1/../../evil', 'me-1%2F..%2Fx/' + G]) { await e.p.goto(W + '#' + h + '/' + j.code); await e.p.reload(); await e.p.waitForTimeout(300); } ok(e.hosts.size === 1 && await has(e.p, 'Link this device'), 'strange addresses are refused');
  // GitHub has trouble: nothing may be lost
  const stays = () => l.p.evaluate(() => !!localStorage.getItem('day-copy') && !!localStorage.getItem('day-link'));
  for (const [r, q, m] of [[404, 403, 'busy'], [500, 404, 'half broken'], [503, 503, 'down']]) { l.g.raw = r; l.g.api = q; await press(l.p, 'Refresh'); ok(await has(l.p, 'GitHub did not answer properly') && await stays() && await has(l.p, 'Call the bank'), `GitHub ${m}: the copy stays`); }
  l.g.raw = 200; l.g.text = j.other; await press(l.p, 'Refresh'); ok(await has(l.p, 'This code does not open the copy') && await stays(), 'a copy locked for another device is not shown'); l.g.text = j.text;
  // removed on the main phone
  l.g.raw = l.g.api = 404; await press(l.p, 'Refresh'); ok(await has(l.p, 'This device was removed'), 'removed device is told'); ok(await l.p.evaluate(() => !localStorage.getItem('day-copy') && !localStorage.getItem('day-link')), 'and its copy and code are deleted');
  for (const y of [a, l, e]) ok(!y.errs.length, 'no page errors ' + y.errs.join(' | ')); ok([...a.hosts, ...l.hosts].every(h => /^(localhost:8123|gist\.githubusercontent\.com|api\.github\.com)$/.test(h)), 'talks only to the page and GitHub');
  await b.close(); srv.close(); console.log(n ? n + ' FAILED' : 'ALL OK');
})();
