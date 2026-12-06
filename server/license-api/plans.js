'use strict';
// Planos de licença (dias, quantidade de aparelhos, preço) — editáveis no painel de
// administração. Cada plano tem dois limites de aparelhos:
//  - maxClients: quantos aparelhos podem usar a internet da Base AO MESMO TEMPO
//    (além da própria Base). Ex.: 3 = Base + 3 usando internet juntos.
//  - maxChat: quantos aparelhos no total podem entrar no grupo e usar o chat/mesh
//    (além da Base). Pode ser maior que maxClients: nesse caso, o chat aceita mais
//    gente do que a internet aguenta ao mesmo tempo, e o app reveza sozinho quem
//    está usando a internet (quem desconecta libera a vaga pro próximo do grupo
//    que estiver ativo). Nunca pode ser menor que maxClients.
//
// Na primeira execução, semeia os dois planos padrão. Em instalações que já tinham
// o plano "Padrão" antigo (antes de existirem planos múltiplos), ele é desativado
// mas não apagado — pedidos antigos continuam com os valores que já tinham.

const crypto = require('crypto');
const { makeStore } = require('./store');

const plansStore = makeStore('plans');

function seedDefault(id, name, nights, maxClients, maxChat, priceBRL, priceUSD) {
  plansStore.create({
    id, name, nights, maxClients, maxChat, priceBRL, priceUSD,
    active: true, createdAt: Date.now(),
  });
}

function ensureSeeded() {
  if (!plansStore.get('plano-basico')) {
    seedDefault('plano-basico', 'Básico', 30, 3, 3, '5.00', '1.00');
  }
  if (!plansStore.get('plano-chat-estendido')) {
    seedDefault('plano-chat-estendido', 'Chat Estendido', 30, 3, 20, '10.00', '2.00');
  }
  const old = plansStore.get('plano-padrao');
  if (old && old.active !== false) plansStore.update('plano-padrao', { active: false });
}
ensureSeeded();

function list() {
  return plansStore.list().sort((a, b) => (a.nights || 0) - (b.nights || 0));
}

function listActive() {
  return list().filter((p) => p.active !== false);
}

function get(id) {
  return plansStore.get(id);
}

function clampLimits(maxClientsIn, maxChatIn, fallbackClients, fallbackChat) {
  const maxClients = Math.max(1, parseInt(maxClientsIn, 10) || fallbackClients || 1);
  let maxChat = parseInt(maxChatIn, 10);
  if (!(maxChat > 0)) maxChat = fallbackChat || maxClients;
  if (maxChat < maxClients) maxChat = maxClients; // chat nunca menor que internet
  return { maxClients, maxChat };
}

async function create({ name, nights, maxClients, maxChat, priceBRL, priceUSD, active }) {
  const id = crypto.randomBytes(6).toString('hex');
  const { maxClients: mc, maxChat: ch } = clampLimits(maxClients, maxChat, 1, 1);
  return plansStore.create({
    id,
    name: String(name || 'Plano'),
    nights: Math.max(1, parseInt(nights, 10) || 0),
    maxClients: mc,
    maxChat: ch,
    priceBRL: String(priceBRL || '0'),
    priceUSD: String(priceUSD || '0'),
    active: active !== false,
    createdAt: Date.now(),
  });
}

async function update(id, patch) {
  const existing = plansStore.get(id);
  if (!existing) throw new Error('plano não encontrado: ' + id);
  const clean = {};
  if (patch.name !== undefined) clean.name = String(patch.name);
  if (patch.nights !== undefined) clean.nights = Math.max(1, parseInt(patch.nights, 10) || existing.nights);
  if (patch.maxClients !== undefined || patch.maxChat !== undefined) {
    const { maxClients, maxChat } = clampLimits(
      patch.maxClients !== undefined ? patch.maxClients : existing.maxClients,
      patch.maxChat !== undefined ? patch.maxChat : existing.maxChat,
      existing.maxClients,
      existing.maxChat,
    );
    clean.maxClients = maxClients;
    clean.maxChat = maxChat;
  }
  if (patch.priceBRL !== undefined) clean.priceBRL = String(patch.priceBRL);
  if (patch.priceUSD !== undefined) clean.priceUSD = String(patch.priceUSD);
  if (patch.active !== undefined) clean.active = !!patch.active;
  return plansStore.update(id, clean);
}

async function remove(id) {
  return plansStore.remove(id);
}

module.exports = { list, listActive, get, create, update, remove };
