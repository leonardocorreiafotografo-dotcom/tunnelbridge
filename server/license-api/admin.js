'use strict';
// Painel de administração web: visão geral, planos (CRUD), vendas/pagamentos e
// dispositivos/telemetria. Protegido por HTTP Basic Auth (qualquer usuário, senha =
// CREATOR_PASSWORD) — o navegador pede login uma vez e guarda pra próxima.

const env = require('./env');
const store = require('./store');
const plans = require('./plans');
const devices = require('./devices');

const DAY_MS = 86400000;

function send(res, status, obj) {
  const body = JSON.stringify(obj);
  res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Content-Length': Buffer.byteLength(body) });
  res.end(body);
}

function requireAuth(req, res) {
  if (!env.CREATOR_PASSWORD) {
    send(res, 503, { error: 'CREATOR_PASSWORD não configurada no servidor — painel desativado' });
    return false;
  }
  const header = req.headers.authorization || '';
  if (header.startsWith('Basic ')) {
    const decoded = Buffer.from(header.slice(6), 'base64').toString('utf8');
    const idx = decoded.indexOf(':');
    const pass = idx >= 0 ? decoded.slice(idx + 1) : decoded;
    if (pass === env.CREATOR_PASSWORD) return true;
  }
  res.writeHead(401, { 'WWW-Authenticate': 'Basic realm="TunnelNet Admin"', 'Content-Type': 'text/plain; charset=utf-8' });
  res.end('Senha necessária');
  return false;
}

function ordersSummary() {
  const all = store.list();
  const now = Date.now();
  const paid = all.filter((o) => o.status === 'paid');
  const pending = all.filter((o) => o.status === 'pending');
  const errored = all.filter((o) => o.status === 'error');
  const active = paid.filter((o) => o.paidAt && o.paidAt + (o.nights || 0) * DAY_MS > now);
  const revenueBRL = paid.filter((o) => o.region === 'br').reduce((s, o) => s + (Number(o.priceBRL) || 0), 0);
  const revenueUSD = paid.filter((o) => o.region === 'intl').reduce((s, o) => s + (Number(o.priceUSD) || 0), 0);
  return {
    totalOrders: all.length,
    paidOrders: paid.length,
    pendingOrders: pending.length,
    erroredOrders: errored.length,
    activeLicenses: active.length,
    revenueBRL: Math.round(revenueBRL * 100) / 100,
    revenueUSD: Math.round(revenueUSD * 100) / 100,
  };
}

function handleStats(req, res) {
  return send(res, 200, {
    orders: ordersSummary(),
    devices: devices.stats(),
    plans: { total: plans.list().length, active: plans.listActive().length },
  });
}

function handleOrdersList(req, res) {
  const now = Date.now();
  const all = store.list()
    .slice()
    .sort((a, b) => (b.createdAt || 0) - (a.createdAt || 0))
    .map((o) => ({
      id: o.id,
      deviceId: o.deviceId,
      region: o.region,
      planName: o.planName,
      nights: o.nights,
      maxClients: o.maxClients,
      maxChat: o.maxChat,
      priceBRL: o.priceBRL,
      priceUSD: o.priceUSD,
      status: o.status,
      createdAt: o.createdAt,
      paidAt: o.paidAt || null,
      expiresAt: o.paidAt ? o.paidAt + (o.nights || 0) * DAY_MS : null,
      active: !!(o.paidAt && o.paidAt + (o.nights || 0) * DAY_MS > now),
      error: o.error || null,
    }));
  return send(res, 200, all);
}

function handleDevicesList(req, res) {
  const all = devices.list().sort((a, b) => (b.lastSeenAt || 0) - (a.lastSeenAt || 0));
  return send(res, 200, all);
}

function handlePlansList(req, res) {
  return send(res, 200, plans.list());
}

async function handlePlansCreate(req, res, body) {
  let input;
  try { input = JSON.parse(body); } catch (_) { return send(res, 400, { error: 'json inválido' }); }
  try {
    const p = await plans.create(input);
    return send(res, 200, p);
  } catch (e) {
    return send(res, 400, { error: String(e.message || e) });
  }
}

async function handlePlansUpdate(req, res, id, body) {
  let input;
  try { input = JSON.parse(body); } catch (_) { return send(res, 400, { error: 'json inválido' }); }
  try {
    const p = await plans.update(id, input);
    return send(res, 200, p);
  } catch (e) {
    return send(res, 400, { error: String(e.message || e) });
  }
}

async function handlePlansDelete(req, res, id) {
  await plans.remove(id);
  return send(res, 200, { ok: true });
}

function handleConfig(req, res) {
  const mask = (v) => (v ? v.slice(0, 8) + '…' + v.slice(-4) : null);
  return send(res, 200, {
    PUBLIC_BASE_URL: env.PUBLIC_BASE_URL,
    CREATOR_PASSWORD: env.CREATOR_PASSWORD ? 'configurada' : 'FALTANDO',
    PIXGO_API_KEY: env.PIXGO_API_KEY ? mask(env.PIXGO_API_KEY) : 'FALTANDO',
    PIXGO_WEBHOOK_SECRET: env.PIXGO_WEBHOOK_SECRET ? 'configurada' : 'FALTANDO',
    MOONPAY_PUBLISHABLE_KEY: env.MOONPAY_PUBLISHABLE_KEY ? mask(env.MOONPAY_PUBLISHABLE_KEY) : 'FALTANDO',
    MOONPAY_SECRET_KEY: env.MOONPAY_SECRET_KEY ? 'configurada' : 'FALTANDO',
    MOONPAY_WEBHOOK_KEY: env.MOONPAY_WEBHOOK_KEY ? 'configurada' : 'FALTANDO',
    MOONPAY_WALLET_POLYGON: env.MOONPAY_WALLET_POLYGON || 'FALTANDO',
    MOONPAY_CURRENCY_CODE: env.MOONPAY_CURRENCY_CODE,
  });
}

const PAGE = `<!DOCTYPE html>
<html lang="pt-BR">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0">
<title>TunnelNet — Admin</title>
<style>
  :root { color-scheme: dark; }
  * { box-sizing: border-box; }
  body { font-family: -apple-system, Segoe UI, Roboto, sans-serif; background:#0f1115; color:#e6e8ec; margin:0; }
  header { padding:16px 20px; background:#161922; border-bottom:1px solid #262a35; display:flex; align-items:center; gap:12px; }
  header h1 { font-size:18px; margin:0; font-weight:600; }
  nav { display:flex; gap:4px; padding:10px 20px; background:#12141b; border-bottom:1px solid #262a35; flex-wrap:wrap; }
  nav button { background:none; border:none; color:#9aa3b2; padding:8px 14px; border-radius:8px; cursor:pointer; font-size:14px; }
  nav button.active { background:#262a35; color:#fff; }
  main { padding:20px; max-width:1100px; margin:0 auto; }
  .cards { display:grid; grid-template-columns:repeat(auto-fit, minmax(160px,1fr)); gap:12px; margin-bottom:24px; }
  .card { background:#161922; border:1px solid #262a35; border-radius:12px; padding:16px; }
  .card .label { font-size:12px; color:#9aa3b2; margin-bottom:6px; }
  .card .value { font-size:24px; font-weight:700; }
  table { width:100%; border-collapse:collapse; font-size:13px; background:#161922; border-radius:12px; overflow:hidden; }
  th, td { text-align:left; padding:10px 12px; border-bottom:1px solid #262a35; }
  th { color:#9aa3b2; font-weight:600; font-size:12px; text-transform:uppercase; }
  tr:last-child td { border-bottom:none; }
  .pill { display:inline-block; padding:2px 10px; border-radius:999px; font-size:12px; font-weight:600; }
  .pill.ok { background:#163d2a; color:#4ade80; }
  .pill.warn { background:#3d3416; color:#facc15; }
  .pill.err { background:#3d1620; color:#f87171; }
  .pill.muted { background:#262a35; color:#9aa3b2; }
  .section-title { font-size:15px; font-weight:600; margin:0 0 12px; }
  form.inline { display:flex; gap:8px; flex-wrap:wrap; margin-bottom:16px; background:#161922; border:1px solid #262a35; border-radius:12px; padding:14px; }
  form.inline input { background:#0f1115; border:1px solid #262a35; color:#e6e8ec; border-radius:8px; padding:8px 10px; font-size:13px; }
  form.inline input[type=text] { width:120px; }
  form.inline input[type=number] { width:90px; }
  button.btn { background:#3b82f6; color:#fff; border:none; border-radius:8px; padding:8px 14px; font-size:13px; cursor:pointer; font-weight:600; }
  button.btn.danger { background:#ef4444; }
  button.btn.ghost { background:#262a35; }
  .row-actions button { margin-right:6px; }
  .muted-text { color:#9aa3b2; font-size:12px; }
  .hidden { display:none; }
  code { background:#0f1115; padding:2px 6px; border-radius:4px; font-size:12px; }
</style>
</head>
<body>
<header><h1>🛰️ TunnelNet — Admin</h1></header>
<nav>
  <button data-tab="overview" class="active">Visão geral</button>
  <button data-tab="plans">Planos</button>
  <button data-tab="orders">Vendas / Pagamentos</button>
  <button data-tab="devices">Dispositivos</button>
  <button data-tab="config">Configuração das APIs</button>
</nav>
<main>
  <section id="tab-overview"></section>
  <section id="tab-plans" class="hidden"></section>
  <section id="tab-orders" class="hidden"></section>
  <section id="tab-devices" class="hidden"></section>
  <section id="tab-config" class="hidden"></section>
</main>
<script>
async function api(path, opts) {
  const r = await fetch('/admin/api' + path, Object.assign({ credentials: 'same-origin' }, opts || {}));
  if (!r.ok) throw new Error((await r.json().catch(() => ({}))).error || r.statusText);
  return r.json();
}
function fmtDate(ms) { return ms ? new Date(ms).toLocaleString('pt-BR') : '—'; }
function fmtMoney(v, cur) { return v == null ? '—' : (cur === 'USD' ? 'US$ ' : 'R$ ') + Number(v).toFixed(2); }

async function renderOverview() {
  const s = await api('/stats');
  document.getElementById('tab-overview').innerHTML = \`
    <div class="cards">
      <div class="card"><div class="label">Apps instalados</div><div class="value">\${s.devices.totalInstalled}</div></div>
      <div class="card"><div class="label">Testes grátis iniciados</div><div class="value">\${s.devices.trialsStarted}</div></div>
      <div class="card"><div class="label">Testes concluídos</div><div class="value">\${s.devices.trialsEnded}</div></div>
      <div class="card"><div class="label">Em uso agora</div><div class="value">\${s.devices.onlineNow}</div></div>
      <div class="card"><div class="label">Vendas totais</div><div class="value">\${s.orders.totalOrders}</div></div>
      <div class="card"><div class="label">Pagas</div><div class="value">\${s.orders.paidOrders}</div></div>
      <div class="card"><div class="label">Pendentes</div><div class="value">\${s.orders.pendingOrders}</div></div>
      <div class="card"><div class="label">Licenças ativas</div><div class="value">\${s.orders.activeLicenses}</div></div>
      <div class="card"><div class="label">Receita Pix (BRL)</div><div class="value">\${fmtMoney(s.orders.revenueBRL)}</div></div>
      <div class="card"><div class="label">Receita cartão (USD)</div><div class="value">\${fmtMoney(s.orders.revenueUSD, 'USD')}</div></div>
      <div class="card"><div class="label">Planos ativos</div><div class="value">\${s.plans.active} / \${s.plans.total}</div></div>
    </div>\`;
}

async function renderPlans() {
  const list = await api('/plans');
  const rows = list.map(p => \`
    <tr>
      <td>\${p.name}</td>
      <td>\${p.nights} noites</td>
      <td>\${p.maxClients} internet / \${p.maxChat || p.maxClients} chat</td>
      <td>R$ \${p.priceBRL} / US$ \${p.priceUSD}</td>
      <td>\${p.active ? '<span class="pill ok">ativo</span>' : '<span class="pill muted">inativo</span>'}</td>
      <td class="row-actions">
        <button class="btn ghost" onclick="toggleActive('\${p.id}', \${!p.active})">\${p.active ? 'Desativar' : 'Ativar'}</button>
        <button class="btn danger" onclick="deletePlan('\${p.id}')">Excluir</button>
      </td>
    </tr>\`).join('');
  document.getElementById('tab-plans').innerHTML = \`
    <p class="section-title">Planos existentes</p>
    <table><thead><tr><th>Nome</th><th>Duração</th><th>Aparelhos</th><th>Preço</th><th>Status</th><th></th></tr></thead>
    <tbody>\${rows || '<tr><td colspan=6 class="muted-text">Nenhum plano ainda.</td></tr>'}</tbody></table>
    <p class="section-title" style="margin-top:24px">Criar novo plano</p>
    <form class="inline" onsubmit="return createPlan(event)">
      <input type="text" name="name" placeholder="Nome (ex: 10 noites)" required>
      <input type="number" name="nights" placeholder="Noites" min="1" required>
      <input type="number" name="maxClients" placeholder="Aparelhos c/ internet" min="1" required>
      <input type="number" name="maxChat" placeholder="Aparelhos no chat (≥ internet)" min="1">
      <input type="text" name="priceBRL" placeholder="Preço R$" required>
      <input type="text" name="priceUSD" placeholder="Preço US$" required>
      <button class="btn" type="submit">Criar plano</button>
    </form>
    <p class="muted-text" style="margin-top:8px">"Aparelhos c/ internet" é quantos compartilham a internet da Base ao mesmo tempo. "Aparelhos no chat" pode ser maior — o app reveza sozinho quem está usando a internet entre quem está no grupo. Deixe em branco para igualar ao de internet.</p>\`;
}
window.toggleActive = async (id, active) => { await api('/plans/' + id, { method: 'PUT', headers: {'Content-Type':'application/json'}, body: JSON.stringify({ active }) }); renderPlans(); };
window.deletePlan = async (id) => { if (!confirm('Excluir este plano?')) return; await api('/plans/' + id, { method: 'DELETE' }); renderPlans(); };
window.createPlan = (ev) => {
  ev.preventDefault();
  const f = ev.target;
  const body = { name: f.name.value, nights: f.nights.value, maxClients: f.maxClients.value, maxChat: f.maxChat.value || f.maxClients.value, priceBRL: f.priceBRL.value, priceUSD: f.priceUSD.value, active: true };
  api('/plans', { method: 'POST', headers: {'Content-Type':'application/json'}, body: JSON.stringify(body) }).then(() => renderPlans());
  return false;
};

async function renderOrders() {
  const list = await api('/orders');
  const rows = list.map(o => \`
    <tr>
      <td><code>\${o.id.slice(0,10)}</code></td>
      <td>\${o.region === 'br' ? '🇧🇷 Pix' : '🌎 Cartão'}</td>
      <td>\${o.planName || '—'}</td>
      <td>\${o.region === 'br' ? fmtMoney(o.priceBRL) : fmtMoney(o.priceUSD, 'USD')}</td>
      <td>\${o.status === 'paid' ? '<span class="pill ok">pago</span>' : o.status === 'pending' ? '<span class="pill warn">pendente</span>' : '<span class="pill err">erro</span>'}</td>
      <td>\${o.active ? '<span class="pill ok">em uso</span>' : (o.status === 'paid' ? '<span class="pill muted">expirada</span>' : '—')}</td>
      <td>\${fmtDate(o.createdAt)}</td>
    </tr>\`).join('');
  document.getElementById('tab-orders').innerHTML = \`
    <p class="section-title">Vendas e pagamentos</p>
    <table><thead><tr><th>Pedido</th><th>Forma</th><th>Plano</th><th>Valor</th><th>Pagamento</th><th>Licença</th><th>Criado em</th></tr></thead>
    <tbody>\${rows || '<tr><td colspan=7 class="muted-text">Nenhuma venda ainda.</td></tr>'}</tbody></table>\`;
}

async function renderDevices() {
  const list = await api('/devices');
  const rows = list.map(d => \`
    <tr>
      <td><code>\${d.id}</code></td>
      <td>\${d.onlineNow ? '<span class="pill ok">em uso agora</span>' : '<span class="pill muted">offline</span>'}</td>
      <td>\${d.trialStartedAt ? fmtDate(d.trialStartedAt) : '—'}</td>
      <td>\${d.trialEndedAt ? fmtDate(d.trialEndedAt) : '—'}</td>
      <td>\${fmtDate(d.firstSeenAt)}</td>
      <td>\${fmtDate(d.lastSeenAt)}</td>
    </tr>\`).join('');
  document.getElementById('tab-devices').innerHTML = \`
    <p class="section-title">Dispositivos (telemetria)</p>
    <table><thead><tr><th>Device ID</th><th>Status</th><th>Teste iniciado</th><th>Teste terminado</th><th>Instalado em</th><th>Visto por último</th></tr></thead>
    <tbody>\${rows || '<tr><td colspan=6 class="muted-text">Nenhum dispositivo ainda.</td></tr>'}</tbody></table>\`;
}

async function renderConfig() {
  const c = await api('/config');
  const row = (k,v) => \`<tr><td><code>\${k}</code></td><td>\${v === 'FALTANDO' ? '<span class="pill err">faltando</span>' : '<span class="pill ok">' + v + '</span>'}</td></tr>\`;
  document.getElementById('tab-config').innerHTML = \`
    <p class="section-title">Configuração das APIs (somente leitura — edite no painel da hospedagem)</p>
    <table><thead><tr><th>Variável</th><th>Valor</th></tr></thead><tbody>
    \${Object.entries(c).map(([k,v]) => row(k,v)).join('')}
    </tbody></table>\`;
}

const renderers = { overview: renderOverview, plans: renderPlans, orders: renderOrders, devices: renderDevices, config: renderConfig };
document.querySelectorAll('nav button').forEach(btn => {
  btn.addEventListener('click', () => {
    document.querySelectorAll('nav button').forEach(b => b.classList.remove('active'));
    btn.classList.add('active');
    document.querySelectorAll('main section').forEach(s => s.classList.add('hidden'));
    document.getElementById('tab-' + btn.dataset.tab).classList.remove('hidden');
    renderers[btn.dataset.tab]();
  });
});
renderOverview();
</script>
</body>
</html>`;

function handlePage(req, res) {
  res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', 'Content-Length': Buffer.byteLength(PAGE) });
  res.end(PAGE);
}

/** Roteador do /admin*. Retorna true se tratou a requisição, false se a rota não bate. */
async function route(req, res, url, readBody) {
  if (!url.pathname.startsWith('/admin')) return false;
  if (!requireAuth(req, res)) return true;

  if (req.method === 'GET' && url.pathname === '/admin') { handlePage(req, res); return true; }
  if (req.method === 'GET' && url.pathname === '/admin/api/stats') { handleStats(req, res); return true; }
  if (req.method === 'GET' && url.pathname === '/admin/api/orders') { handleOrdersList(req, res); return true; }
  if (req.method === 'GET' && url.pathname === '/admin/api/devices') { handleDevicesList(req, res); return true; }
  if (req.method === 'GET' && url.pathname === '/admin/api/config') { handleConfig(req, res); return true; }
  if (req.method === 'GET' && url.pathname === '/admin/api/plans') { handlePlansList(req, res); return true; }
  if (req.method === 'POST' && url.pathname === '/admin/api/plans') { await handlePlansCreate(req, res, await readBody(req)); return true; }
  const pm = url.pathname.match(/^\/admin\/api\/plans\/([^/]+)$/);
  if (pm && req.method === 'PUT') { await handlePlansUpdate(req, res, pm[1], await readBody(req)); return true; }
  if (pm && req.method === 'DELETE') { await handlePlansDelete(req, res, pm[1]); return true; }

  send(res, 404, { error: 'não encontrado' });
  return true;
}

module.exports = { route };
