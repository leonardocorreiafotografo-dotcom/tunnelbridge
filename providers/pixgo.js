'use strict';
// Integração com a PixGo (Brasil): cria a cobrança Pix e confere o aviso de pagamento.
// Conforme a documentação oficial (pixgo.org/docs/api, atualizada em 01/12/2026).
//
// A conta que recebe já está configurada direto na PixGo (carteira Liquid validada) —
// não precisa mandar carteira nem CPF/CNPJ de recebedor aqui. O campo "receiver_cpf" da
// API, apesar do nome, é o CPF/CNPJ de QUEM VAI PAGAR: é obrigatório desde 25/06/2026 e
// trava o QR Code para só esse documento poder pagar (pagamento de terceiro é recusado
// e estornado em até 48h). Por isso no nosso código chamamos esse dado de payerDocument.

const crypto = require('crypto');
const { requestJson } = require('../http');
const env = require('../env');

// Endereço fixo da API, conforme a documentação oficial (pixgo.org/docs/api). Não vem
// mais de variável de ambiente — assim um valor antigo/errado salvo no painel da
// hospedagem nunca mais pode sobrescrever o endereço certo por engano.
const API_BASE = 'https://pixgo.org/api/v1';

/**
 * Cria a cobrança Pix para um pedido. Devolve o copia-e-cola (qr_code) e a URL da imagem
 * do QR Code hospedada pela PixGo. [payerDocument] = CPF (11 dígitos) ou CNPJ (14 dígitos)
 * de quem vai pagar — obrigatório pela PixGo.
 */
async function createCharge({ orderId, amountBRL, payerDocument }) {
  if (!payerDocument) {
    throw new Error('CPF/CNPJ do pagador é obrigatório pra gerar a cobrança Pix');
  }
  const res = await requestJson(`${API_BASE}/payment/create`, {
    method: 'POST',
    headers: { 'X-API-Key': env.PIXGO_API_KEY },
    body: {
      amount: Number(amountBRL),
      description: 'TunnelNet — licença',
      receiver_cpf: payerDocument, // nome do campo na API da PixGo; é o CPF/CNPJ de quem paga
      external_id: orderId,
      webhook_url: env.PUBLIC_BASE_URL ? `${env.PUBLIC_BASE_URL}/webhooks/pixgo` : undefined,
    },
  });
  const data = res && res.data ? res.data : res;
  // O nome que aparece pro pagador quando ele cola/escaneia o código no banco é o nome
  // cadastrado na conta PixGo (não é algo que a gente define por transação). A PixGo
  // pode devolver esse nome em campos diferentes conforme a versão da API — tentamos
  // os nomes mais prováveis e, se nenhum vier, simplesmente não mostramos nada no app.
  const receiverName =
    data.receiver_name || data.recipient_name || data.merchant_name ||
    data.beneficiary_name || data.payee_name || (data.receiver && data.receiver.name) || null;
  return {
    copyPaste: data.qr_code || null,
    qrImageUrl: data.qr_image_url || null,
    providerChargeId: data.payment_id || null,
    expiresAt: data.expires_at || null,
    receiverName,
  };
}

/** Consulta o status atual de um pagamento diretamente na PixGo (GET .../status). */
async function fetchStatus(providerChargeId) {
  const res = await requestJson(`${API_BASE}/payment/${encodeURIComponent(providerChargeId)}/status`, {
    method: 'GET',
    headers: { 'X-API-Key': env.PIXGO_API_KEY },
  });
  const data = res && res.data ? res.data : res;
  return data.status || null; // "pending" | "completed" | "expired" | "cancelled"
}

/**
 * Confere a assinatura do webhook: HMAC-SHA256 de "timestamp.corpoBruto", comparado de
 * forma timing-safe com o header X-Webhook-Signature (ver seção Webhooks da doc).
 */
function verifyWebhook(rawBody, headers) {
  if (!env.PIXGO_WEBHOOK_SECRET) return false; // sem segredo configurado: nunca aceitar em produção
  const timestamp = headers['x-webhook-timestamp'];
  const signature = headers['x-webhook-signature'];
  if (!timestamp || !signature) return false;
  // Proteção contra replay attack (5 min), como recomendado na documentação.
  if (Math.abs(Date.now() / 1000 - parseInt(timestamp, 10)) > 300) return false;
  const expected = crypto
    .createHmac('sha256', env.PIXGO_WEBHOOK_SECRET)
    .update(`${timestamp}.${rawBody}`)
    .digest('hex');
  try {
    return crypto.timingSafeEqual(Buffer.from(expected, 'hex'), Buffer.from(signature, 'hex'));
  } catch (_) {
    return false;
  }
}

/** Extrai do corpo do webhook (já convertido em objeto) os dados que importam.
 * Eventos: payment.completed | payment.expired | payment.refunded. */
function parseWebhook(body) {
  const d = (body && body.data) || {};
  let status = d.status; // "completed" | "expired" | "cancelled" | "refunded"
  // Normaliza pro que o resto do servidor espera ("paid"/"confirmed" = pago).
  if (status === 'completed') status = 'paid';
  return {
    externalId: d.external_id,
    status,
    amountBRL: d.amounts && typeof d.amounts.gross === 'number' ? d.amounts.gross : d.amount,
  };
}

module.exports = { createCharge, fetchStatus, verifyWebhook, parseWebhook };
