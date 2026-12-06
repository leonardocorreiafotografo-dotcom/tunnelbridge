'use strict';
// Planos de licença (dias, quantidade de aparelhos, preço) — editáveis no painel de
// administração. Na primeira execução, semeia um plano "Padrão" a partir dos valores
// que já existiam fixos em env.js, pra não quebrar quem já estava usando.

const crypto = require('crypto');
const env = require('./env');
const { makeStore } = require('./store');

const plansStore = makeStore('plans');

function ensureSeeded() {
  if (plansStore.list().length > 0) return;
  const id = 'plano-padrao';
  plansStore.create({
    id,
    name: 'Padrão',
    nights: env.PLAN_NIGHTS,
    maxClients: env.PLAN_MAX_CLIENTS,
    priceBRL: env.PRICE_BRL,
    priceUSD: env.PRICE_USD,
    active: true,
    createdAt: Date.now(),
  });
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

async function create({ name, nights, maxClients, priceBRL, priceUSD, active }) {
  const id = crypto.randomBytes(6).toString('hex');
  return plansStore.create({
    id,
    name: String(name || 'Plano'),
    nights: Math.max(1, parseInt(nights, 10) || 0),
    maxClients: Math.max(1, parseInt(maxClients, 10) || 0),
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
  if (patch.maxClients !== undefined) clean.maxClients = Math.max(1, parseInt(patch.maxClients, 10) || existing.maxClients);
  if (patch.priceBRL !== undefined) clean.priceBRL = String(patch.priceBRL);
  if (patch.priceUSD !== undefined) clean.priceUSD = String(patch.priceUSD);
  if (patch.active !== undefined) clean.active = !!patch.active;
  return plansStore.update(id, clean);
}

async function remove(id) {
  return plansStore.remove(id);
}

module.exports = { list, listActive, get, create, update, remove };
