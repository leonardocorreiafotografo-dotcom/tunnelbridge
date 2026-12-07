package com.tunnelnet

import org.json.JSONObject
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/*
 * Peças de segurança sem dependência do Android (testadas na JVM):
 *  - GroupQr: o convite do grupo (QR) e a leitura do QR antigo da Base (v3);
 *  - ChannelCrypto: cifra o canal Wi-Fi Base <-> membros com a chave do grupo;
 *  - E2E: conversa privada de ponta a ponta (ECDH P-256 + AES-256-GCM): só os dois leem,
 *    nem a Base que repassa nem os outros membros do grupo.
 */

private val rnd = SecureRandom()
private val b64e = Base64.getEncoder()
private val b64d = Base64.getDecoder()

fun sha256(s: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))

fun randomToken(n: Int): String {
    val abc = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"
    return (1..n).map { abc[rnd.nextInt(abc.length)] }.joinToString("")
}

/** Convite de grupo lido/gerado pelo QR. */
data class GroupInvite(val id: String, val key: String, val name: String, val legacyBase: Session? = null)

object GroupQr {
    fun build(id: String, key: String, name: String): String = JSONObject()
        .put("app", "TunnelBox").put("v", 4).put("t", "g")
        .put("g", id).put("k", key).put("n", name.take(40))
        .toString()

    /** Aceita o convite novo (v4) e também o QR antigo da Base (v3), que vira um grupo com a mesma chave. */
    fun parse(text: String?): GroupInvite? {
        val o = try { JSONObject(text ?: return null) } catch (_: Exception) { return null }
        val appTag = o.optString("app"); if (appTag != "TunnelBox" && appTag != "TunnelNet") return null
        return when {
            o.optInt("v") >= 4 && o.optString("t") == "g" -> {
                val id = o.optString("g"); val k = o.optString("k")
                if (id.length < 6 || k.length < 16) null else GroupInvite(id, k, o.optString("n").ifBlank { "Grupo" }.take(40))
            }
            o.optInt("v") == 3 -> Session.parse(text)?.let { s ->
                if (s.key.length < 16) null else GroupInvite(s.baseId.ifBlank { s.key.take(12) }, s.key, s.hostName.take(40), s)
            }
            else -> null
        }
    }
}

/** AES-256-GCM com chave derivada da chave do grupo, para o canal de controle por Wi-Fi. */
class ChannelCrypto(groupKey: String) {
    private val key = SecretKeySpec(sha256("TNCTL1|$groupKey"), "AES")

    fun seal(plain: ByteArray): ByteArray {
        val nonce = ByteArray(12).also { rnd.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce))
        return nonce + c.doFinal(plain)
    }

    /** null se a chave for outra ou o conteúdo foi alterado no caminho. */
    fun open(data: ByteArray): ByteArray? = try {
        if (data.size < 12 + 16) null else {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data.copyOfRange(0, 12)))
            c.doFinal(data, 12, data.size - 12)
        }
    } catch (_: Exception) { null }

    fun sealJson(o: JSONObject): String = b64e.encodeToString(seal(o.toString().toByteArray(Charsets.UTF_8)))
    fun openJson(s: String): JSONObject? = try {
        open(b64d.decode(s.trim()))?.let { JSONObject(String(it, Charsets.UTF_8)) }
    } catch (_: Exception) { null }

    companion object {
        /** Senha do túnel (SOCKS5) de um membro: nunca manda a chave do grupo em claro pela rede. */
        fun socksPassword(groupKey: String, deviceId: String): String {
            val m = Mac.getInstance("HmacSHA256")
            m.init(SecretKeySpec(sha256("TNSOCKS1|$groupKey"), "HmacSHA256"))
            return m.doFinal(deviceId.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }.take(40)
        }
    }
}

/** Conversa privada de ponta a ponta. */
object E2E {
    fun newKeyPair(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    fun pubToString(k: PublicKey): String = b64e.encodeToString(k.encoded)
    fun privToBytes(k: PrivateKey): ByteArray = k.encoded
    fun pubFromString(s: String): PublicKey? = try {
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(b64d.decode(s)))
    } catch (_: Exception) { null }
    fun privFromBytes(b: ByteArray): PrivateKey? = try {
        KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(b))
    } catch (_: Exception) { null }

    /** Chave da conversa entre dois aparelhos: igual dos dois lados, presa aos dois ids. */
    fun pairKey(mine: PrivateKey, theirs: PublicKey, idA: String, idB: String): SecretKeySpec {
        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(mine)
        ka.doPhase(theirs, true)
        val secret = ka.generateSecret()
        val ids = listOf(idA, idB).sorted().joinToString("|")
        val md = MessageDigest.getInstance("SHA-256")
        md.update("TNE2E1|".toByteArray()); md.update(secret); md.update(ids.toByteArray(Charsets.UTF_8))
        return SecretKeySpec(md.digest(), "AES")
    }

    /** Envelope em texto (base64) que pode passar pela Base ou pela malha sem ser lido. */
    fun seal(key: SecretKeySpec, from: String, to: String, body: JSONObject): String {
        val nonce = ByteArray(12).also { rnd.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce))
        c.updateAAD("$from>$to".toByteArray(Charsets.UTF_8))
        return "e1:" + b64e.encodeToString(nonce + c.doFinal(body.toString().toByteArray(Charsets.UTF_8)))
    }

    fun open(key: SecretKeySpec, from: String, to: String, env: String): JSONObject? = try {
        if (!env.startsWith("e1:")) null else {
            val d = b64d.decode(env.substring(3))
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, d.copyOfRange(0, 12)))
            c.updateAAD("$from>$to".toByteArray(Charsets.UTF_8))
            JSONObject(String(c.doFinal(d, 12, d.size - 12), Charsets.UTF_8))
        }
    } catch (_: Exception) { null }
}

/** Regras puras do histórico: grupo guarda 24 h; privado guarda tudo (até o teto de segurança). */
object ChatRetention {
    const val GROUP_MS = 24 * 3600_000L
    const val PRIVATE_MAX = 5000
    const val GROUP_MAX = 1000

    fun pruneGroup(list: List<ChatMsg>, now: Long): List<ChatMsg> =
        list.filter { now - it.time < GROUP_MS }.takeLast(GROUP_MAX)

    fun prunePrivate(list: List<ChatMsg>): List<ChatMsg> = list.takeLast(PRIVATE_MAX)

    /** Junta sem repetir (mesma mensagem pode chegar pelo Wi-Fi e pela malha) e em ordem de hora. */
    fun merge(list: List<ChatMsg>, m: ChatMsg): List<ChatMsg> {
        if (m.uid.isNotEmpty() && list.any { it.uid == m.uid }) return list
        return (list + m).sortedBy { it.time }
    }
}

/** Distâncias aproximadas para o radar. */
object Geo {
    /** Estimativa pelo sinal Bluetooth (modelo de perda no espaço; só uma ideia de distância). */
    fun bleMeters(rssi: Int): Float {
        val txAt1m = -59.0
        val n = 2.4
        val d = Math.pow(10.0, (txAt1m - rssi) / (10 * n))
        return d.coerceIn(0.5, 120.0).toFloat()
    }

    /** Quem chega repassado: cada salto do Bluetooth vale ~25 m (alcance típico entre celulares). */
    fun hopsMeters(hops: Int): Float = (hops.coerceAtLeast(0) + 1) * 25f

    /** Distância em linha reta entre dois pontos (metros), fórmula de haversine. */
    fun haversine(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = Math.sin(dLat / 2).let { it * it } +
            Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.sin(dLon / 2).let { it * it }
        return 2 * r * Math.asin(Math.sqrt(a))
    }

    /** Rumo (0..360, norte = 0) de 1 para 2. */
    fun bearing(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
        val dl = Math.toRadians(lon2 - lon1)
        val y = Math.sin(dl) * Math.cos(p2)
        val x = Math.cos(p1) * Math.sin(p2) - Math.sin(p1) * Math.cos(p2) * Math.cos(dl)
        return (Math.toDegrees(Math.atan2(y, x)) + 360.0) % 360.0
    }
}

/** Comparação de versão para a atualização interna. */
object VersionCheck {
    /** Lê o version.json publicado junto do APK: {"code":25,"name":"7.0.0"}. */
    fun parse(json: String?): Pair<Int, String>? = try {
        val o = JSONObject(json ?: "")
        val c = o.optInt("code", -1)
        if (c <= 0) null else c to o.optString("name", c.toString())
    } catch (_: Exception) { null }

    fun isNewer(remoteCode: Int, localCode: Long): Boolean = remoteCode > localCode
}
