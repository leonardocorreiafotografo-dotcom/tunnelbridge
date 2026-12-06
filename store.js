'use strict';
// Guarda os pedidos num arquivo JSON simples (sem banco de dados, sem dependência
// nenhuma) — o volume esperado (poucas vendas por dia) não justifica mais que isso,
// e um arquivo roda em qualquer hospedagem Node sem passo de instalação extra.

const fs = require('fs');
const path = require('path');

const FILE = path.join(__dirname, 'data', 'orders.json');

function ensureDir() {
  const dir = path.dirname(FILE);
  if (!fs.existsSync(dir)) fs.mkdirSync(dir, { recursive: true });
}

function readAll() {
  ensureDir();
  if (!fs.existsSync(FILE)) return {};
  try { return JSON.parse(fs.readFileSync(FILE, 'utf8')); } catch (_) { return {}; }
}

function writeAll(obj) {
  ensureDir();
  const tmp = FILE + '.tmp';
  fs.writeFileSync(tmp, JSON.stringify(obj, null, 2));
  fs.renameSync(tmp, FILE);
}

// Fila simples para nunca ter duas escritas ao mesmo tempo pisando uma na outra.
let queue = Promise.resolve();
function withLock(fn) {
  const run = queue.then(fn, fn);
  queue = run.catch(() => {});
  return run;
}

function get(id) {
  return readAll()[id] || null;
}

function create(order) {
  return withLock(() => {
    const all = readAll();
    all[order.id] = order;
    writeAll(all);
    return order;
  });
}

function update(id, patch) {
  return withLock(() => {
    const all = readAll();
    if (!all[id]) throw new Error('pedido não encontrado: ' + id);
    all[id] = { ...all[id], ...patch };
    writeAll(all);
    return all[id];
  });
}

/** Acha um pedido "pending" pelo id guardado em algum campo do provedor (ex.: tempAddress/controlToken). */
function findByProviderField(field, value) {
  const all = readAll();
  return Object.values(all).find((o) => o[field] === value) || null;
}

function allSerials() {
  const all = readAll();
  return Object.values(all).map((o) => o.serial).filter((s) => typeof s === 'number');
}

module.exports = { get, create, update, findByProviderField, allSerials };
