'use strict';
// Integração real com a MoonPay (pagamento com cartão no exterior, recebido como
// USDC na rede Polygon): monta o link assinado do "Buy Widget" pro cliente pagar, e
// confere o webhook que avisa quando o pagamento é concluído.
//
// Documentação oficial usada:
//   - Assinatura da URL do widget: https://dev.moonpay.com/widget/on-ramp/customization/url-signing
//   - Verificação do webhook:      https://dev.moonpay.com/api-reference/widget/webhooks/signature

const crypto = require('crypto');
const env = require('../env');

/** Monta e assina o link do Buy Widget da MoonPay pro cliente pagar com cartão. */
function createCheckout({ orderId, amountUSD, email }) {
  const isLive = env.MOONPAY_PUBLISHABLE_KEY.startsWith('pk_live_');
  const base = isLive ? 'https://buy.moonpay.com' : 'https://buy-sandbox.moonpay.com';

  const params = new URLSearchParams({
    apiKey: env.MOONPAY_PUBLISHABLE_KEY,
    currencyCode: env.MOONPAY_CURRENCY_CODE,
    baseCurrencyCode: 'usd',
    baseCurrencyAmount: String(amountUSD),
    walletAddress: env.MOONPAY_WALLET_POLYGON,
    externalTransactionId: orderId,
    email: email || '',
  });

  const url = new URL(`${base}/?${params.toString()}`);
  const signature = crypto
    .createHmac('sha256', env.MOONPAY_SECRET_KEY)
    .update(url.search)
    .digest('base64');
  url.searchParams.append('signature', signature);

  return { checkoutUrl: url.toString() };
}

/**
 * Confere a assinatura do webhook (cabeçalho Moonpay-Signature-V2: t=<unix>,s=<hex>).
 * O hash é feito sobre "<timestamp>.<corpo cru>", com a Webhook key da MoonPay.
 */
function verifyWebhook(rawBody, headers) {
  if (!env.MOONPAY_WEBHOOK_KEY) return false;
  const header = headers['moonpay-signature-v2'];
  if (!header) return false;
  const parts = Object.fromEntries(
    header.split(',').map((p) => { const i = p.indexOf('='); return [p.slice(0, i), p.slice(i + 1)]; })
  );
  const timestamp = parts.t;
  const signature = parts.s;
  if (!timestamp || !signature) return false;
  const expected = crypto
    .createHmac('sha256', env.MOONPAY_WEBHOOK_KEY)
    .update(`${timestamp}.${rawBody}`)
    .digest('hex');
  try { return crypto.timingSafeEqual(Buffer.from(signature, 'hex'), Buffer.from(expected, 'hex')); } catch (_) { return false; }
}

/** Extrai do corpo do webhook (evento transaction_updated) os dados que importam. */
function parseWebhook(body) {
  const data = body.data || body;
  return {
    controlToken: data.externalTransactionId, // é o nosso orderId, passado na criação do link
    status: data.status, // waitingPayment | pending | waitingAuthorization | completed | failed
    amountUSD: data.baseCurrencyAmount,
  };
}

module.exports = { createCheckout, verifyWebhook, parseWebhook };
