'use strict';
// Integração com a Onramp Pay + MoonPay (exterior): cria o endereço temporário e monta
// o link de checkout pro cliente pagar com cartão e cair em USDC/USDT na carteira Polygon.
//
// *** AJUSTAR ***: igual ao pixgo.js — os nomes de campo exatos dependem da documentação
// real da Onramp Pay, que ainda não temos. A forma geral (criar carteira -> endereço
// temporário + token -> montar link de checkout com valor/e-mail/provedor) já está pronta.

const crypto = require('crypto');
const { requestJson } = require('../http');
const env = require('../env');

/** Cria o endereço temporário e devolve o link de checkout (MoonPay) pro cliente pagar. */
async function createCheckout({ orderId, amountUSD, email }) {
  const webhookUrl = `${env.PUBLIC_BASE_URL}/webhooks/onramp`;
  const w = await requestJson(`${env.ONRAMP_API_BASE}/v1/wallets`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${env.ONRAMP_API_KEY}` },
    body: {
      destination_wallet: env.ONRAMP_WALLET_POLYGON,
      network: 'polygon',
      webhook_url: webhookUrl,
      external_id: orderId,
    },
  });
  // AJUSTAR: nomes reais de "endereço temporário" e "token de controle" na resposta.
  const tempAddress = w.address || w.temp_address;
  const controlToken = w.token || w.control_token;
  if (!tempAddress || !controlToken) throw new Error('Onramp Pay: resposta sem endereço/token');

  const checkoutUrl =
    `${env.ONRAMP_CHECKOUT_BASE}?address=${encodeURIComponent(tempAddress)}` +
    `&amount=${encodeURIComponent(amountUSD)}&currency=usd` +
    `&email=${encodeURIComponent(email)}&provider=moonpay` +
    `&token=${encodeURIComponent(controlToken)}`;

  return { checkoutUrl, tempAddress, controlToken };
}

/** Confere a assinatura do webhook. AJUSTAR: nome real do cabeçalho/esquema da Onramp Pay. */
function verifyWebhook(rawBody, headers) {
  if (!env.ONRAMP_WEBHOOK_SECRET) return false;
  const sig = headers['x-onramp-signature'];
  if (!sig) return false;
  const expected = crypto.createHmac('sha256', env.ONRAMP_WEBHOOK_SECRET).update(rawBody).digest('hex');
  try { return crypto.timingSafeEqual(Buffer.from(sig), Buffer.from(expected)); } catch (_) { return false; }
}

/** Extrai do corpo do webhook os dados que importam, usando o token de controle para achar o pedido. */
function parseWebhook(body) {
  // AJUSTAR: nomes reais dos campos que a Onramp Pay manda no aviso de crédito recebido.
  return {
    controlToken: body.token || body.control_token,
    status: body.status, // esperado algo como "completed" / "credited"
    amountUSD: body.amount,
  };
}

module.exports = { createCheckout, verifyWebhook, parseWebhook };
