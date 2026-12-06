'use strict';
// Telemetria leve de dispositivos: quando um app instala, inicia/termina o teste grátis,
// e um sinal periódico de "em uso agora". Tudo opcional e silencioso do lado do app —
// se não tiver rede, o app simplesmente não avisa, sem afetar o funcionamento dele.

const { makeStore } = require('./store');
const license = require('./license');

const devicesStore = makeStore('devices');

// Considera "em uso agora" quem mandou um sinal nos últimos N minutos.
const ONLINE_WINDOW_MS = 10 * 60 * 1000;

const VALID_EVENTS = new Set(['installed', 'trial_started', 'trial_ended', 'heartbeat']);

function recordEvent({ deviceId, event }) {
  if (!deviceId || !license.decodeDeviceId(deviceId)) throw new Error('deviceId inválido');
  if (!VALID_EVENTS.has(event)) throw new Error('event inválido');

  const now = Date.now();
  const patch = { lastSeenAt: now };
  if (event === 'installed') patch.installedAt = patch.installedAt || now;
  if (event === 'trial_started') patch.trialStartedAt = now;
  if (event === 'trial_ended') patch.trialEndedAt = now;
  if (event === 'heartbeat') patch.lastHeartbeatAt = now;

  return devicesStore.upsert(deviceId, patch, { firstSeenAt: now });
}

function list() {
  const now = Date.now();
  return devicesStore.list().map((d) => ({
    ...d,
    onlineNow: !!d.lastHeartbeatAt && now - d.lastHeartbeatAt < ONLINE_WINDOW_MS,
  }));
}

function stats() {
  const all = list();
  return {
    totalInstalled: all.length,
    trialsStarted: all.filter((d) => d.trialStartedAt).length,
    trialsEnded: all.filter((d) => d.trialEndedAt).length,
    onlineNow: all.filter((d) => d.onlineNow).length,
  };
}

module.exports = { recordEvent, list, stats };
