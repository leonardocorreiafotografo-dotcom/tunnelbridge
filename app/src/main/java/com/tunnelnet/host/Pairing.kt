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

    /** Vagas de chat/grupo (quantos aparelhos podem entrar e conversar; definido pela licença/teste). */
    @Volatile var limitProvider: () -> Int = { 4 }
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

    fun baseId(): String = prefs?.getString("baseId", "") ?: ""
    fun key(): String = prefs?.getString("key", "") ?: ""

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
    fun pair(key: String, deviceId: String, name: String, fresh: Boolean): String? {
        if (key != key()) return "key"
        val cur = devices.value
        val existing = cur.firstOrNull { it.deviceId == deviceId }
        if (existing != null) {
            if (existing.name != name) save(cur.map { if (it.deviceId == deviceId) it.copy(name = name) else it })
            return if (allowed(deviceId, key)) null else "full"
        }
        if (!fresh) return "removed"
        if (cur.size >= limit()) return "full"
        save(cur + Paired(deviceId, name.take(60), System.currentTimeMillis()))
        return null
    }

    @Synchronized
    fun remove(id: String) = save(devices.value.filter { it.deviceId != id })

    /** Liberado se a chave confere e o aparelho está entre os pareados dentro do limite. */
    fun allowed(deviceId: String, key: String): Boolean {
        if (key != key()) return false
        val idx = devices.value.indexOfFirst { it.deviceId == deviceId }
        return idx >= 0 && idx < limit()
    }
}
