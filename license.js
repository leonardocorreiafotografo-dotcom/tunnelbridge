'use strict';
// Porta em Node.js, sem nenhuma dependência externa, do mesmo esquema de
// `app/src/main/java/com/tunnelbridge/license/LicenseCore.java` do app Android.
// Gera códigos TBL2... no formato EXATO que o app já sabe conferir (ECDSA P-256).
// Nada de criptografia nova: é a mesma chave, o mesmo payload de 16 bytes, a mesma assinatura.

const crypto = require('crypto');

// Par de chaves regenerado em 06/12/2026: ninguém tinha mais a senha que abria o anterior
// (o valor enviado antes foi conferido e não funcionava nem no gerador do app). A partir
// daqui, a senha certa é a que está configurada agora como CREATOR_PASSWORD no servidor —
// a MESMA precisa estar na tela "Opções avançadas → Gerador" do app.
const PUBLIC_KEY_B64 = 'MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEUJxyhNIlh/n9GlFKeRfg2/Ixw7RI8x4n5ir0C+/+tenFBrGvajMJV8dwSp5oAv9oSvd7LO0WaeFaC9h5S6PaAw==';
const ENCRYPTED_PRIVATE_KEY_B64 = 'UTBUzfXpPPPaq/wUO5ZYaaSijY6VGX7ut8WFEX9MP9F1FUTORMLNFmavLR1Ukli2ADNHrAh/3XW9UqVVI4qOVOv1ecF5bW7eO+X4Qll/LCXosIARsmU0SjOaFUzRqLKU8r3qwS3LHlzcjhUh9Z7oH/LbCpL0H1/4j7QNAaWtP/gT5N8HzRHxOOB3B4uAvltWKhYPlM6waroEsdX4+2C7PsHwmqC6ZoBS/ODIoB00nbS9PlnOFGg=';
const KDF_ITERATIONS = 120000;
const EPOCH_MS = 1767225600000; // 2026-01-01 00:00 UTC — igual ao app
const DAY_MS = 86400000;
const PREFIX = 'TBL2';
// v2 (16 bytes): sem limite de chat separado (chat = mesma vaga da internet).
// v3 (17 bytes): acrescenta o byte do limite de chat (aparelhos no grupo/mesh,
// que pode ser maior que quantos usam internet ao mesmo tempo). O app sabe ler
// os dois formatos; a partir de agora o servidor só EMITE no formato v3.
const PAYLOAD_LEN_V2 = 16;
const PAYLOAD_LEN_V3 = 17;
const B32 = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567';

function base32(buf) {
  let out = '', bits = 0, acc = 0;
  for (const byte of buf) {
    acc = (acc << 8) | byte; bits += 8;
    while (bits >= 5) { out += B32[(acc >>> (bits - 5)) & 31]; bits -= 5; }
  }
  if (bits > 0) out += B32[(acc << (5 - bits)) & 31];
  return out;
}

function base32Decode(s) {
  const bytes = [];
  let acc = 0, bits = 0;
  for (const ch of s) {
    let v = B32.indexOf(ch);
    if (v < 0) {
      if (ch === '0') v = B32.indexOf('O');
      else if (ch === '1') v = B32.indexOf('I');
      else if (ch === '8') v = B32.indexOf('B');
      else return null;
    }
    acc = (acc << 5) | v; bits += 5;
    if (bits >= 8) { bytes.push((acc >>> (bits - 8)) & 0xff); bits -= 8; }
  }
  return Buffer.from(bytes);
}

/** Mesmo formato de 10 caracteres mostrado no app (ex.: "ABCDE-FGHIJ"). */
function decodeDeviceId(id) {
  const n = String(id).toUpperCase().replace(/[^A-Z0-9]/g, '');
  if (n.length !== 10) return null;
  const b = base32Decode(n);
  return b && b.length >= 6 ? b.subarray(0, 6) : null;
}

let cachedKey = null;

/** Abre a chave privada do criador com a senha (igual à usada no gerador do app). */
function unlock(password) {
  if (cachedKey) return cachedKey;
  const blob = Buffer.from(ENCRYPTED_PRIVATE_KEY_B64, 'base64');
  const salt = blob.subarray(0, 16);
  const iv = blob.subarray(16, 28);
  const rest = blob.subarray(28);
  const tag = rest.subarray(rest.length - 16);
  const ct = rest.subarray(0, rest.length - 16);
  // Nota: só é igual byte-a-byte à derivação do Java se a senha for só ASCII
  // (é o caso aqui: senha digitada e normalizada com .toUpperCase()/.trim()).
  const k = crypto.pbkdf2Sync(Buffer.from(password.trim().toUpperCase(), 'utf8'), salt, KDF_ITERATIONS, 32, 'sha256');
  const decipher = crypto.createDecipheriv('aes-256-gcm', k, iv);
  decipher.setAuthTag(tag);
  const pkcs8 = Buffer.concat([decipher.update(ct), decipher.final()]);
  cachedKey = crypto.createPrivateKey({ key: pkcs8, format: 'der', type: 'pkcs8' });
  return cachedKey;
}

/** Gera um código TBL2... pronto para o app ativar — formato v3, com limite de chat. */
function generateCode({ password, serial, deviceId, nights, issuedAtMillis, deadlineDays, maxClients, maxChat }) {
  const key = unlock(password);
  const dev = decodeDeviceId(deviceId);
  if (!dev) throw new Error('ID do aparelho inválido');
  if (!(nights >= 1 && nights <= 255)) throw new Error('noites inválidas');
  if (!(deadlineDays >= 0 && deadlineDays <= 255)) throw new Error('prazo inválido');
  if (!(maxClients >= 1 && maxClients <= 255)) throw new Error('limite de aparelhos inválido');
  let chat = maxChat > 0 ? maxChat : maxClients;
  if (chat < maxClients) chat = maxClients;
  if (chat > 255) chat = 255;
  const issueDay = Math.max(0, Math.floor((issuedAtMillis - EPOCH_MS) / DAY_MS));
  const p = Buffer.alloc(PAYLOAD_LEN_V3);
  p[0] = 3;
  p.writeInt32BE(serial | 0, 1);
  dev.copy(p, 5);
  p[11] = nights & 0xff;
  p.writeUInt16BE(issueDay & 0xffff, 12);
  p[14] = deadlineDays & 0xff;
  p[15] = maxClients & 0xff;
  p[16] = chat & 0xff;
  const sig = crypto.sign('sha256', p, { key, dsaEncoding: 'ieee-p1363' }); // 64 bytes r||s, igual ao app
  return PREFIX + base32(Buffer.concat([p, sig]));
}

/** Confere um código (só para autoteste do servidor; o app confere de verdade). Lê v2 e v3. */
function verifyCode(code) {
  const pub = crypto.createPublicKey({ key: Buffer.from(PUBLIC_KEY_B64, 'base64'), format: 'der', type: 'spki' });
  const n = String(code).toUpperCase().replace(/[^A-Z0-9]/g, '');
  if (!n.startsWith(PREFIX)) return null;
  const all = base32Decode(n.slice(PREFIX.length));
  if (!all) return null;
  let payloadLen;
  if (all.length === PAYLOAD_LEN_V3 + 64) payloadLen = PAYLOAD_LEN_V3;
  else if (all.length === PAYLOAD_LEN_V2 + 64) payloadLen = PAYLOAD_LEN_V2;
  else return null;
  const p = all.subarray(0, payloadLen);
  const sig = all.subarray(payloadLen, payloadLen + 64);
  const ok = crypto.verify('sha256', p, { key: pub, dsaEncoding: 'ieee-p1363' }, sig);
  if (!ok) return null;
  const maxClients = p[15];
  return {
    serial: p.readInt32BE(1),
    nights: p[11],
    issueDay: p.readUInt16BE(12),
    deadlineDays: p[14],
    maxClients,
    maxChat: payloadLen === PAYLOAD_LEN_V3 ? p[16] : maxClients,
  };
}

/** Novo serial de 32 bits (como o `SecureRandom().nextInt()` do app). */
function randomSerial() {
  return crypto.randomBytes(4).readInt32BE(0);
}

module.exports = { decodeDeviceId, generateCode, verifyCode, randomSerial };
