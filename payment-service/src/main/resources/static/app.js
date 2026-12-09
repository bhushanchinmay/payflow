const esc = value => String(value ?? '').replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const table = (headers, rows) => `<div class="table-wrap"><table><thead><tr>${headers.map(h => `<th>${esc(h)}</th>`).join('')}</tr></thead><tbody>${rows.length ? rows.join('') : `<tr><td colspan="${headers.length}" class="muted">No records yet</td></tr>`}</tbody></table></div>`;
const get = async path => { const response = await fetch(path); if (!response.ok) throw new Error(`${response.status} ${await response.text()}`); return response.json(); };

async function load() {
  document.querySelector('#message').textContent = 'Loading…';
  try {
    const [payments, accounts, settlements, runs, breaks] = await Promise.all([
      get('/api/v1/payments'), get('/api/v1/accounts'), get('/api/v1/settlement-windows'),
      get('/api/v1/reconciliation-runs'), get('/api/v1/reconciliation-breaks')
    ]);
    const [timelines, ledgerEntries] = await Promise.all([
      Promise.all(payments.map(p => get(`/api/v1/payments/${p.id}/timeline`))),
      Promise.all(accounts.map(a => get(`/api/v1/accounts/${a.id}/entries`)))
    ]);
    document.querySelector('#payment-data').innerHTML = table(['ID','Status','Amount','Fee','Timeline','Created'], payments.map((p, index) => `<tr><td><code>${esc(p.id)}</code></td><td><span class="status">${esc(p.status)}</span></td><td>${esc(p.amount)} ${esc(p.currency)}</td><td>${esc(p.fee)}</td><td>${timelines[index].map(step => `<span class="status">${esc(step.status)}</span>`).join(' ')}</td><td>${esc(p.createdAt)}</td></tr>`));
    const allEntries = ledgerEntries.flat().sort((a, b) => a.createdAt.localeCompare(b.createdAt));
    document.querySelector('#account-data').innerHTML = `<div class="cards">${accounts.map(a => `<article class="card"><h3>${esc(a.name)}</h3><div>${esc(a.participant)}</div><p><strong>${esc(a.balance)} ${esc(a.currency)}</strong></p><div class="muted">Reserved ${esc(a.reservedBalance)} · Available ${esc(a.availableBalance)}</div><code>${esc(a.id)}</code></article>`).join('')}</div><h3>Immutable entries</h3>${table(['Journal','Account','Direction','Amount','Created'], allEntries.map(e => `<tr><td><code>${esc(e.journalId)}</code></td><td><code>${esc(e.accountId)}</code></td><td><span class="status">${esc(e.direction)}</span></td><td>${esc(e.amount)} ${esc(e.currency)}</td><td>${esc(e.createdAt)}</td></tr>`))}`;
    document.querySelector('#settlement-data').innerHTML = table(['Date','Status','Currency','Positions'], settlements.map(w => `<tr><td>${esc(w.businessDate)}</td><td><span class="status">${esc(w.status)}</span></td><td>${esc(w.currency)}</td><td>${w.positions.map(p => `${esc(p.participant)}: ${esc(p.netAmount)}`).join('<br>')}</td></tr>`));
    const open = breaks.filter(b => b.status === 'OPEN');
    document.querySelector('#reconciliation-data').innerHTML = `<h3>Runs</h3>${table(['Date','Rows','Breaks','Created'], runs.map(r => `<tr><td>${esc(r.settlementDate)}</td><td>${esc(r.rowCount)}</td><td>${esc(r.breakCount)}</td><td>${esc(r.createdAt)}</td></tr>`))}<h3>Open breaks</h3>${table(['Type','External ID','Details','Version'], open.map(b => `<tr><td><span class="status">${esc(b.type)}</span></td><td><code>${esc(b.externalPaymentId)}</code></td><td>${esc(b.details)}</td><td>${esc(b.version)}</td></tr>`))}`;
    document.querySelector('#message').textContent = `Updated ${new Date().toLocaleTimeString()}`;
  } catch (error) { document.querySelector('#message').textContent = `Could not load data: ${error.message}`; }
}

document.querySelectorAll('.tab').forEach(button => button.addEventListener('click', () => {
  document.querySelectorAll('.tab,.panel').forEach(item => item.classList.remove('active'));
  button.classList.add('active'); document.querySelector(`#${button.dataset.view}`).classList.add('active');
}));
document.querySelector('#refresh').addEventListener('click', load);
load();
