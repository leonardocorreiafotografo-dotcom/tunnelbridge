'use strict';
// Servidor de licenças do TunnelBridge: cria pedidos (Pix no Brasil, cartão/cripto no
// exterior), recebe o aviso de pagamento e já devolve a licença pronta pro app ativar —
// sem revisão manual, na hora. Só módulos nativos do Node (http, crypto, fs): roda em
// qualquer hospedagem Node sem passo de instalação de dependência.

const http = require('http');
const crypto = require('crypto');
const fs = require('fs');
const path = require('path');
const env = require('./env');
const store = require('./store');
const license = require('./license');
const pixgo = require('./providers/pixgo');
const onramp = require('./providers/onramp');
const plans = require('./plans');
const devices = require('./devices');
const admin = require('./admin');

function send(res, status, obj) {
  const body = JSON.stringify(obj);
  res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Content-Length': Buffer.byteLength(body) });
  res.end(body);
}

function sendHtmlFile(res, filename) {
  try {
    const body = fs.readFileSync(path.join(__dirname, 'legal', filename));
    res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', 'Content-Length': Buffer.byteLength(body) });
    res.end(body);
  } catch (e) {
    return send(res, 404, { error: 'não encontrado' });
  }
}

function readBody(req) {
  return new Promise((resolve, reject) => {
    let data = '';
    req.on('data', (c) => { data += c; if (data.length > 1_000_000) req.destroy(); });
    req.on('end', () => resolve(data));
    req.on('error', reject);
  });
}

function newOrderId() {
  return 'o_' + crypto.randomBytes(12).toString('hex');
}

function newSerial() {
  const used = new Set(store.allSerials());
  let s;
  do { s = license.randomSerial(); } while (used.has(s));
  return s;
}

/** Gera e grava a licença de um pedido já confirmado como pago. Idempotente: só gera uma vez. */
async function issueLicense(orderId) {
  const order = store.get(orderId);
  if (!order) throw new Error('pedido não encontrado');
  if (order.status === 'paid' && order.licenseCode) return order; // já emitida: não gera de novo
  if (!env.CREATOR_PASSWORD) throw new Error('CREATOR_PASSWORD não configurada no servidor');
  const code = license.generateCode({
    password: env.CREATOR_PASSWORD,
    serial: newSerial(),
    deviceId: order.deviceId,
    nights: order.nights,
    issuedAtMillis: Date.now(), // a contagem dos dias começa agora, no momento do pagamento
    deadlineDays: env.PLAN_DEADLINE_DAYS,
    maxClients: order.maxClients,
    maxChat: order.maxChat,
  });
  return store.update(orderId, { status: 'paid', licenseCode: code, paidAt: Date.now() });
}

// ---------------------------------------------------------------- rotas

/** Só dígitos; 11 (CPF) ou 14 (CNPJ). Não confere dígito verificador, só o formato. */
function validDoc(doc) {
  const d = String(doc || '').replace(/\D/g, '');
  return d.length === 11 || d.length === 14 ? d : null;
}

async function handleCreateOrder(req, res, body) {
  let input;
  try { input = JSON.parse(body); } catch (_) { return send(res, 400, { error: 'json inválido' }); }
  const { deviceId, region, email, cpfCnpj, planId } = input;
  if (!deviceId || !license.decodeDeviceId(deviceId)) return send(res, 400, { error: 'deviceId inválido' });
  if (region !== 'br' && region !== 'intl') return send(res, 400, { error: 'region deve ser "br" ou "intl"' });
  if (region === 'intl' && !email) return send(res, 400, { error: 'email obrigatório no exterior' });
  const payerDocument = region === 'br' ? validDoc(cpfCnpj) : null;
  if (region === 'br' && !payerDocument) return send(res, 400, { error: 'cpfCnpj obrigatório e deve ter 11 (CPF) ou 14 (CNPJ) dígitos' });

  const chosenPlan = planId ? plans.get(planId) : plans.listActive()[0];
  if (!chosenPlan || chosenPlan.active === false) return send(res, 400, { error: 'plano inválido ou indisponível' });

  const order = {
    id: newOrderId(),
    deviceId,
    region,
    planId: chosenPlan.id,
    planName: chosenPlan.name,
    nights: chosenPlan.nights,
    maxClients: chosenPlan.maxClients,
    maxChat: chosenPlan.maxChat || chosenPlan.maxClients,
    priceBRL: chosenPlan.priceBRL,
    priceUSD: chosenPlan.priceUSD,
    status: 'pending',
    createdAt: Date.now(),
  };
  await store.create(order);

  try {
    if (region === 'br') {
      const charge = await pixgo.createCharge({ orderId: order.id, amountBRL: order.priceBRL, payerDocument });
      await store.update(order.id, { providerChargeId: charge.providerChargeId });
      return send(res, 200, { orderId: order.id, pix: { copyPaste: charge.copyPaste, qrImageUrl: charge.qrImageUrl, receiverName: charge.receiverName } });
    } else {
      const chk = onramp.createCheckout({ orderId: order.id, amountUSD: order.priceUSD, email });
      return send(res, 200, { orderId: order.id, checkoutUrl: chk.checkoutUrl });
    }
  } catch (e) {
    // Em modo teste, a PixGo/Onramp Pay ainda não estão configuradas de verdade — deixa o
    // pedido criado mesmo assim, pra testar com POST /test/pay (sem cobrança real nenhuma).
    if (env.TEST_MODE) {
      return send(res, 200, {
        orderId: order.id,
        testMode: true,
        note: 'PixGo/Onramp Pay ainda não configuradas — chame POST /test/pay com {"orderId":"' + order.id + '"} para simular o pagamento.',
      });
    }
    const detail = e && e.body ? (typeof e.body === 'string' ? e.body : JSON.stringify(e.body)) : null;
    console.error('falha ao criar cobrança', {
      orderId: order.id, region, provider: region === 'br' ? 'pixgo' : 'onramp',
      status: e && e.status, message: e && e.message, body: detail,
    });
    await store.update(order.id, { status: 'error', error: String(e.message || e) + (detail ? ' — ' + detail : '') });
    return send(res, 502, { error: 'falha ao criar cobrança: ' + (e.message || e) + (detail ? ' — ' + detail : '') });
  }
}

function handleOrderStatus(req, res, id) {
  const order = store.get(id);
  if (!order) return send(res, 404, { error: 'pedido não encontrado' });
  return send(res, 200, {
    status: order.status,
    licenseCode: order.status === 'paid' ? order.licenseCode : null,
    pix: order.region === 'br' ? undefined : undefined,
  });
}

async function handlePixgoWebhook(req, res, rawBody) {
  if (!pixgo.verifyWebhook(rawBody, req.headers)) return send(res, 401, { error: 'assinatura inválida' });
  let body;
  try { body = JSON.parse(rawBody); } catch (_) { return send(res, 400, { error: 'json inválido' }); }
  const { externalId, status, amountBRL } = pixgo.parseWebhook(body);
  const order = store.get(externalId);
  if (!order) return send(res, 404, { error: 'pedido não encontrado' });
  if (status !== 'paid' && status !== 'confirmed') return send(res, 200, { ok: true, ignored: status });
  if (Math.abs(Number(amountBRL) - Number(order.priceBRL)) > 0.01) {
    await store.update(order.id, { status: 'error', error: 'valor não confere' });
    return send(res, 400, { error: 'valor não confere' });
  }
  await issueLicense(order.id);
  return send(res, 200, { ok: true });
}

/** Só existe com TEST_MODE=true: marca um pedido como pago na hora, sem precisar de
 * PixGo/Onramp Pay — para o Leonardo testar a compra de ponta a ponta sozinho, como
 * "criador". Gera uma licença REAL e válida (assinada com a CREATOR_PASSWORD de verdade). */
async function handleTestPay(req, res, rawBody) {
  let body;
  try { body = JSON.parse(rawBody || '{}'); } catch (_) { return send(res, 400, { error: 'json inválido' }); }
  const { orderId } = body;
  const order = orderId && store.get(orderId);
  if (!order) return send(res, 404, { error: 'pedido não encontrado' });
  try {
    const updated = await issueLicense(order.id);
    return send(res, 200, { ok: true, status: updated.status, licenseCode: updated.licenseCode });
  } catch (e) {
    return send(res, 500, { error: String(e.message || e) });
  }
}

async function handleOnrampWebhook(req, res, rawBody) {
  if (!onramp.verifyWebhook(rawBody, req.headers)) return send(res, 401, { error: 'assinatura inválida' });
  let body;
  try { body = JSON.parse(rawBody); } catch (_) { return send(res, 400, { error: 'json inválido' }); }
  const { controlToken, status, amountUSD } = onramp.parseWebhook(body);
  const order = store.get(controlToken); // controlToken é o nosso próprio orderId (externalTransactionId)
  if (!order) return send(res, 404, { error: 'pedido não encontrado' });
  if (status !== 'completed') return send(res, 200, { ok: true, ignored: status });
  if (Math.abs(Number(amountUSD) - Number(order.priceUSD)) > 0.01) {
    await store.update(order.id, { status: 'error', error: 'valor não confere' });
    return send(res, 400, { error: 'valor não confere' });
  }
  await issueLicense(order.id);
  return send(res, 200, { ok: true });
}

function handlePlansPublic(req, res) {
  const list = plans.listActive().map((p) => ({
    id: p.id, name: p.name, nights: p.nights, maxClients: p.maxClients, maxChat: p.maxChat || p.maxClients,
    priceBRL: p.priceBRL, priceUSD: p.priceUSD,
  }));
  return send(res, 200, list);
}

async function handleTelemetry(req, res, rawBody) {
  let body;
  try { body = JSON.parse(rawBody); } catch (_) { return send(res, 400, { error: 'json inválido' }); }
  try {
    await devices.recordEvent({ deviceId: body.deviceId, event: body.event });
    return send(res, 200, { ok: true });
  } catch (e) {
    return send(res, 400, { error: String(e.message || e) });
  }
}

const server = http.createServer(async (req, res) => {
  try {
    const url = new URL(req.url, 'http://x');
    if (req.method === 'GET' && url.pathname === '/health') return send(res, 200, { ok: true });
    if (req.method === 'GET' && url.pathname === '/privacy') return sendHtmlFile(res, 'privacy.html');
    if (req.method === 'GET' && url.pathname === '/terms') return sendHtmlFile(res, 'terms.html');
    if (req.method === 'GET' && url.pathname === '/plans') return handlePlansPublic(req, res);
    if (req.method === 'POST' && url.pathname === '/telemetry') return await handleTelemetry(req, res, await readBody(req));

    if (await admin.route(req, res, url, readBody)) return;

    if (req.method === 'POST' && url.pathname === '/orders') {
      const body = await readBody(req);
      return await handleCreateOrder(req, res, body);
    }
    const m = url.pathname.match(/^\/orders\/([^/]+)$/);
    if (req.method === 'GET' && m) return handleOrderStatus(req, res, m[1]);

    if (req.method === 'POST' && url.pathname === '/webhooks/pixgo') {
      const raw = await readBody(req);
      return await handlePixgoWebhook(req, res, raw);
    }
    if (req.method === 'POST' && url.pathname === '/webhooks/onramp') {
      const raw = await readBody(req);
      return await handleOnrampWebhook(req, res, raw);
    }
    if (req.method === 'POST' && url.pathname === '/test/pay' && env.TEST_MODE) {
      const raw = await readBody(req);
      return await handleTestPay(req, res, raw);
    }
    return send(res, 404, { error: 'não encontrado' });
  } catch (e) {
    console.error(e);
    return send(res, 500, { error: String((e && e.message) || e) });
  }
});

server.listen(env.PORT, () => console.log(`licença-api ouvindo na porta ${env.PORT}`));

module.exports = server;
