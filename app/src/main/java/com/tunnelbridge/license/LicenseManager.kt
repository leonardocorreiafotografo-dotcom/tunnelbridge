package com.tunnelbridge.license

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings
import com.tunnelbridge.AppState
import com.tunnelbridge.host.AccessStore
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.PrivateKey
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Licença ativada neste aparelho (modo Aparelho A de um amigo). */
data class ActiveLicense(val serial: Int, val nights: Int, val start: Long, val end: Long, val activatedAt: Long, val maxClients: Int = 1)

/** Código gerado pelo criador (histórico local). */
data class IssuedLicense(val serial: Int, val name: String, val deviceId: String, val nights: Int,
                         val deadlineDays: Int, val created: Long, val code: String, val maxClients: Int = 4)

/**
 * Regras:
 * - o código é feito para um aparelho (ID) e só ativa nele;
 * - ativa uma única vez: o amigo escolhe a data de início (de hoje até o prazo do código);
 * - vale do início (00:00) até as 12:00 do dia início + N noites; depois, só com código novo.
 * - a hora usada é a da internet sempre que possível (mudar o relógio do celular não estende).
 */
object LicenseManager {
    const val CHECKOUT_HOUR = 12
    private var prefs: SharedPreferences? = null
    lateinit var deviceId: String
        private set

    val active = MutableStateFlow<ActiveLicense?>(null)
    val issued = MutableStateFlow<List<IssuedLicense>>(emptyList())
    @Volatile private var creatorKey: PrivateKey? = null

    @SuppressLint("HardwareIds")
    @Synchronized
    fun init(ctx: Context) {
        if (prefs != null) return
        val p = ctx.applicationContext.getSharedPreferences("tb_license", Context.MODE_PRIVATE)
        prefs = p
        val raw = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID) ?: "sem-id"
        deviceId = LicenseCore.deviceIdFrom(raw)
        active.value = p.getString("active", null)?.let {
            try {
                val o = JSONObject(it)
                ActiveLicense(o.getInt("serial"), o.getInt("nights"), o.getLong("start"), o.getLong("end"), o.getLong("activatedAt"), o.optInt("max", 1))
            } catch (_: Exception) { null }
        }
        val appCtx = ctx.applicationContext
        AccessStore.limitProvider = {
            if (isCreator(appCtx)) Int.MAX_VALUE
            else if (state() == State.ACTIVE) active.value?.maxClients ?: 0 else 0
        }
        issued.value = try {
            val a = JSONArray(p.getString("issued", "[]"))
            (0 until a.length()).map {
                val o = a.getJSONObject(it)
                IssuedLicense(o.getInt("serial"), o.optString("name"), o.getString("deviceId"), o.getInt("nights"),
                    o.getInt("deadlineDays"), o.getLong("created"), o.getString("code"), o.optInt("max", 4))
            }
        } catch (_: Exception) { emptyList() }
    }

    // ---------------------------------------------------------------- hora confiável

    /** Agora, usando a hora da internet quando conhecida e nunca voltando para trás. */
    fun now(): Long {
        val p = prefs
        val offset = p?.getLong("netOffset", 0L) ?: 0L
        val hasNet = p?.getBoolean("hasNet", false) ?: false
        val t = System.currentTimeMillis() + if (hasNet) offset else 0L
        val high = p?.getLong("highWater", 0L) ?: 0L
        val n = maxOf(t, high)
        if (n > high + 60_000) p?.edit()?.putLong("highWater", n)?.apply()
        return n
    }

    /** Busca a hora na internet (chamar fora da thread principal). */
    fun syncTime(): Boolean {
        for (u in listOf("https://www.google.com/generate_204", "https://www.cloudflare.com/cdn-cgi/trace")) {
            try {
                val c = URL(u).openConnection() as HttpURLConnection
                c.connectTimeout = 5000; c.readTimeout = 5000; c.requestMethod = "HEAD"
                c.connect()
                val d = c.date
                c.disconnect()
                if (d > 0) {
                    prefs?.edit()?.putLong("netOffset", d - System.currentTimeMillis())?.putBoolean("hasNet", true)?.apply()
                    return true
                }
            } catch (_: Exception) { }
        }
        return false
    }

    // ---------------------------------------------------------------- estado

    enum class State { NONE, SCHEDULED, ACTIVE, EXPIRED }

    fun state(t: Long = now()): State {
        val a = active.value ?: return State.NONE
        return when {
            t < a.start -> State.SCHEDULED
            t > a.end -> State.EXPIRED
            else -> State.ACTIVE
        }
    }

    fun isCreator(ctx: Context) = ctx.getSharedPreferences("tb", Context.MODE_PRIVATE).getBoolean("creator_ok", false)

    /** Pode rodar o gateway agora? */
    fun canHost(ctx: Context) = isCreator(ctx) || state() == State.ACTIVE

    // ---------------------------------------------------------------- ativação (amigo)

    /** Acha o código dentro de um texto colado (ex.: a mensagem inteira do WhatsApp). */
    fun extractCode(text: String): String {
        val compact = text.replace(Regex("\\s"), "")
        return Regex("TBL2[A-Za-z2-7]{128}", RegexOption.IGNORE_CASE).find(compact)?.value ?: text
    }

    /** Acha um ID de aparelho (10 caracteres) dentro de um texto colado. */
    fun extractDeviceId(text: String): String {
        val m = Regex("\\b([A-Z2-7]{5})-?([A-Z2-7]{5})\\b").findAll(text.uppercase()).lastOrNull()
        return m?.let { it.groupValues[1] + it.groupValues[2] } ?: LicenseCore.normalize(text)
    }

    /** Valida o código para ESTE aparelho. Devolve a licença ou uma mensagem de erro. */
    fun check(code: String): Pair<LicenseCore.License?, String?> {
        val l = LicenseCore.parse(extractCode(code)) ?: return null to "Código inválido (confira se copiou inteiro)"
        if (l.deviceId() != deviceId) return null to "Este código foi gerado para outro aparelho"
        if (usedSerials().contains(l.serial)) return null to "Este código já foi ativado"
        if (now() > activateBy(l)) return null to "Prazo para ativar este código terminou em ${day(activateBy(l))}"
        return l to null
    }

    /** Último instante em que o período pode começar (fim do dia-limite, hora local). */
    fun activateBy(l: LicenseCore.License): Long = endOfDay(dayToLocal(l.issueDay + l.deadlineDays))

    fun periodFor(l: LicenseCore.License, startDay: Long): Pair<Long, Long> {
        val start = startOfDay(startDay)
        val end = Calendar.getInstance().apply {
            timeInMillis = start; add(Calendar.DAY_OF_MONTH, l.nights)
            set(Calendar.HOUR_OF_DAY, CHECKOUT_HOUR); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        return start to end
    }

    @Synchronized
    fun activate(code: String, startDay: Long): String? {
        val (l, err) = check(code)
        if (l == null) return err
        val cur = state()
        if (cur == State.ACTIVE || cur == State.SCHEDULED) {
            return "Já existe uma licença em uso até ${dayTime(active.value!!.end)}"
        }
        val t = now()
        if (startOfDay(startDay) < startOfDay(t)) return "A data de início não pode ser no passado"
        if (startOfDay(startDay) > activateBy(l)) return "A data de início deve ser até ${day(activateBy(l))}"
        val (s, e) = periodFor(l, startDay)
        val a = ActiveLicense(l.serial, l.nights, s, e, t, l.maxClients)
        val used = usedSerials() + l.serial
        prefs?.edit()
            ?.putString("active", JSONObject().put("serial", a.serial).put("nights", a.nights).put("start", a.start)
                .put("end", a.end).put("activatedAt", a.activatedAt).put("max", a.maxClients).toString())
            ?.putString("used", JSONArray(used.toList()).toString())
            ?.apply()
        active.value = a
        AppState.log("Licença ativada: ${l.nights} noites, ${dayTime(s)} até ${dayTime(e)}")
        return null
    }

    private fun usedSerials(): Set<Int> = try {
        val a = JSONArray(prefs?.getString("used", "[]") ?: "[]")
        (0 until a.length()).map { a.getInt(it) }.toSet()
    } catch (_: Exception) { emptySet() }

    // ---------------------------------------------------------------- gerador (criador)

    fun creatorUnlocked() = creatorKey != null

    /** Abre o gerador com a senha mestra (lento de propósito; chamar fora da thread principal). */
    fun unlockGenerator(password: String): Boolean = try {
        creatorKey = LicenseCore.unlock(password); true
    } catch (_: Exception) { false }

    @Synchronized
    fun generate(name: String, friendDeviceId: String, nights: Int, deadlineDays: Int, maxClients: Int): IssuedLicense {
        val key = creatorKey ?: throw IllegalStateException("Gerador bloqueado")
        if (LicenseCore.decodeDeviceId(friendDeviceId) == null) throw IllegalArgumentException("ID do aparelho inválido (10 caracteres)")
        var serial: Int
        do { serial = SecureRandom().nextInt() } while (issued.value.any { it.serial == serial })
        // dia da emissão no calendário local
        val t = now()
        val localAsUtc = t + TimeZone.getDefault().getOffset(t)
        val code = LicenseCore.generate(key, friendDeviceId, serial, nights, localAsUtc, deadlineDays, maxClients)
        val item = IssuedLicense(serial, name.trim().ifBlank { "Amigo" }, LicenseCore.normalize(friendDeviceId), nights, deadlineDays, t, code, maxClients)
        val list = listOf(item) + issued.value
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("serial", it.serial).put("name", it.name).put("deviceId", it.deviceId)
                .put("nights", it.nights).put("deadlineDays", it.deadlineDays).put("created", it.created).put("code", it.code).put("max", it.maxClients))
        }
        prefs?.edit()?.putString("issued", arr.toString())?.apply()
        issued.value = list
        AppState.log("Licença gerada para ${item.name}: $nights noites, até $maxClients aparelhos")
        return item
    }

    fun deleteIssued(serial: Int) {
        val list = issued.value.filter { it.serial != serial }
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("serial", it.serial).put("name", it.name).put("deviceId", it.deviceId)
                .put("nights", it.nights).put("deadlineDays", it.deadlineDays).put("created", it.created).put("code", it.code).put("max", it.maxClients))
        }
        prefs?.edit()?.putString("issued", arr.toString())?.apply()
        issued.value = list
    }

    // ---------------------------------------------------------------- datas

    /** Dia N do código (data de calendário) -> meia-noite local dessa data. */
    private fun dayToLocal(day: Int): Long {
        val u = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            timeInMillis = LicenseCore.EPOCH_MS + day * LicenseCore.DAY_MS
        }
        return Calendar.getInstance().apply {
            clear(); set(u.get(Calendar.YEAR), u.get(Calendar.MONTH), u.get(Calendar.DAY_OF_MONTH), 0, 0, 0)
        }.timeInMillis
    }

    fun startOfDay(t: Long): Long = Calendar.getInstance().apply {
        timeInMillis = t; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    fun endOfDay(t: Long): Long = startOfDay(t) + LicenseCore.DAY_MS - 1

    fun day(t: Long): String = SimpleDateFormat("dd/MM/yyyy", Locale("pt", "BR")).format(Date(t))
    fun dayTime(t: Long): String = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale("pt", "BR")).format(Date(t))
}
