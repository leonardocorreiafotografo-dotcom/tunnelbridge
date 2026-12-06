'use strict';
// Guarda coleções (pedidos, planos, dispositivos) em arquivos JSON simples (sem banco
// de dados, sem dependência nenhuma) — o volume esperado (poucas vendas por dia) não
// justifica mais que isso, e um arquivo roda em qualquer hospedagem Node sem passo de
// instalação extra.

const fs = require('fs');
const path = require('path');

const DATA_DIR = path.join(__dirname, 'data');

function ensureDir() {
  if (!fs.existsSync(DATA_DIR)) fs.mkdirSync(DATA_DIR, { recursive: true });
}

/** Cria um store de uma coleção, guardado em data/<name>.json, indexado por id. */
function makeStore(name) {
  const FILE = path.join(DATA_DIR, `${name}.json`);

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

  function list() {
    return Object.values(readAll());
  }

  function create(item) {
    return withLock(() => {
      const all = readAll();
      all[item.id] = item;
      writeAll(all);
      return item;
    });
  }

  function update(id, patch) {
    return withLock(() => {
      const all = readAll();
      if (!all[id]) throw new Error(`${name}: item não encontrado: ${id}`);
      all[id] = { ...all[id], ...patch };
      writeAll(all);
      return all[id];
    });
  }

  /** Cria se não existir, ou aplica patch se já existir — útil pra telemetria (upsert por deviceId). */
  function upsert(id, patch, createDefaults) {
    return withLock(() => {
      const all = readAll();
      all[id] = all[id] ? { ...all[id], ...patch } : { id, ...createDefaults, ...patch };
      writeAll(all);
      return all[id];
    });
  }

  function remove(id) {
    return withLock(() => {
      const all = readAll();
      delete all[id];
      writeAll(all);
      return true;
    });
  }

  function findBy(field, value) {
    return Object.values(readAll()).find((o) => o[field] === value) || null;
  }

  return { get, list, create, update, upsert, remove, findBy };
}

// ------------------------------------------------------------- store de pedidos (original)

const ordersStore = makeStore('orders');

function allSerials() {
  return ordersStore.list().map((o) => o.serial).filter((s) => typeof s === 'number');
}

module.exports = {
  get: ordersStore.get,
  create: ordersStore.create,
  update: ordersStore.update,
  findByProviderField: ordersStore.findBy,
  list: ordersStore.list,
  allSerials,
  makeStore,
};
