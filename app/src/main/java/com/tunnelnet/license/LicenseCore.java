package com.tunnelnet.license;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Licenças offline do TunnelBox (sem servidor).
 *
 * - Cada código é assinado com ECDSA P-256. O app só traz a chave PÚBLICA para conferir.
 * - A chave PRIVADA vai no app apenas criptografada (AES-GCM com chave derivada da senha
 *   do criador por PBKDF2); só quem sabe a senha consegue gerar códigos.
 * - O código é feito para um aparelho específico (ID do aparelho) e não funciona em outro.
 *
 * Sem dependências do Android, para poder ser testado com Java puro.
 */
public final class LicenseCore {
    private LicenseCore() { }

    // Par de chaves regenerado em 06/12/2026: ninguém tinha mais a senha que abria o
    // anterior. A senha certa agora é a mesma configurada como CREATOR_PASSWORD no servidor.
    public static final String PUBLIC_KEY_B64 = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEmD3FDv5y6qJRFD5zlQbnFpoSs335Sq2re6DBSCIIGj4Uk52V6SRlvmtBxCiV7Vgp0NExIjjqHdJX8iInuYBIHA==";
    public static final String ENCRYPTED_PRIVATE_KEY_B64 = "dGGyLzgL6CsI2L/2ALmMk3iTn5eOcRx8FZ+x5ghKL8elKrnnXsQy5tOzaq6qM3rgMYUcoNEA+bwcg2wTgaJx6L88HGzVu1w5WqxH0D6GY0WHigavRKPZMXwC5jAzo2xa8kChWSSau8b6DviVwrbtBgrXz+uQwMoYvgK9dtZVc4kDtTVcsJ1Al66O+IxMrOuNApl7dSbhki4SiWiyaF31TWu02jYZDWHi4+r0aNmy+fqur33k/ig=";
    public static final int KDF_ITERATIONS = 120000;

    /** Dia 0 das datas do código: 2026-01-01 00:00 UTC. */
    public static final long EPOCH_MS = 1767225600000L;
    public static final long DAY_MS = 86400000L;
    public static final String PREFIX = "TBL2";
    // v2 (16 bytes): só o limite de internet (chat usa a mesma vaga). v3 (17 bytes):
    // acrescenta um byte com o limite de chat/mesh, que pode ser maior que o de
    // internet (o app reveza sozinho quem está com internet entre quem está no
    // grupo). Códigos v2 já emitidos continuam válidos: chat = mesmo valor da internet.
    private static final int PAYLOAD_LEN_V2 = 16;
    private static final int PAYLOAD_LEN_V3 = 17;

    /** Conteúdo de uma licença válida. */
    public static final class License {
        public final int serial;
        public final byte[] device;
        public final int nights;
        public final int issueDay;
        public final int deadlineDays;
        public final int maxClients;
        public final int chatLimit;

        License(int serial, byte[] device, int nights, int issueDay, int deadlineDays, int maxClients, int chatLimit) {
            this.maxClients = maxClients;
            this.chatLimit = chatLimit;
            this.serial = serial;
            this.device = device;
            this.nights = nights;
            this.issueDay = issueDay;
            this.deadlineDays = deadlineDays;
        }

        public long issuedMillis() { return EPOCH_MS + issueDay * DAY_MS; }

        /** Último instante (UTC) em que a data de início pode cair. */
        public long activateByMillis() { return EPOCH_MS + (issueDay + deadlineDays + 1L) * DAY_MS - 1; }

        public String deviceId() { return base32(device); }
    }

    // ------------------------------------------------------------ ID do aparelho

    /** ID curto (10 caracteres) derivado da identificação do aparelho. */
    public static String deviceIdFrom(String rawId) {
        return base32(Arrays.copyOf(sha256(("tb-dev:" + rawId).getBytes(StandardCharsets.UTF_8)), 6));
    }

    public static byte[] decodeDeviceId(String id) {
        String n = normalize(id);
        if (n.length() != 10) return null;
        byte[] b = base32Decode(n);
        return b == null || b.length < 6 ? null : Arrays.copyOf(b, 6);
    }

    public static String prettyDeviceId(String id) {
        String n = normalize(id);
        return n.length() == 10 ? n.substring(0, 5) + "-" + n.substring(5) : n;
    }

    // ------------------------------------------------------------ gerar (criador)

    /** Abre a chave privada com a senha do criador. Lança exceção se a senha estiver errada. */
    public static PrivateKey unlock(String password) throws Exception {
        return unlockFrom(ENCRYPTED_PRIVATE_KEY_B64, password);
    }

    /** Abre a chave privada a partir de um blob (base64 salt16+iv12+ct) com a senha. */
    public static PrivateKey unlockFrom(String blobB64, String password) throws Exception {
        byte[] blob = Base64.getDecoder().decode(blobB64);
        byte[] salt = Arrays.copyOfRange(blob, 0, 16);
        byte[] iv = Arrays.copyOfRange(blob, 16, 28);
        byte[] ct = Arrays.copyOfRange(blob, 28, blob.length);
        PBEKeySpec spec = new PBEKeySpec(password.trim().toUpperCase().toCharArray(), salt, KDF_ITERATIONS, 256);
        byte[] k = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(k, "AES"), new GCMParameterSpec(128, iv));
        byte[] pkcs8 = c.doFinal(ct);
        return KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
    }

    /** Cifra a chave privada do criador com uma nova senha (para trocar a senha dentro do app). */
    public static String encryptPrivateKey(PrivateKey priv, String password) throws Exception {
        byte[] pkcs8 = priv.getEncoded();
        java.security.SecureRandom r = new java.security.SecureRandom();
        byte[] salt = new byte[16]; r.nextBytes(salt);
        byte[] iv = new byte[12]; r.nextBytes(iv);
        PBEKeySpec spec = new PBEKeySpec(password.trim().toUpperCase().toCharArray(), salt, KDF_ITERATIONS, 256);
        byte[] k = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(k, "AES"), new GCMParameterSpec(128, iv));
        byte[] ct = c.doFinal(pkcs8);
        byte[] blob = new byte[16 + 12 + ct.length];
        System.arraycopy(salt, 0, blob, 0, 16);
        System.arraycopy(iv, 0, blob, 16, 12);
        System.arraycopy(ct, 0, blob, 28, ct.length);
        return Base64.getEncoder().encodeToString(blob);
    }

    public static String generate(PrivateKey key, String deviceId, int serial, int nights,
                                  long issuedAtMillis, int deadlineDays, int maxClients) throws Exception {
        return generate(key, deviceId, serial, nights, issuedAtMillis, deadlineDays, maxClients, maxClients);
    }

    public static String generate(PrivateKey key, String deviceId, int serial, int nights,
                                  long issuedAtMillis, int deadlineDays, int maxClients, int chatLimit) throws Exception {
        byte[] dev = decodeDeviceId(deviceId);
        if (dev == null) throw new IllegalArgumentException("ID do aparelho inválido");
        if (nights < 1 || nights > 255) throw new IllegalArgumentException("Noites inválidas");
        if (deadlineDays < 0 || deadlineDays > 255) throw new IllegalArgumentException("Prazo inválido");
        if (maxClients < 1 || maxClients > 255) throw new IllegalArgumentException("Limite de aparelhos inválido");
        int chat = chatLimit > 0 ? chatLimit : maxClients;
        if (chat < maxClients) chat = maxClients;
        if (chat > 255) chat = 255;
        int issueDay = (int) Math.max(0, (issuedAtMillis - EPOCH_MS) / DAY_MS);
        byte[] p = new byte[PAYLOAD_LEN_V3];
        p[0] = 3;
        p[1] = (byte) (serial >>> 24); p[2] = (byte) (serial >>> 16); p[3] = (byte) (serial >>> 8); p[4] = (byte) serial;
        System.arraycopy(dev, 0, p, 5, 6);
        p[11] = (byte) nights;
        p[12] = (byte) (issueDay >>> 8); p[13] = (byte) issueDay;
        p[14] = (byte) deadlineDays;
        p[15] = (byte) maxClients;
        p[16] = (byte) chat;
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initSign(key);
        s.update(p);
        byte[] raw = derToRaw(s.sign());
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(p, 0, p.length);
        o.write(raw, 0, raw.length);
        return PREFIX + base32(o.toByteArray());
    }

    // ------------------------------------------------------------ conferir (todos)

    /** Devolve a licença se o código for autêntico; null se for inválido/alterado. */
    public static License parse(String code) {
        try {
            String n = normalize(code);
            if (!n.startsWith(PREFIX)) return null;
            byte[] all = base32Decode(n.substring(PREFIX.length()));
            if (all == null) return null;
            int payloadLen;
            if (all.length == PAYLOAD_LEN_V3 + 64) payloadLen = PAYLOAD_LEN_V3;
            else if (all.length == PAYLOAD_LEN_V2 + 64) payloadLen = PAYLOAD_LEN_V2;
            else return null;
            byte[] p = Arrays.copyOf(all, payloadLen);
            byte[] raw = Arrays.copyOfRange(all, payloadLen, payloadLen + 64);
            int ver = p[0] & 0xff;
            if (payloadLen == PAYLOAD_LEN_V2 ? ver != 2 : ver != 3) return null;
            PublicKey pub = KeyFactory.getInstance("EC")
                .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(PUBLIC_KEY_B64)));
            Signature s = Signature.getInstance("SHA256withECDSA");
            s.initVerify(pub);
            s.update(p);
            if (!s.verify(rawToDer(raw))) return null;
            int serial = ((p[1] & 0xff) << 24) | ((p[2] & 0xff) << 16) | ((p[3] & 0xff) << 8) | (p[4] & 0xff);
            byte[] dev = Arrays.copyOfRange(p, 5, 11);
            int nights = p[11] & 0xff;
            int issueDay = ((p[12] & 0xff) << 8) | (p[13] & 0xff);
            int deadline = p[14] & 0xff;
            int maxClients = p[15] & 0xff;
            if (maxClients < 1) return null;
            int chatLimit = payloadLen == PAYLOAD_LEN_V3 ? (p[16] & 0xff) : maxClients;
            if (chatLimit < maxClients) chatLimit = maxClients;
            return new License(serial, dev, nights, issueDay, deadline, maxClients, chatLimit);
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------ utilidades

    public static String normalize(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (char c : s.toUpperCase().toCharArray()) if ((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) b.append(c);
        return b.toString();
    }

    static byte[] sha256(byte[] in) {
        try { return MessageDigest.getInstance("SHA-256").digest(in); }
        catch (Exception e) { throw new RuntimeException(e); }
    }

    private static final String B32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

    public static String base32(byte[] data) {
        StringBuilder sb = new StringBuilder();
        int buf = 0, bits = 0;
        for (byte d : data) {
            buf = (buf << 8) | (d & 0xff); bits += 8;
            while (bits >= 5) { sb.append(B32.charAt((buf >>> (bits - 5)) & 31)); bits -= 5; }
        }
        if (bits > 0) sb.append(B32.charAt((buf << (5 - bits)) & 31));
        return sb.toString();
    }

    public static byte[] base32Decode(String s) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        int buf = 0, bits = 0;
        for (char c : s.toCharArray()) {
            int v = B32.indexOf(c);
            if (v < 0) {
                // 0/1/8/9 digitados por engano no lugar de O/I/B/G
                if (c == '0') v = B32.indexOf('O'); else if (c == '1') v = B32.indexOf('I');
                else if (c == '8') v = B32.indexOf('B'); else return null;
            }
            buf = (buf << 5) | v; bits += 5;
            if (bits >= 8) { o.write((buf >>> (bits - 8)) & 0xff); bits -= 8; }
        }
        return o.toByteArray();
    }

    /** Assinatura DER -> r||s (64 bytes). */
    static byte[] derToRaw(byte[] der) {
        int i = 2;
        if ((der[1] & 0x80) != 0) i = 2 + (der[1] & 0x7f);
        byte[] out = new byte[64];
        for (int k = 0; k < 2; k++) {
            if (der[i] != 0x02) throw new IllegalArgumentException("DER");
            int len = der[i + 1] & 0xff;
            int start = i + 2;
            int s = start, l = len;
            while (l > 32 && der[s] == 0) { s++; l--; }
            System.arraycopy(der, s, out, k * 32 + (32 - l), l);
            i = start + len;
        }
        return out;
    }

    /** r||s (64 bytes) -> assinatura DER. */
    static byte[] rawToDer(byte[] raw) {
        byte[] r = intBytes(Arrays.copyOfRange(raw, 0, 32));
        byte[] s = intBytes(Arrays.copyOfRange(raw, 32, 64));
        int len = 2 + r.length + 2 + s.length;
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(0x30);
        if (len > 127) o.write(0x81);
        o.write(len);
        o.write(0x02); o.write(r.length); o.write(r, 0, r.length);
        o.write(0x02); o.write(s.length); o.write(s, 0, s.length);
        return o.toByteArray();
    }

    private static byte[] intBytes(byte[] v) {
        int i = 0;
        while (i < v.length - 1 && v[i] == 0) i++;
        byte[] t = Arrays.copyOfRange(v, i, v.length);
        if ((t[0] & 0x80) != 0) {
            byte[] u = new byte[t.length + 1];
            System.arraycopy(t, 0, u, 1, t.length);
            return u;
        }
        return t;
    }
}
