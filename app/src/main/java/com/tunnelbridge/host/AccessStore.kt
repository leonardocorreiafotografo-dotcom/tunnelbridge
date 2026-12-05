package com.tunnelbridge.host

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Um código de acesso exclusivo para um aparelho cliente. */
data class Access(
    val code: String,          // normalizado, sem traço (8 caracteres)
    val label: String,         // ex.: "Aparelho B - Maria"
    val start: Long,           // início do período (00:00 do dia)
    val end: Long,             // fim do período (23:59:59 do dia)
    val deviceId: String?,     // aparelho vinculado na ativação
    val deviceName: String?,
    val activatedAt: Long?,
    val revoked: Boolean,
    val created: Long,
) {
    val pretty: String get() = AccessStore.pretty(code)

    fun toJson(): JSONObject = JSONObject()
        .put("code", code).put("label", label).put("start", start).put("end", end)
        .put("deviceId", deviceId ?: "").put("deviceName", deviceName ?: "")
        .put("activatedAt", activatedAt ?: 0L).put("revoked", revoked).put("created", created)

    companion object {
        fun from(o: JSONObject) = Access(
            code = o.getString("code"),
            label = o.optString("label"),
            start = o.getLong("start"),
            end = o.getLong("end"),
            deviceId = o.optString("deviceId").ifBlank { null },
            deviceName = o.optString("deviceName").ifBlank { null },
            activatedAt = o.optLong("activatedAt").takeIf { it > 0 },
            revoked = o.optBoolean("revoked"),
            created = o.optLong("created"),
        )
    }
}

/**
 * Cadastro de códigos no Aparelho A (persistido no aparelho).
 * Regras: cada código vale só dentro do período; na primeira conexão ele se
 * vincula ao aparelho que o usou e não funciona em nenhum outro.
 */
object AccessStore {
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private var prefs: SharedPreferences? = null
    val list = MutableStateFlow<List<Access>>(emptyList())

    /** Quantos aparelhos clientes (B, C, D…) a licença deste aparelho A permite. */
    @Volatile var limitProvider: () -> Int = { Int.MAX_VALUE }
    fun limit(): Int = limitProvider()

    /** Códigos em uso: não cancelados e dentro do prazo. */
    fun slotsUsed(now: Long = System.currentTimeMillis()): Int = list.value.count { !it.revoked && now <= it.end }
    fun canCreate(): Boolean = slotsUsed() < limit()

    @Synchronized
    fun init(ctx: Context) {
        if (prefs != null) return
        prefs = ctx.applicationContext.getSharedPreferences("tb_access", Context.MODE_PRIVATE)
        val arr = try { JSONArray(prefs!!.getString("list", "[]")) } catch (_: Exception) { JSONArray() }
        list.value = (0 until arr.length()).mapNotNull { try { Access.from(arr.getJSONObject(it)) } catch (_: Exception) { null } }
    }

    private fun save(newList: List<Access>) {
        list.value = newList
        val arr = JSONArray()
        newList.forEach { arr.put(it.toJson()) }
        prefs?.edit()?.putString("list", arr.toString())?.apply()
    }

    fun normalize(s: String): String = s.uppercase(Locale.ROOT).filter { it.isLetterOrDigit() }

    fun pretty(code: String) = if (code.length == 8) code.substring(0, 4) + "-" + code.substring(4) else code

    private fun newCode(): String {
        val r = SecureRandom()
        while (true) {
            val c = (1..8).map { ALPHABET[r.nextInt(ALPHABET.length)] }.joinToString("")
            if (list.value.none { it.code == c }) return c
        }
    }

    @Synchronized
    fun create(label: String, start: Long, end: Long): Access {
        if (!canCreate()) throw IllegalStateException("Limite de ${limit()} aparelhos atingido nesta licença")
        val a = Access(newCode(), label.trim().ifBlank { "Aparelho" }, start, end, null, null, null, false, System.currentTimeMillis())
        save(list.value + a)
        return a
    }

    @Synchronized
    private fun modify(code: String, f: (Access) -> Access?) {
        save(list.value.mapNotNull { if (it.code == code) f(it) else it })
    }

    fun revoke(code: String) = modify(code) { it.copy(revoked = true) }
    fun delete(code: String) = modify(code) { null }
    fun unbind(code: String) = modify(code) { it.copy(deviceId = null, deviceName = null, activatedAt = null) }

    fun find(code: String) = list.value.firstOrNull { it.code == normalize(code) }

    /** Motivo de recusa, ou null se o código pode ser usado por este aparelho agora. */
    fun problem(a: Access?, deviceId: String, now: Long = System.currentTimeMillis()): String? = when {
        a == null -> "Código de acesso inválido"
        a.revoked -> "Código de acesso cancelado pelo Aparelho A"
        now < a.start -> "Acesso só começa em ${day(a.start)}"
        now > a.end -> "Acesso expirou em ${day(a.end)}"
        a.deviceId != null && a.deviceId != deviceId -> "Código já ativado em outro aparelho"
        else -> null
    }

    /** Ativa (vincula) o código ao aparelho na primeira conexão. */
    @Synchronized
    fun activate(code: String, deviceId: String, deviceName: String): Pair<Access?, String?> {
        val a = find(code)
        val p = problem(a, deviceId)
        if (p != null) return null to p
        if (a!!.deviceId == null) {
            val now = System.currentTimeMillis()
            val bound = list.value.count { it.deviceId != null && !it.revoked && now <= it.end }
            if (bound >= limit()) return null to "Limite de aparelhos do Aparelho A atingido"
            modify(a.code) { it.copy(deviceId = deviceId, deviceName = deviceName, activatedAt = now) }
            return find(a.code) to null
        }
        return a to null
    }

    /** Verificação usada a cada conexão do túnel (usuário = código, senha = id do aparelho). */
    fun allowed(code: String, deviceId: String): Boolean {
        val a = find(code) ?: return false
        return a.deviceId == deviceId && problem(a, deviceId) == null
    }

    fun status(a: Access, now: Long = System.currentTimeMillis()): String = when {
        a.revoked -> "Cancelado"
        now > a.end -> "Expirado"
        now < a.start -> "Agendado"
        a.deviceId == null -> "Aguardando ativação"
        else -> "Ativo"
    }

    fun day(t: Long): String = SimpleDateFormat("dd/MM/yyyy", Locale("pt", "BR")).format(Date(t))
    fun dayTime(t: Long): String = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale("pt", "BR")).format(Date(t))

    fun startOfDay(t: Long): Long = Calendar.getInstance().apply {
        timeInMillis = t; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    fun endOfDay(t: Long): Long = Calendar.getInstance().apply {
        timeInMillis = t; set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59); set(Calendar.MILLISECOND, 999)
    }.timeInMillis
}
