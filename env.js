'use strict';
// Lê as variáveis de ambiente (configuradas no painel da Hostinger, nunca no repositório).

function req(name, fallback) {
  const v = process.env[name];
  if (v === undefined || v === '') {
    if (fallback !== undefined) return fallback;
    return '';
  }
  return v;
}

module.exports = {
  PORT: parseInt(req('PORT', '3000'), 10),
  PUBLIC_BASE_URL: req('PUBLIC_BASE_URL', 'http://localhost:3000'),

  // Modo teste: liga a rota /test/pay, que marca um pedido como pago na hora (sem precisar
  // de PixGo/Onramp Pay configurados) — só pra testar o fluxo de compra de ponta a ponta.
  // NUNCA deixar "true" depois que o app for vendido de verdade.
  TEST_MODE: req('TEST_MODE', 'false') === 'true',

  // Senha do criador — a MESMA senha usada no gerador de licença dentro do app.
  // Fica só aqui, como variável de ambiente do servidor; nunca no código.
  CREATOR_PASSWORD: req('CREATOR_PASSWORD'),

  // --- PixGo (Brasil) --- AJUSTAR conforme a documentação real da PixGo.
  PIXGO_API_BASE: req('PIXGO_API_BASE', 'https://api.pixgo.com.br'),
  PIXGO_API_KEY: req('PIXGO_API_KEY'),
  PIXGO_WALLET_LIQUID: req('PIXGO_WALLET_LIQUID'),
  PIXGO_WEBHOOK_SECRET: req('PIXGO_WEBHOOK_SECRET'),
  // CPF (pessoa física) ou CNPJ (pessoa jurídica) da conta que RECEBE o Pix — a PixGo exige
  // esse dado pra gerar o QR Code/copia-e-cola de cobrança. Só dígitos.
  PIXGO_RECEIVER_DOCUMENT: req('PIXGO_RECEIVER_DOCUMENT'),

  // --- Onramp Pay + MoonPay (exterior) --- AJUSTAR conforme a documentação real.
  ONRAMP_API_BASE: req('ONRAMP_API_BASE', 'https://api.onramppay.com'),
  ONRAMP_API_KEY: req('ONRAMP_API_KEY'),
  ONRAMP_WALLET_POLYGON: req('ONRAMP_WALLET_POLYGON'),
  ONRAMP_WEBHOOK_SECRET: req('ONRAMP_WEBHOOK_SECRET'),
  ONRAMP_CHECKOUT_BASE: req('ONRAMP_CHECKOUT_BASE', 'https://checkout.onramppay.com'),

  // Plano único por enquanto: 30 dias, Base+3 (4 aparelhos).
  PLAN_NIGHTS: parseInt(req('PLAN_NIGHTS', '30'), 10),
  PLAN_MAX_CLIENTS: parseInt(req('PLAN_MAX_CLIENTS', '4'), 10),
  PLAN_DEADLINE_DAYS: parseInt(req('PLAN_DEADLINE_DAYS', '30'), 10),
  PRICE_BRL: req('PRICE_BRL', '49.90'),
  PRICE_USD: req('PRICE_USD', '9.90'),
};
