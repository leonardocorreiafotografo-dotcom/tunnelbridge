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

  // Modo teste DESLIGADO de vez: agora é fixo no código (não lê mais variável de
  // ambiente), pra nenhum valor antigo salvo no painel da hospedagem religar sem querer.
  // Toda compra passa a depender só da PixGo/Onramp Pay de verdade.
  TEST_MODE: false,

  // Senha do criador — a MESMA senha usada no gerador de licença dentro do app.
  // Fica só aqui, como variável de ambiente do servidor; nunca no código.
  CREATOR_PASSWORD: req('CREATOR_PASSWORD'),

  // --- PixGo (Brasil) --- conforme a documentação oficial em pixgo.org/docs/api.
  // O endereço da API é fixo (ver pixgo.js) — não dá mais pra sobrescrever por engano
  // com uma variável de ambiente desatualizada aqui no servidor.
  PIXGO_API_KEY: req('PIXGO_API_KEY'),
  PIXGO_WEBHOOK_SECRET: req('PIXGO_WEBHOOK_SECRET'),

  // --- MoonPay (cartão no exterior, recebido em USDC na rede Polygon) ---
  // Conforme a documentação oficial: dev.moonpay.com. Use as chaves "test" (sandbox)
  // até a conta "Ramps" ser aprovada; depois troque pelas "live" sem mudar código nenhum.
  MOONPAY_PUBLISHABLE_KEY: req('MOONPAY_PUBLISHABLE_KEY'),
  MOONPAY_SECRET_KEY: req('MOONPAY_SECRET_KEY'),
  MOONPAY_WEBHOOK_KEY: req('MOONPAY_WEBHOOK_KEY'),
  MOONPAY_WALLET_POLYGON: req('MOONPAY_WALLET_POLYGON'),
  MOONPAY_CURRENCY_CODE: req('MOONPAY_CURRENCY_CODE', 'usdc_polygon'),

  // Plano único por enquanto: 30 dias, Base+3 (4 aparelhos).
  PLAN_NIGHTS: parseInt(req('PLAN_NIGHTS', '30'), 10),
  PLAN_MAX_CLIENTS: parseInt(req('PLAN_MAX_CLIENTS', '4'), 10),
  PLAN_DEADLINE_DAYS: parseInt(req('PLAN_DEADLINE_DAYS', '30'), 10),
  PRICE_BRL: req('PRICE_BRL', '49.90'),
  PRICE_USD: req('PRICE_USD', '9.90'),
};
