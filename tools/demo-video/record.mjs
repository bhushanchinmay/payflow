// PayFlow demo recorder. Drives the operations page in a headless browser, records it,
// and runs the real API calls between scenes. A terminal panel types each real curl call
// and prints the real JSON reply. Usage:
//   node record.mjs --rehearse     check the page and API without recording
//   node record.mjs --cards-only   record only title/diagram/end cards (no Docker needed)
//   node record.mjs                full recording -> out/demo.webm + out/timeline.json
import { chromium } from 'playwright';
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';

const HERE = path.dirname(new URL(import.meta.url).pathname);
const ROOT = path.resolve(HERE, '../..');
const VOICE = path.join(ROOT, 'outputs/voice/trimmed');
const OUT = path.join(HERE, 'out');
const API = 'http://localhost:8080';
const RAIL = 'http://localhost:8081';
const USER = 'operator', PASS = 'operator-local';
const AUTH = 'Basic ' + Buffer.from(`${USER}:${PASS}`).toString('base64');
const A = '00000000-0000-0000-0000-000000000101';
const B = '00000000-0000-0000-0000-000000000201';
const W = 1920, H = 1080;
const args = process.argv.slice(2);
const REHEARSE = args.includes('--rehearse');
const CARDS_ONLY = args.includes('--cards-only');
const TAG = Date.now().toString(36).slice(-4);
const SCENE_PAD = 0.6; // seconds of breathing room after each voice clip

// Fallback scene lengths (seconds) when a voice clip is missing. Matches SCRIPT.md estimates.
const DEFAULT_SECONDS = [8, 15, 8, 12, 9, 9, 11, 13, 11, 9, 12, 11, 8];
const voiceSeconds = i => {
  const f = path.join(VOICE, String(i).padStart(2, '0') + '.wav');
  if (!fs.existsSync(f)) return DEFAULT_SECONDS[i - 1];
  return Number(execFileSync('ffprobe', ['-v', 'error', '-show_entries', 'format=duration', '-of', 'csv=p=0', f]).toString().trim());
};
const compose = (...a) => execFileSync('docker', ['compose', '-p', 'payflow-video', ...a],
  { cwd: ROOT, env: { ...process.env, PATH: process.env.PATH + ':/usr/local/bin' }, stdio: 'ignore' });

// ---------- API helpers ----------
async function api(method, p, { body, key, form } = {}) {
  const headers = { Authorization: AUTH };
  if (key) headers['Idempotency-Key'] = key;
  let payload;
  if (form) payload = form;
  else if (body) { headers['Content-Type'] = 'application/json'; payload = JSON.stringify(body); }
  const r = await fetch(API + p, { method, headers, body: payload });
  const text = await r.text();
  if (!r.ok) throw new Error(`${method} ${p} -> ${r.status} ${text}`);
  return { status: r.status, json: text ? JSON.parse(text) : null };
}
const pay = (amount, key) => api('POST', '/api/v1/payments', {
  key, body: { sourceAccountId: A, destinationAccountId: B, amount, currency: 'INR' } });
const getPayment = async id => (await api('GET', `/api/v1/payments/${id}`)).json;
const statementText = rows => 'external_payment_id,amount,currency,external_status,settlement_date\n' + rows.map(r => r.join(',')).join('\n') + '\n';
const csvForm = text => { const fd = new FormData(); fd.append('file', new Blob([text], { type: 'text/csv' }), 'statement.csv'); return fd; };
const sleep = ms => new Promise(r => setTimeout(r, ms));
const short = id => id.slice(0, 8) + '…';
const shortAcct = id => '…' + id.slice(-12);
const acctName = id => ({ [A]: 'BANK_A', [B]: 'BANK_B', '00000000-0000-0000-0000-000000000999': 'FEE' }[id] || shortAcct(id));
// Compact one-line JSON of chosen fields, values as the API returned them.
const pick = (o, keys) => '{ ' + keys.map(k => `"${k}": ${JSON.stringify(k === 'id' ? short(o[k]) : o[k])}`).join(', ') + ' }';

// ---------- page overlays (injected by the recorder only, the app source is untouched) ----------
const OVERLAY_CSS = `
  header { padding-left: 48px !important; padding-right: 760px !important; }
  nav, main { margin-left: 48px !important; margin-right: 0 !important; max-width: 1080px !important; }
  #demo-cover { position: fixed; inset: 0; z-index: 100000; background: #0b211d; transition: opacity .7s ease; pointer-events: none; }
  #demo-caption { position: fixed; left: 0; right: 0; bottom: 0; z-index: 99998; padding: 20px 48px;
    background: rgba(16,47,42,.95); color: #fff; font: 600 30px/1.3 Inter, system-ui, sans-serif;
    transition: opacity .5s ease, transform .5s ease; }
  #demo-caption.off { opacity: 0; transform: translateY(24px); }
  #demo-caption small { display: block; color: #7ee0bd; font-size: 17px; letter-spacing: .12em; margin-bottom: 4px; }
  #demo-term { position: fixed; top: 112px; right: 36px; width: 700px; height: 800px; z-index: 99997;
    background: #0d1117; border-radius: 12px; box-shadow: 0 22px 60px rgba(0,0,0,.32); overflow: hidden;
    font: 16px/1.5 "SF Mono", ui-monospace, Menlo, monospace; color: #c9d1d9; transition: opacity .6s ease, transform .6s ease; }
  #demo-term.off { opacity: 0; transform: translateX(40px); }
  #demo-term .bar { height: 36px; background: #161b22; display: flex; align-items: center; gap: 8px; padding: 0 14px;
    font: 13px Inter, system-ui, sans-serif; color: #8b949e; }
  #demo-term .bar i { width: 12px; height: 12px; border-radius: 50%; display: inline-block; }
  #demo-term .body { position: absolute; top: 36px; bottom: 0; left: 0; right: 0; padding: 14px 18px; overflow: hidden;
    display: flex; flex-direction: column; justify-content: flex-end; }
  #demo-term .ln { white-space: pre-wrap; word-break: break-all; min-height: 1.5em; flex-shrink: 0; }
  #demo-term .p { color: #7ee0bd; } #demo-term .c { color: #e6edf3; } #demo-term .ok { color: #3fb950; }
  #demo-term .bad { color: #ff7b72; } #demo-term .warn { color: #e3b341; } #demo-term .dim { color: #8b949e; }
  #demo-term .k { color: #79c0ff; } #demo-term .cur { display: inline-block; width: 9px; height: 18px; background: #c9d1d9;
    vertical-align: -3px; animation: blink 1s steps(1) infinite; } @keyframes blink { 50% { opacity: 0; } }
  .demo-hl { background: #fff4c2 !important; outline: 3px solid #f2b705; outline-offset: -3px; transition: background .4s; }
  #demo-cursor { position: fixed; z-index: 99999; pointer-events: none; width: 30px; height: 30px;
    filter: drop-shadow(1px 2px 2px rgba(0,0,0,.35)); }
  table { font-size: .95rem !important; }`;

// Runs before the page's own scripts on every load, so the page never shows unstyled.
function initOverlay(css) {
  if (location.protocol !== 'http:') return;
  const s = document.createElement('style'); s.id = 'demo-style'; s.textContent = css;
  const attach = () => (document.head || document.documentElement).appendChild(s);
  if (document.documentElement) attach();
  else new MutationObserver((_, o) => { if (document.documentElement) { o.disconnect(); attach(); } }).observe(document, { childList: true });
  addEventListener('DOMContentLoaded', () => {
    const add = html => { const d = document.createElement('div'); d.innerHTML = html; document.body.appendChild(d.firstElementChild); };
    add('<div id="demo-cover"></div>');
    add('<div id="demo-caption" class="off"></div>');
    add('<div id="demo-term" class="off"><div class="bar"><i style="background:#ff5f56"></i><i style="background:#ffbd2e"></i><i style="background:#27c93f"></i><span style="margin-left:10px">operator@payflow: ~/payflow (zsh)</span></div><div class="body"></div></div>');
    add('<div id="demo-cursor"><svg width="30" height="30" viewBox="0 0 24 24"><path d="M5 3L19 12L12 13L9 20L5 3Z" fill="white" stroke="black" stroke-width="1.5" stroke-linejoin="round"/></svg></div>');
    const c = document.getElementById('demo-cursor');
    c.style.left = '700px'; c.style.top = '600px';
    document.addEventListener('mousemove', e => { c.style.left = e.clientX + 'px'; c.style.top = e.clientY + 'px'; });
    // Terminal: type a command, then print output lines. Keeps the last lines visible.
    const body = document.querySelector('#demo-term .body');
    const esc = v => String(v).replace(/[&<>]/g, ch => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;' }[ch]));
    const line = (text, cls) => { const d = document.createElement('div'); d.className = 'ln ' + (cls || ''); d.innerHTML = text; body.appendChild(d);
      while (body.children.length > 40) body.firstChild.remove(); return d; };
    window.__term = {
      async type(cmd, cps = 95) {
        document.querySelectorAll('#demo-term .cur').forEach(e => e.remove());
        const rows = cmd.split('\n');
        for (let r = 0; r < rows.length; r++) {
          const d = line(r === 0 ? '<span class="p">$ </span>' : '  ', 'c');
          const span = document.createElement('span'); d.appendChild(span);
          const cur = document.createElement('span'); cur.className = 'cur'; d.appendChild(cur);
          for (const ch of rows[r]) { span.textContent += ch; await new Promise(res => setTimeout(res, 1000 / cps * (ch === ' ' ? 1.6 : 0.6 + Math.random() * 0.8))); }
          cur.remove();
        }
      },
      print(lines) { for (const [t, cls] of lines) line(esc(t), cls); },
      prompt() { document.querySelectorAll('#demo-term .cur').forEach(e => e.remove()); line('<span class="p">$ </span><span class="cur"></span>', 'c'); },
      gap() { line('', ''); },
    };
  });
}

const show = page => page.evaluate(() => {
  document.getElementById('demo-cover').style.opacity = 0;
  document.getElementById('demo-term').classList.remove('off');
});
const caption = (page, step, text) => page.evaluate(([s, t]) => {
  const el = document.getElementById('demo-caption');
  const set = () => { el.innerHTML = `<small>${s}</small>${t}`; el.classList.remove('off'); };
  if (el.classList.contains('off')) set(); else { el.classList.add('off'); setTimeout(set, 450); }
}, [step, text]).then(() => sleep(500));
// Type a command in the terminal, then print its output lines ([text, class] pairs).
async function term(page, cmd, out = []) {
  await page.evaluate(c => window.__term.type(c), cmd);
  await sleep(250);
  if (out.length) await page.evaluate(o => window.__term.print(o), out);
  await page.evaluate(() => window.__term.prompt());
  await sleep(400);
}
const termPrint = (page, out) => page.evaluate(o => window.__term.print(o), out);

// ---------- human-like mouse ----------
let mx = 700, my = 600;
const rand = (a, b) => a + Math.random() * (b - a);
// Curved, eased path: slow start, fast middle, slow landing, like a real hand.
async function glide(page, x, y) {
  const dist = Math.hypot(x - mx, y - my);
  const steps = Math.max(12, Math.min(45, Math.round(dist / 18)));
  const bend = rand(-0.18, 0.18) * dist;
  const nx = -(y - my) / (dist || 1), ny = (x - mx) / (dist || 1);
  const cx = (mx + x) / 2 + nx * bend, cy = (my + y) / 2 + ny * bend;
  const sx = mx, sy = my;
  for (let i = 1; i <= steps; i++) {
    const t = i / steps, e = t < .5 ? 4 * t * t * t : 1 - Math.pow(-2 * t + 2, 3) / 2;
    await page.mouse.move((1 - e) ** 2 * sx + 2 * (1 - e) * e * cx + e * e * x, (1 - e) ** 2 * sy + 2 * (1 - e) * e * cy + e * e * y);
    await sleep(12);
  }
  mx = x; my = y;
}
// Small slow drift while waiting, so the pointer never looks frozen.
async function idle(page, ms) {
  const end = Date.now() + ms;
  while (end - Date.now() > 1200) {
    await glide(page, Math.min(1100, Math.max(60, mx + rand(-60, 60))), Math.min(900, Math.max(140, my + rand(-40, 40))));
    await sleep(Math.min(end - Date.now() - 600, rand(900, 1800)));
  }
  const rest = end - Date.now(); if (rest > 0) await sleep(rest);
}
async function moveAndClick(page, selector, label) {
  const el = page.locator(selector).first();
  if (!(await el.isVisible())) throw new Error(`not visible: ${label} (${selector})`);
  const box = await el.boundingBox();
  await glide(page, box.x + box.width * rand(.35, .65), box.y + box.height * rand(.35, .65));
  await sleep(rand(300, 550));
  await page.mouse.down(); await sleep(rand(60, 110)); await page.mouse.up();
  await sleep(rand(400, 650));
}
async function tab(page, view) {
  await moveAndClick(page, `.tab[data-view="${view}"]`, `tab ${view}`);
  await page.waitForFunction(() => document.querySelector('#message').textContent.startsWith('Updated'));
}
async function refresh(page) {
  await moveAndClick(page, '#refresh', 'Refresh');
  await page.waitForFunction(() => document.querySelector('#message').textContent.startsWith('Updated'), null, { timeout: 15000 });
  await sleep(300);
}
// Highlight table rows / cards that contain any of the given texts, and scroll the first into view.
const highlight = (page, texts, scope = 'tr, .card') => page.evaluate(([ts, sc]) => {
  document.querySelectorAll('.demo-hl').forEach(e => e.classList.remove('demo-hl'));
  const hits = [...document.querySelectorAll(sc.split(',').map(x => `.panel.active ${x.trim()}`).join(', '))]
    .filter(e => ts.some(t => e.textContent.includes(t)));
  hits.forEach(e => e.classList.add('demo-hl'));
  hits[0]?.scrollIntoView({ behavior: 'smooth', block: 'center' });
  return hits.length;
}, [texts, scope]);

// Poll a payment, printing each check in the terminal, until it reaches the wanted status.
async function watchStatus(page, id, want) {
  await page.evaluate(c => window.__term.type(c), `curl -s -u operator:$PW localhost:8080/api/v1/payments/${short(id)} | jq .status`);
  const t0 = Date.now();
  for (let i = 0; i < 80; i++) {
    const p = await getPayment(id);
    const secs = ((Date.now() - t0) / 1000).toFixed(1).padStart(4);
    await termPrint(page, [[`"${p.status}"   +${secs}s`, p.status === want ? 'ok' : 'warn']]);
    if (p.status === want) { await page.evaluate(() => window.__term.prompt()); return p; }
    await sleep(1000);
  }
  throw new Error(`payment ${id} never reached ${want}`);
}

// ---------- cards (title, diagram, end) ----------
const CARD_BASE = `<style>body{margin:0;height:100vh;display:flex;align-items:center;justify-content:center;
  background:radial-gradient(circle at 30% 20%,#1d4d44,#0b211d 70%);color:#fff;font-family:Inter,system-ui,sans-serif}
  .eyebrow{color:#7ee0bd;letter-spacing:.2em;font-weight:700;font-size:22px}
  h1{font-size:120px;margin:10px 0}p{font-size:34px;color:#cfe3dc;margin:0}
  .fade{animation:f 1s ease both}@keyframes f{from{opacity:0;transform:translateY(16px)}to{opacity:1}}
  .out{animation:o .6s ease forwards}@keyframes o{to{opacity:0}}</style>`;
const TITLE_HTML = `${CARD_BASE}<div class="fade" style="text-align:center"><div class="eyebrow">BACKEND PAYMENTS DEMO</div>
  <h1>PayFlow</h1><p>Account-to-account payments that stay correct when things go wrong</p>
  <p style="margin-top:40px;font-size:24px;color:#8fb5aa">Java 21 · Spring Boot 3.5 · PostgreSQL 16 · Kafka</p></div>`;
const box = (x, y, w, t, s, c = '#163c35', d = 0) => `<div class="b" style="left:${x}px;top:${y}px;width:${w}px;background:${c};animation-delay:${d}s"><b>${t}</b><span>${s}</span></div>`;
const DIAGRAM_HTML = `${CARD_BASE}<style>.d{position:relative;width:1600px;height:640px}
  .b{position:absolute;box-sizing:border-box;height:120px;display:flex;flex-direction:column;justify-content:center;border:2px solid #3f8c7a;border-radius:16px;padding:22px;text-align:center;opacity:0;animation:f .6s ease forwards}
  .b b{display:block;font-size:30px}.b span{font-size:20px;color:#a9cfc4}
  svg{position:absolute;inset:0}svg g{opacity:0;animation:f .6s ease 2.4s forwards}</style>
  <div class="d"><div class="eyebrow" style="position:absolute;top:-60px">HOW IT FITS TOGETHER</div>
  <svg width="1600" height="640"><defs><marker id="a" markerWidth="10" markerHeight="10" refX="8" refY="5" orient="auto"><path d="M0,0 L10,5 L0,10z" fill="#7ee0bd"/></marker></defs>
  <g stroke="#7ee0bd" stroke-width="3" fill="none" marker-end="url(#a)">
  <path d="M260 125 H416"/><path d="M640 200 V356"/><path d="M860 125 H1016"/><path d="M1240 125 H1326"/><path d="M1330 165 H1244"/><path d="M1020 165 H864"/></g></svg>
  ${box(20, 80, 240, 'Operator', 'sends a payment', '#163c35', 0)}
  ${box(420, 80, 440, 'Payment service', 'API · ledger · settlement · reconciliation', '#163c35', .5)}
  ${box(470, 360, 340, 'PostgreSQL', 'source of truth, locked history', '#1f3550', 1)}
  ${box(1020, 80, 220, 'Kafka', 'message queue', '#3a2f17', 1.5)}
  ${box(1330, 80, 260, 'Rail simulator', 'fake network: ok · reject · timeout', '#3d2230', 2)}
  </div>`;
const END_HTML = `${CARD_BASE}<div class="fade" style="text-align:center"><div class="eyebrow">WHAT PAYFLOW GUARANTEES</div>
  <h1 style="font-size:84px">No double payments.<br>No lost messages.</h1>
  <p>Money stays on hold while its status is unknown.</p>
  <p style="margin-top:40px;font-size:24px;color:#8fb5aa">Local demo · simulated payment network · sample INR funds</p></div>`;

// ---------- main ----------
const timeline = [];
let t0 = 0;
async function scene(i, page, fn) {
  const start = Date.now();
  timeline.push({ scene: i, start: (start - t0) / 1000 });
  console.log(`scene ${i} at ${((start - t0) / 1000).toFixed(1)}s`);
  await fn();
  const left = start + (voiceSeconds(i) + SCENE_PAD) * 1000 - Date.now();
  if (left > 0) await (page.url().startsWith('http') ? idle(page, left) : sleep(left));
  timeline[timeline.length - 1].end = (Date.now() - t0) / 1000;
}
const card = (page, html, i) => scene(i, page, () => page.setContent(html));

async function openOps(page) {
  await page.evaluate(() => { document.documentElement.style.background = '#0b211d'; document.body.style.transition = 'opacity .6s'; document.body.style.opacity = 0; });
  await sleep(600);
  await page.goto(API + '/');
  await page.waitForFunction(() => window.__term && document.querySelector('#message').textContent.startsWith('Updated'));
}

async function main() {
  fs.mkdirSync(OUT, { recursive: true });
  const browser = await chromium.launch();
  const context = await browser.newContext({
    viewport: { width: W, height: H }, deviceScaleFactor: 1,
    httpCredentials: { username: USER, password: PASS },
    ...(REHEARSE ? {} : { recordVideo: { dir: OUT, size: { width: W, height: H } } }),
  });
  await context.addInitScript(initOverlay, OVERLAY_CSS);
  const page = await context.newPage();
  t0 = Date.now();
  try {
    if (REHEARSE) {
      await openOps(page); await show(page);
      for (const v of ['payments', 'accounts', 'settlements', 'reconciliation']) await tab(page, v);
      await refresh(page);
      await term(page, 'echo rehearsal', [['rehearsal', 'dim']]);
      const accts = (await api('GET', '/api/v1/accounts')).json;
      console.log('REHEARSAL OK. accounts:', accts.map(a => `${a.name}=${a.balance} reserved=${a.reservedBalance}`).join(' | '));
      console.log('rail:', await fetch(RAIL + '/actuator/health').then(r => r.status).catch(e => e.message));
      return;
    }

    await card(page, TITLE_HTML, 1);
    await card(page, DIAGRAM_HTML, 2);
    if (CARDS_ONLY) { await card(page, END_HTML, 13); return; }

    await openOps(page);
    await scene(3, page, async () => {
      await show(page);
      await caption(page, 'STARTING POINT', 'Two demo bank accounts with ₹10,000 each, and an empty fee account');
      await tab(page, 'accounts');
      await highlight(page, ['BANK_A_DEMO', 'BANK_B_DEMO', 'FEE_REVENUE'], '.card');
      const accts = (await api('GET', '/api/v1/accounts')).json.filter(a => a.name !== 'SYSTEM_EQUITY');
      await term(page, `curl -s -u operator:$PW localhost:8080/api/v1/accounts \\\n  | jq '.[] | {name, balance, reservedBalance}'`,
        accts.map(a => [pick(a, ['name', 'balance', 'reservedBalance']), 'k']));
    });

    let ok;
    await scene(4, page, async () => {
      await caption(page, 'STEP 1 · SUCCESSFUL PAYMENT', 'Send ₹100 from Bank A to Bank B');
      const key = `pay-100-${TAG}`;
      const cmd = `curl -s -u operator:$PW -X POST localhost:8080/api/v1/payments \\\n  -H 'Idempotency-Key: ${key}' -H 'Content-Type: application/json' \\\n  -d '{"sourceAccountId":"${shortAcct(A)}","destinationAccountId":"${shortAcct(B)}",\n       "amount":"100.00","currency":"INR"}'`;
      await page.evaluate(c => window.__term.type(c), cmd);
      const r = await pay('100.00', key); ok = r.json.payment.id;
      await termPrint(page, [[`HTTP ${r.status} Accepted`, 'dim'], [pick(r.json.payment, ['id', 'status', 'amount', 'fee']), 'k']]);
      await page.evaluate(() => window.__term.prompt());
      await tab(page, 'payments'); await refresh(page); await highlight(page, [ok]);
      await watchStatus(page, ok, 'COMMITTED');
      await refresh(page); await highlight(page, [ok]);
      const ledger = (await api('GET', `/api/v1/payments/${ok}/ledger`)).json;
      await term(page, `curl -s -u operator:$PW localhost:8080/api/v1/payments/${short(ok)}/ledger`,
        ledger.map(e => [`${e.direction.padEnd(6)} ${String(e.amount).padStart(6)} INR  ${acctName(e.accountId)}`, e.direction === 'DEBIT' ? 'warn' : 'ok']));
      await tab(page, 'accounts'); await highlight(page, [A, B], '.card');
    });

    await scene(5, page, async () => {
      await caption(page, 'STEP 2 · SAME REQUEST SENT TWICE', 'Same request key → the original payment comes back. No double charge.');
      const key = `pay-100-${TAG}`;
      await page.evaluate(c => window.__term.type(c), `# same request again, same Idempotency-Key\ncurl -s -u operator:$PW -X POST localhost:8080/api/v1/payments \\\n  -H 'Idempotency-Key: ${key}' ... (same body)`);
      const r = await pay('100.00', key);
      const same = r.json.payment.id === ok;
      await termPrint(page, [[pick(r.json.payment, ['id', 'status']), 'k'], [same ? '→ same id as before, no second payment ✓' : '→ DIFFERENT ID ✗', same ? 'ok' : 'bad']]);
      await page.evaluate(() => window.__term.prompt());
      await tab(page, 'payments'); await refresh(page); await highlight(page, [ok]);
    });

    await scene(6, page, async () => {
      await caption(page, 'STEP 3 · REVERSAL', 'Undo by adding new entries. Old history is never edited or deleted.');
      await page.evaluate(c => window.__term.type(c), `curl -s -u operator:$PW -X POST \\\n  localhost:8080/api/v1/payments/${short(ok)}/reversals \\\n  -H 'Idempotency-Key: rev-${TAG}'`);
      const r = await api('POST', `/api/v1/payments/${ok}/reversals`, { key: `rev-${TAG}` });
      await termPrint(page, [[`HTTP ${r.status} Accepted`, 'dim'], [pick(r.json.payment, ['id', 'status']), 'k']]);
      await page.evaluate(() => window.__term.prompt());
      await tab(page, 'accounts'); await refresh(page);
      await page.evaluate(() => document.querySelector('#ledger h3')?.scrollIntoView({ behavior: 'smooth' }));
      await sleep(2200);
      await page.evaluate(() => window.scrollTo({ top: 0, behavior: 'smooth' }));
    });

    let won;
    await scene(7, page, async () => {
      await caption(page, 'STEP 4 · TWO PAYMENTS AT THE SAME MOMENT', 'Two ₹6,000 payments, but only enough money for one');
      await page.evaluate(c => window.__term.type(c), `# two ₹6,000 payments sent in parallel\ncurl ... -H 'Idempotency-Key: c1-${TAG}' -d '{... "amount":"6000.00" ...}' &\ncurl ... -H 'Idempotency-Key: c2-${TAG}' -d '{... "amount":"6000.00" ...}' &\nwait`);
      const rs = await Promise.all([pay('6000.00', `c1-${TAG}`), pay('6000.00', `c2-${TAG}`)]);
      const ps = rs.map(r => r.json.payment);
      won = ps.find(p => p.status === 'SENT')?.id;
      await termPrint(page, ps.map(p => [pick(p, ['id', 'status', 'amount']), p.status === 'REJECTED' ? 'bad' : 'ok']));
      await page.evaluate(() => window.__term.prompt());
      await tab(page, 'payments'); await refresh(page); await highlight(page, ps.map(p => p.id));
      if (won) { let p; for (let i = 0; i < 40 && (p = await getPayment(won)).status !== 'COMMITTED'; i++) await sleep(500); }
      await refresh(page); await highlight(page, ps.map(p => p.id));
    });

    let unk;
    await scene(8, page, async () => {
      await caption(page, 'STEP 5 · THE NETWORK GOES QUIET', 'Timeout → status UNKNOWN, and the money stays on hold');
      await page.evaluate(c => window.__term.type(c), `# tell the fake payment network to time out next\ncurl -s -X POST localhost:8081/demo/next-result/TIMEOUT`);
      const rail = await (await fetch(RAIL + '/demo/next-result/TIMEOUT', { method: 'POST' })).text();
      await termPrint(page, [[rail, 'k']]);
      await page.evaluate(c => window.__term.type(c), `curl -s -u operator:$PW -X POST localhost:8080/api/v1/payments \\\n  -H 'Idempotency-Key: unk-${TAG}' -d '{... "amount":"10.00" ...}'`);
      const r = await pay('10.00', `unk-${TAG}`); unk = r.json.payment.id;
      await termPrint(page, [[pick(r.json.payment, ['id', 'status', 'amount', 'fee']), 'k']]);
      await watchStatus(page, unk, 'UNKNOWN');
      const bal = (await api('GET', `/api/v1/accounts/${A}/balance`)).json;
      await term(page, `curl -s -u operator:$PW localhost:8080/api/v1/accounts/${shortAcct(A)}/balance`,
        [[pick(bal, ['balance', 'reservedBalance', 'availableBalance']), 'warn'], ['→ ₹10 + ₹1 fee still on hold', 'warn']]);
      await tab(page, 'payments'); await refresh(page); await highlight(page, [unk]);
      await sleep(1800);
      await tab(page, 'accounts'); await refresh(page); await highlight(page, [A], '.card');
    });

    const today = new Date().toISOString().slice(0, 10);
    await scene(9, page, async () => {
      await caption(page, 'STEP 6 · BANK STATEMENT FIXES IT', 'Upload the statement → the payment is confirmed and the hold is released');
      const text = statementText([[won, '6000.00', 'INR', 'SUCCESS', today], [unk, '10.00', 'INR', 'SUCCESS', today]]);
      await term(page, 'cat statement.csv', text.trim().split('\n').map((l, i) => [i ? l.replace(/^([0-9a-f]{8})[0-9a-f-]+/, '$1…') : l, i ? 'c' : 'dim']));
      await page.evaluate(c => window.__term.type(c), `curl -s -u operator:$PW -F file=@statement.csv \\\n  localhost:8080/api/v1/reconciliation-runs`);
      const run = (await api('POST', '/api/v1/reconciliation-runs', { form: csvForm(text) })).json;
      await termPrint(page, [[pick(run, ['settlementDate', 'rowCount', 'breakCount']), 'ok']]);
      await watchStatus(page, unk, 'COMMITTED');
      await tab(page, 'payments'); await refresh(page); await highlight(page, [unk]);
      await sleep(1500);
      await tab(page, 'accounts'); await refresh(page); await highlight(page, [A], '.card');
    });

    await scene(10, page, async () => {
      await caption(page, 'STEP 7 · A MISMATCH IS FLAGGED', 'Statement says ₹11, our records say ₹10 → a break opens for review');
      const text = statementText([[won, '6000.00', 'INR', 'SUCCESS', today], [unk, '11.00', 'INR', 'SUCCESS', today]]);
      await page.evaluate(c => window.__term.type(c), `# same file, but the bank says 11.00 for ${short(unk)}\ncurl -s -u operator:$PW -F file=@statement-2.csv \\\n  localhost:8080/api/v1/reconciliation-runs`);
      const run = (await api('POST', '/api/v1/reconciliation-runs', { form: csvForm(text) })).json;
      await termPrint(page, [[pick(run, ['rowCount', 'breakCount']), 'bad']]);
      const brk = (await api('GET', '/api/v1/reconciliation-breaks')).json.filter(b => b.status === 'OPEN');
      await term(page, `curl -s -u operator:$PW localhost:8080/api/v1/reconciliation-breaks \\\n  | jq '.[] | select(.status=="OPEN") | {type, details}'`, brk.map(b => [pick(b, ['type', 'details']), 'bad']));
      await tab(page, 'reconciliation'); await refresh(page); await highlight(page, [unk]);
    });

    await scene(11, page, async () => {
      await caption(page, 'STEP 8 · KAFKA GOES DOWN', 'Kafka stopped. The payment waits safely in the database.');
      await page.evaluate(c => window.__term.type(c), 'docker compose stop kafka');
      compose('stop', 'kafka');
      await termPrint(page, [[' ✔ Container payflow-video-kafka-1  Stopped', 'bad']]);
      await page.evaluate(c => window.__term.type(c), `curl -s -u operator:$PW -X POST localhost:8080/api/v1/payments \\\n  -H 'Idempotency-Key: outbox-${TAG}' -d '{... "amount":"5.00" ...}'`);
      const r = await pay('5.00', `outbox-${TAG}`); const id = r.json.payment.id;
      await termPrint(page, [[pick(r.json.payment, ['id', 'status', 'amount']), 'warn'], ['→ saved, event waits in the outbox table', 'warn']]);
      await tab(page, 'payments'); await refresh(page); await highlight(page, [id]);
      await caption(page, 'STEP 8 · KAFKA COMES BACK', 'The waiting message is sent and the payment completes');
      await page.evaluate(c => window.__term.type(c), 'docker compose start kafka');
      compose('start', 'kafka');
      await termPrint(page, [[' ✔ Container payflow-video-kafka-1  Started', 'ok']]);
      await watchStatus(page, id, 'COMMITTED');
      await refresh(page); await highlight(page, [id]);
    });

    await scene(12, page, async () => {
      await caption(page, 'STEP 9 · CLOSING THE DAY', 'Net positions add up to zero, and balances match the ledger');
      await page.evaluate(c => window.__term.type(c), `curl -s -u operator:$PW -X POST localhost:8080/api/v1/settlement-windows \\\n  -H 'Content-Type: application/json' -d '{"businessDate":"${today}","currency":"INR"}'`);
      const w = (await api('POST', '/api/v1/settlement-windows', { body: { businessDate: today, currency: 'INR' } })).json;
      await termPrint(page, [[pick(w, ['businessDate', 'status']), 'k']]);
      await page.evaluate(c => window.__term.type(c), `curl -s -u operator:$PW -X POST \\\n  localhost:8080/api/v1/settlement-windows/${short(w.id)}/close`);
      const closed = (await api('POST', `/api/v1/settlement-windows/${w.id}/close`)).json;
      await termPrint(page, [[`status: "${closed.status}"`, 'ok'], ...closed.positions.map(p => [`${p.participant}: ${p.netAmount}`, 'k'])]);
      await tab(page, 'settlements'); await refresh(page); await highlight(page, [today]);
      const diffs = (await api('GET', '/api/v1/balance-reconciliation')).json;
      await term(page, 'curl -s -u operator:$PW localhost:8080/api/v1/balance-reconciliation',
        [[JSON.stringify(diffs), diffs.length ? 'bad' : 'ok'], [diffs.length ? '→ balances differ ✗' : '→ no differences: stored balances = ledger ✓', diffs.length ? 'bad' : 'ok']]);
    });

    await card(page, END_HTML, 13);
  } finally {
    fs.writeFileSync(path.join(OUT, 'timeline.json'), JSON.stringify(timeline, null, 2));
    await context.close();
    if (!REHEARSE) {
      const src = await page.video().path();
      const dest = path.join(OUT, CARDS_ONLY ? 'cards.webm' : 'demo.webm');
      fs.renameSync(src, dest);
      console.log('video:', dest);
    }
    await browser.close();
  }
}
main().catch(e => { console.error('DEMO ERROR:', e.message); process.exitCode = 1; });
