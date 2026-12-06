'use strict';
// Integração com a PixGo (Brasil): cria a cobrança Pix e confere o aviso de pagamento.
//
// *** AJUSTAR ***: o endpoint exato, os nomes de campo do corpo/resposta e o jeito de
// assinar o webhook aqui embaixo são os melhores que dá para montar a partir da descrição
// ("valor em reais + id do pedido + carteira Liquid -> copia-e-cola + QR Code, cai em
// DePix"). Assim que tiver a documentação real (ou um exemplo de chamada) da PixGo, é só
// me mandar que eu ajusto exatamente os nomes — o resto do servidor não muda em nada.

const crypto = require('crypto');
const { requestJson } = require('../http');
const env = require('../env');

/**
 * Cria a cobrança Pix para um pedido. Devolve o copia-e-cola e o QR Code (base64 ou URL).
 * [payerDocument] = CPF (11 dígitos) ou CNPJ (14 dígitos) de QUEM VAI PAGAR — a PixGo exige
 * esse dado do pagador pra gerar o QR Code/copia-e-cola (o recebedor já está configurado
 * direto na conta PixGo, não precisa mandar aqui).
 */
async function createCharge({ orderId, amountBRL, payerDocument }) {
  if (!payerDocument) {
    throw new Error('CPF/CNPJ do pagador é obrigatório pra gerar a cobrança Pix');
  }
  const res = await requestJson(`${env.PIXGO_API_BASE}/v1/charges`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${env.PIXGO_API_KEY}` },
    body: {
      amount: amountBRL,
      external_id: orderId,
      wallet_address: env.PIXGO_WALLET_LIQUID, // carteira Liquid que recebe em DePix
      payer_document: payerDocument, // AJUSTAR: nome real do campo (CPF/CNPJ de quem paga)
    },
  });
  // AJUSTAR: nomes reais dos campos da resposta da PixGo.
  return {
    copyPaste: res.pix_copia_e_cola || res.copy_paste || res.qr_code || null,
    qrImageBase64: res.qr_code_base64 || res.qr_image || null,
    providerChargeId: res.id || res.charge_id || null,
  };
}

/**
 * Confere a assinatura do webhook. AJUSTAR: nome real do cabeçalho de assinatura da
 * PixGo (aqui assumido HMAC-SHA256 em "X-PixGo-Signature", esquema comum neste tipo de API).
 */
function verifyWebhook(rawBody, headers) {
  if (!env.PIXGO_WEBHOOK_SECRET) return false; // sem segredo configurado: nunca aceitar em produção
  const sig = headers['x-pixgo-signature'];
  if (!sig) return false;
  const expected = crypto.createHmac('sha256', env.PIXGO_WEBHOOK_SECRET).update(rawBody).digest('hex');
  try { return crypto.timingSafeEqual(Buffer.from(sig), Buffer.from(expected)); } catch (_) { return false; }
}

/** Extrai do corpo do webhook (já convertido em objeto) os dados que importam. */
function parseWebhook(body) {
  // AJUSTAR: nomes reais dos campos que a PixGo manda no aviso de pagamento confirmado.
  return {
    externalId: body.external_id || body.externalId,
    status: body.status, // esperado algo como "paid" / "confirmed"
    amountBRL: body.amount,
  };
}

module.exports = { createCharge, verifyWebhook, parseWebhook };
