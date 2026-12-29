const esc = value => String(value ?? '').replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const table = (headers, rows) => `<div class="table-wrap"><table><thead><tr>${headers.map(h => `<th>${esc(h)}</th>`).join('')}</tr></thead><tbody>${rows.length ? rows.join('') : `<tr><td colspan="${headers.length}" class="muted">No records yet</td></tr>`}</tbody></table></div>`;
const badge = status => `<span class="status">${esc(status)}</span>`;
const message = document.querySelector('#message');
let activeView = 'payments';
let pending;
let accountId = '';
let ledgerPage = 0;

async function get(path, signal) {
  const response = await fetch(path, { signal });
  if (!response.ok) throw new Error(`HTTP ${response.status}`);
  return response.json();
}

async function update(load) {
  pending?.abort();
  const request = new AbortController();
  pending = request;
  message.textContent = 'Loading…';
  try {
    const render = await load(request.signal);
    if (pending !== request) return;
    render();
    message.textContent = `Updated ${new Date().toLocaleTimeString()}`;
  } catch (error) {
    if (pending === request) message.textContent = `Could not load data: ${error.message}`;
  }
}

async function payments(signal) {
  const rows = await get('/api/v1/payments', signal);
  return () => {
    document.querySelector('#payment-data').innerHTML = table(['ID','Status','Amount','Fee','Created','Timeline'], rows.map(p =>
      `<tr><td><code>${esc(p.id)}</code></td><td>${badge(p.status)}</td><td>${esc(p.amount)} ${esc(p.currency)}</td><td>${esc(p.fee)}</td><td>${esc(p.createdAt)}</td><td><button type="button" data-timeline="${esc(p.id)}" aria-expanded="false" aria-label="Timeline for ${esc(p.id)}">Show timeline</button></td></tr>`));
  };
}

function loadTimeline(button) {
  const id = button.dataset.timeline;
  const row = button.closest('tr');
  const shown = document.querySelector('#payment-timeline');
  if (shown && shown.previousElementSibling === row) {
    pending?.abort();
    pending = undefined;
    if (message.textContent === 'Loading…') message.textContent = '';
    shown.remove();
    button.textContent = 'Show timeline';
    button.setAttribute('aria-expanded', 'false');
    return;
  }
  update(async signal => {
    const steps = await get(`/api/v1/payments/${encodeURIComponent(id)}/timeline`, signal);
    return () => {
      const previous = document.querySelector('#payment-timeline');
      const previousButton = previous?.previousElementSibling.querySelector('button');
      if (previousButton) {
        previousButton.textContent = 'Show timeline';
        previousButton.setAttribute('aria-expanded', 'false');
      }
      previous?.remove();
      row.insertAdjacentHTML('afterend', `<tr id="payment-timeline"><td colspan="6">${table(['Status','Time','Reason'], steps.map(step =>
        `<tr><td>${badge(step.status)}</td><td>${esc(step.occurredAt)}</td><td>${esc(step.reason)}</td></tr>`))}</td></tr>`);
      button.textContent = 'Hide timeline';
      button.setAttribute('aria-expanded', 'true');
    };
  });
}

function fetchLedger(selected, page, signal) {
  const params = new URLSearchParams({page});
  if (selected) params.set('accountId', selected);
  return get(`/api/v1/ledger-entries?${params}`, signal);
}

function renderLedger(data, selected, page) {
  accountId = selected;
  ledgerPage = page;
  document.querySelector('#ledger-account').value = selected;
  document.querySelector('#ledger-data').innerHTML = table(['Journal','Account','Direction','Amount','Created'], data.entries.map(e =>
    `<tr><td><code>${esc(e.journalId)}</code></td><td><code>${esc(e.accountId)}</code></td><td>${badge(e.direction)}</td><td>${esc(e.amount)} ${esc(e.currency)}</td><td>${esc(e.createdAt)}</td></tr>`));
  document.querySelector('#ledger-page').textContent = `Page ${page + 1}`;
  document.querySelector('#ledger-previous').disabled = page === 0;
  document.querySelector('#ledger-next').disabled = !data.hasNext;
}

async function accounts(signal) {
  const selected = accountId;
  const [balances, ledger] = await Promise.all([get('/api/v1/accounts', signal), fetchLedger(selected, 0, signal)]);
  return () => {
    document.querySelector('#account-data').innerHTML = `<div class="cards">${balances.map(a =>
      `<article class="card"><h3>${esc(a.name)}</h3><div>${esc(a.participant)}</div><p><strong>${esc(a.balance)} ${esc(a.currency)}</strong></p><div class="muted">Reserved ${esc(a.reservedBalance)} · Available ${esc(a.availableBalance)}</div><code>${esc(a.id)}</code></article>`).join('')}</div>`;
    document.querySelector('#ledger-account').replaceChildren(new Option('All accounts', ''),
      ...balances.map(a => new Option(a.name, a.id)));
    document.querySelector('#ledger').hidden = false;
    renderLedger(ledger, selected, 0);
  };
}

function loadLedger(selected, page) {
  update(async signal => {
    const ledger = await fetchLedger(selected, page, signal);
    return () => renderLedger(ledger, selected, page);
  });
}

async function settlements(signal) {
  const rows = await get('/api/v1/settlement-windows', signal);
  return () => {
    document.querySelector('#settlement-data').innerHTML = table(['Date','Status','Currency','Positions'], rows.map(w =>
      `<tr><td>${esc(w.businessDate)}</td><td>${badge(w.status)}</td><td>${esc(w.currency)}</td><td>${w.positions.map(p => `${esc(p.participant)}: ${esc(p.netAmount)}`).join('<br>')}</td></tr>`));
  };
}

async function reconciliation(signal) {
  const [runs, breaks] = await Promise.all([get('/api/v1/reconciliation-runs', signal), get('/api/v1/reconciliation-breaks', signal)]);
  return () => {
    const runTable = table(['Date','Rows','Breaks','Created'], runs.map(r =>
      `<tr><td>${esc(r.settlementDate)}</td><td>${esc(r.rowCount)}</td><td>${esc(r.breakCount)}</td><td>${esc(r.createdAt)}</td></tr>`));
    const breakTable = table(['Type','External ID','Details','Version'], breaks.filter(b => b.status === 'OPEN').map(b =>
      `<tr><td>${badge(b.type)}</td><td><code>${esc(b.externalPaymentId)}</code></td><td>${esc(b.details)}</td><td>${esc(b.version)}</td></tr>`));
    document.querySelector('#reconciliation-data').innerHTML = `<h3>Runs</h3>${runTable}<h3>Open breaks</h3>${breakTable}`;
  };
}

const views = { payments, accounts, settlements, reconciliation };
document.querySelectorAll('.tab').forEach(button => button.addEventListener('click', () => {
  if (activeView === button.dataset.view) return;
  activeView = button.dataset.view;
  document.querySelectorAll('.tab,.panel').forEach(item => item.classList.remove('active'));
  button.classList.add('active');
  document.getElementById(activeView).classList.add('active');
  update(views[activeView]);
}));
document.querySelector('#payment-data').addEventListener('click', event => {
  const button = event.target.closest('button[data-timeline]');
  if (button) loadTimeline(button);
});
document.querySelector('#ledger-account').addEventListener('change', event => {
  const selected = event.target.value;
  event.target.value = accountId;
  loadLedger(selected, 0);
});
document.querySelector('#ledger-previous').addEventListener('click', () => loadLedger(accountId, ledgerPage - 1));
document.querySelector('#ledger-next').addEventListener('click', () => loadLedger(accountId, ledgerPage + 1));
document.querySelector('#refresh').addEventListener('click', () => update(views[activeView]));
update(views[activeView]);
