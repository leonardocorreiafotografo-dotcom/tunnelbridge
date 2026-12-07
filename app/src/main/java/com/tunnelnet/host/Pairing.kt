package com.tunnelnet.host

import android.content.Context
import android.content.SharedPreferences
import com.tunnelnet.NetUtils
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class Paired(val deviceId: String, val name: String, val pairedAt: Long)

/**
 * Aparelhos pareados com a Base. O pareamento é guardado no aparelho e só se perde
 * quando a Base desconecta o aparelho ou gera um "Novo QR".
 */
object Pairing {
    private var prefs: SharedPreferences? = null
    val devices = MutableStateFlow<List<Paired>>(emptyList())

    /** Quantos membros do grupo podem se ligar no Wi-Fi da Base (conversa/radar); a internet é à parte. */
    const val MAX_MEMBERS = 30
    @Volatile var limitProvider: () -> Int = { MAX_MEMBERS }
    fun limit(): Int = limitProvider()

    /** Vagas de internet (quantos desses aparelhos usam a internet da Base ao mesmo tempo). */
    @Volatile var netLimitProvider: () -> Int = { limitProvider() }
    fun netLimit(): Int = netLimitProvider()

    /**
     * Quais aparelhos pareados estão liberados pra internet AGORA — recalculado pelo
     * HostService a cada tick com base em quem está ativo. Quando o chat aceita mais
     * gente do que a internet aguenta ao mesmo tempo, os mais ativos no momento ficam
     * com a vaga; quem desconecta libera pro próximo do grupo que estiver ativo.
     */
    @Volatile var netAllowedIds: Set<String> = emptySet()
    fun netAllowed(id: String): Boolean = netAllowedIds.contains(id)

    @Synchronized
    fun init(ctx: Context) {
        if (prefs != null) return
        val p = ctx.applicationContext.getSharedPreferences("tb_pair", Context.MODE_PRIVATE)
        prefs = p
        if (p.getString("baseId", null).isNullOrBlank()) p.edit().putString("baseId", NetUtils.randomToken(12)).apply()
        if (p.getString("key", null).isNullOrBlank()) p.edit().putString("key", NetUtils.randomToken(24)).apply()
        devices.value = try {
            val a = JSONArray(p.getString("list", "[]"))
            (0 until a.length()).map {
                val o = a.getJSONObject(it)
                Paired(o.getString("id"), o.optString("name"), o.optLong("at"))
            }
        } catch (_: Exception) { emptyList() }
    }

    fun baseId(): String = com.tunnelnet.AppState.deviceId.ifBlank { prefs?.getString("baseId", "") ?: "" }
    /** A chave é a do grupo: qualquer membro do grupo pode usar a Base (até o limite de internet). */
    fun key(): String = com.tunnelnet.Group.key().ifBlank { prefs?.getString("key", "") ?: "" }

    private fun blocked(): Set<String> = prefs?.getStringSet("blocked_" + key().take(8), emptySet()) ?: emptySet()

    /** Senha do túnel que cada membro deve usar (derivada da chave do grupo, nunca a chave em si). */
    fun socksAllowed(user: String, pass: String): Boolean =
        isPaired(user) && pass == com.tunnelnet.ChannelCrypto.socksPassword(key(), user) && netAllowed(user)

    private fun save(list: List<Paired>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("id", it.deviceId).put("name", it.name).put("at", it.pairedAt)) }
        prefs?.edit()?.putString("list", a.toString())?.apply()
        devices.value = list
    }

    /** Novo QR: troca a chave e desfaz todos os pareamentos. */
    @Synchronized
    fun resetQr() {
        prefs?.edit()?.putString("key", NetUtils.randomToken(24))?.apply()
        save(emptyList())
    }

    fun isPaired(id: String) = devices.value.any { it.deviceId == id }

    /**
     * Pareia/reconecta um aparelho. Retorna null se ok, ou o motivo da recusa:
     * "key" (QR antigo), "removed" (desconectado pela Base), "full" (sem vagas).
     * fresh = true só logo após ler o QR; reconexões automáticas não ocupam vaga nova.
     */
    @Synchronized
    fun pair(key: String, deviceId: String, name: String, @Suppress("UNUSED_PARAMETER") fresh: Boolean): String? {
        if (key != key()) return "key"
        if (deviceId in blocked()) return "removed"
        val cur = devices.value
        val existing = cur.firstOrNull { it.deviceId == deviceId }
        if (existing != null) {
            if (existing.name != name) save(cur.map { if (it.deviceId == deviceId) it.copy(name = name) else it })
            return if (allowed(deviceId, key)) null else "full"
        }
        if (cur.size >= limit()) return "full"
        save(cur + Paired(deviceId, name.take(60), System.currentTimeMillis()))
        return null
    }

    @Synchronized
    fun remove(id: String) {
        prefs?.edit()?.putStringSet("blocked_" + key().take(8), blocked() + id)?.apply()
        save(devices.value.filter { it.deviceId != id })
    }

    /** Libera de novo um membro que a Base tinha tirado. */
    @Synchronized
    fun unblock(id: String) { prefs?.edit()?.putStringSet("blocked_" + key().take(8), blocked() - id)?.apply() }
    fun blockedIds(): Set<String> = blocked()

    /** Liberado se a chave confere e o aparelho está entre os pareados dentro do limite. */
    fun allowed(deviceId: String, key: String): Boolean {
        if (key != key()) return false
        val idx = devices.value.indexOfFirst { it.deviceId == deviceId }
        return idx >= 0 && idx < limit()
    }
}
