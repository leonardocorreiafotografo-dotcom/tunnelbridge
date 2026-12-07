package com.tunnelnet.license

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings
import com.tunnelnet.AppState
import com.tunnelnet.host.Pairing
import com.tunnelnet.t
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

/** Licença deste aparelho Base. start = 0 enquanto não foi tocado "Iniciar" pela primeira vez. */
data class ActiveLicense(val serial: Int, val nights: Int, val maxClients: Int,
                         val activatedAt: Long, val start: Long, val end: Long, val chatLimit: Int = maxClients)

/** Código gerado pelo criador (histórico local). */
data class IssuedLicense(val serial: Int, val name: String, val deviceId: String, val nights: Int,
                         val deadlineDays: Int, val created: Long, val code: String, val maxClients: Int,
                         val chatLimit: Int = maxClients)

/**
 * Regras:
 * - licença só para a Base, feita para o ID do aparelho, ativação única;
 * - a contagem começa no primeiro "Iniciar" e corre sem parar: N noites = N × 24 h;
 * - teste grátis: 1 hora, 1 aparelho conectado, 50 MB, uma única vez por aparelho
 *   (o controle definitivo por servidor fica para a próxima etapa).
 */
object LicenseManager {
    /** Teto de aparelhos usando a internet da Base ao mesmo tempo (regra do app: até 3 membros). */
    const val MAX_NET = 3
    const val HOUR = 3_600_000L
    const val TRIAL_MS = HOUR
    const val TRIAL_BYTES = 50L * 1024 * 1024
    const val TRIAL_CLIENTS = 1
    const val CREATOR_CLIENTS = 10
    const val CREATOR_CHAT = 30

    private var prefs: SharedPreferences? = null
    lateinit var deviceId: String
        private set

    val active = MutableStateFlow<ActiveLicense?>(null)
    val issued = MutableStateFlow<List<IssuedLicense>>(emptyList())
    val trialStart = MutableStateFlow(0L)
    val trialEnded = MutableStateFlow(false)
    val trialBytes = MutableStateFlow(0L)
    @Volatile private var creatorKey: PrivateKey? = null

    @SuppressLint("HardwareIds")
    @Synchronized
    fun init(ctx: Context) {
        if (prefs != null) return
        val p = ctx.applicationContext.getSharedPreferences("tb_license", Context.MODE_PRIVATE)
        prefs = p
        val raw = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID) ?: "sem-id"
        deviceId = LicenseCore.deviceIdFrom(raw)
        active.value = p.getString("active2", null)?.let {
            try {
                val o = JSONObject(it)
                val max = o.getInt("max")
                ActiveLicense(o.getInt("serial"), o.getInt("nights"), max,
                    o.getLong("activatedAt"), o.getLong("start"), o.getLong("end"), o.optInt("chat", max))
            } catch (_: Exception) { null }
        }
        trialStart.value = p.getLong("trialStart", 0L)
        trialEnded.value = p.getBoolean("trialEnded", false)
        trialBytes.value = p.getLong("trialBytes", 0L)
        issued.value = loadIssued(p)
        val app = ctx.applicationContext
        // Membros do grupo usam a Base de graça para conversar; a internet vai para no máximo 3 por vez.
        Pairing.limitProvider = { Pairing.MAX_MEMBERS }
        Pairing.netLimitProvider = { minOf(MAX_NET, maxClients(app)) }
        Telemetry.pingInstalledOnce(app, deviceId)
    }

    // ---------------------------------------------------------------- hora confiável

    fun now(): Long {
        val p = prefs
        val offset = p?.getLong("netOffset", 0L) ?: 0L
        val hasNet = p?.getBoolean("hasNet", false) ?: false
        val cur = System.currentTimeMillis() + if (hasNet) offset else 0L
        val high = p?.getLong("highWater", 0L) ?: 0L
        val n = maxOf(cur, high)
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

    enum class LState { NONE, PENDING, ACTIVE, EXPIRED }
    enum class Mode { CREATOR, LICENSE, TRIAL, NONE }

    fun licenseState(at: Long = now()): LState {
        val a = active.value ?: return LState.NONE
        return when {
            a.start == 0L -> LState.PENDING
            at > a.end -> LState.EXPIRED
            else -> LState.ACTIVE
        }
    }

    fun isCreator(ctx: Context) = ctx.getSharedPreferences("tb", Context.MODE_PRIVATE).getBoolean("creator_ok", false)

    fun trialAvailable() = trialStart.value == 0L && !trialEnded.value

    fun trialActive(at: Long = now()) = trialStart.value > 0L && !trialEnded.value &&
        at < trialStart.value + TRIAL_MS && trialBytes.value < TRIAL_BYTES

    fun mode(ctx: Context): Mode {
        if (isCreator(ctx)) return Mode.CREATOR
        val st = licenseState()
        if (st == LState.PENDING || st == LState.ACTIVE) return Mode.LICENSE
        if (trialActive()) return Mode.TRIAL
        return Mode.NONE
    }

    /** Quantos aparelhos usam a internet da Base ao mesmo tempo (além da Base). */
    fun maxClients(ctx: Context): Int = when (mode(ctx)) {
        Mode.CREATOR -> CREATOR_CLIENTS
        Mode.LICENSE -> active.value?.maxClients ?: 0
        Mode.TRIAL -> TRIAL_CLIENTS
        Mode.NONE -> 0
    }

    /** Quantos aparelhos no total podem entrar no grupo/chat (pode ser maior que maxClients). */
    fun chatLimit(ctx: Context): Int = when (mode(ctx)) {
        Mode.CREATOR -> CREATOR_CHAT
        Mode.LICENSE -> active.value?.chatLimit ?: 0
        Mode.TRIAL -> TRIAL_CLIENTS
        Mode.NONE -> 0
    }

    /** Chamado ao tocar "Iniciar": começa a contagem de uma licença ativada e ainda parada. */
    @Synchronized
    fun prepareHostStart(ctx: Context): Mode {
        if (!isCreator(ctx) && licenseState() == LState.PENDING) {
            val a = active.value!!
            val s = now()
            val n = a.copy(start = s, end = s + a.nights * 24L * HOUR)
            saveActive(n)
            AppState.log(t("log.lic.started", dayTime(n.end)))
        }
        return mode(ctx)
    }

    private fun saveActive(a: ActiveLicense) {
        prefs?.edit()?.putString("active2", JSONObject().put("serial", a.serial).put("nights", a.nights)
            .put("max", a.maxClients).put("chat", a.chatLimit).put("activatedAt", a.activatedAt).put("start", a.start)
            .put("end", a.end).toString())?.apply()
        active.value = a
    }

    // ---------------------------------------------------------------- teste grátis

    @Synchronized
    fun startTrial(): Boolean {
        if (!trialAvailable()) return false
        val s = now()
        prefs?.edit()?.putLong("trialStart", s)?.apply()
        trialStart.value = s
        AppState.log(t("log.trial.started"))
        Telemetry.trialStarted(deviceId)
        return true
    }

    fun endTrial() {
        if (trialEnded.value) return
        prefs?.edit()?.putBoolean("trialEnded", true)?.apply()
        trialEnded.value = true
        Telemetry.trialEnded(deviceId)
    }

    fun setTrialBytes(b: Long) {
        trialBytes.value = b
        prefs?.edit()?.putLong("trialBytes", b)?.apply()
    }

    // ---------------------------------------------------------------- ativação

    fun extractCode(text: String): String {
        val compact = text.replace(Regex("\\s"), "")
        return Regex("TBL2[A-Za-z2-7]{128}", RegexOption.IGNORE_CASE).find(compact)?.value ?: text
    }

    fun extractDeviceId(text: String): String {
        val m = Regex("\\b([A-Z2-7]{5})-?([A-Z2-7]{5})\\b").findAll(text.uppercase()).lastOrNull()
        return m?.let { it.groupValues[1] + it.groupValues[2] } ?: LicenseCore.normalize(text)
    }

    fun check(code: String): Pair<LicenseCore.License?, String?> {
        val l = LicenseCore.parse(extractCode(code)) ?: return null to t("lic.err.invalid")
        if (l.deviceId() != deviceId) return null to t("lic.err.otherDevice")
        if (usedSerials().contains(l.serial)) return null to t("lic.err.used")
        if (now() > activateBy(l)) return null to t("lic.err.deadline", day(activateBy(l)))
        return l to null
    }

    fun activateBy(l: LicenseCore.License): Long = endOfDay(dayToLocal(l.issueDay + l.deadlineDays))

    /** Ativa o código (fica parado até o primeiro "Iniciar"). Retorna null se ok ou a mensagem de erro. */
    @Synchronized
    fun activate(code: String): String? {
        val (l, err) = check(code)
        if (l == null) return err
        val st = licenseState()
        if (st == LState.PENDING || st == LState.ACTIVE) return t("lic.err.hasActive")
        val used = usedSerials() + l.serial
        prefs?.edit()?.putString("used", JSONArray(used.toList()).toString())?.apply()
        saveActive(ActiveLicense(l.serial, l.nights, l.maxClients, now(), 0L, 0L, l.chatLimit))
        AppState.log(t("log.lic.activated", l.nights, l.maxClients))
        return null
    }

    private fun usedSerials(): Set<Int> = try {
        val a = JSONArray(prefs?.getString("used", "[]") ?: "[]")
        (0 until a.length()).map { a.getInt(it) }.toSet()
    } catch (_: Exception) { emptySet() }

    // ---------------------------------------------------------------- gerador (criador)

    fun creatorUnlocked() = creatorKey != null

    fun unlockGenerator(password: String): Boolean = try {
        val blob = prefs?.getString("creatorKeyBlob", null)
        creatorKey = if (blob != null) LicenseCore.unlockFrom(blob, password) else LicenseCore.unlock(password)
        true
    } catch (_: Exception) { false }

    /** Troca a senha do criador: recifra a chave de assinatura (que está aberta) com a nova senha e
     *  guarda o novo hash. Precisa do gerador já destravado. Retorna true se deu certo. */
    fun changeCreatorPassword(newPassword: String): Boolean {
        val key = creatorKey ?: return false
        if (newPassword.trim().length < 4) return false
        return try {
            val blob = LicenseCore.encryptPrivateKey(key, newPassword)
            prefs?.edit()?.putString("creatorKeyBlob", blob)?.apply()
            com.tunnelnet.Creator.setPasswordHash(newPassword)
            true
        } catch (_: Exception) { false }
    }

    @Synchronized
    fun generate(name: String, friendDeviceId: String, nights: Int, deadlineDays: Int, maxClients: Int, chatLimit: Int = maxClients): IssuedLicense {
        val key = creatorKey ?: throw IllegalStateException(t("gen.err.locked"))
        if (LicenseCore.decodeDeviceId(friendDeviceId) == null) throw IllegalArgumentException(t("gen.err.id"))
        var serial: Int
        do { serial = SecureRandom().nextInt() } while (issued.value.any { it.serial == serial })
        val cur = now()
        val localAsUtc = cur + TimeZone.getDefault().getOffset(cur)
        val code = LicenseCore.generate(key, friendDeviceId, serial, nights, localAsUtc, deadlineDays, maxClients, chatLimit)
        val item = IssuedLicense(serial, name.trim().ifBlank { "-" }, LicenseCore.normalize(friendDeviceId),
            nights, deadlineDays, cur, code, maxClients, chatLimit)
        saveIssued(listOf(item) + issued.value)
        return item
    }

    fun deleteIssued(serial: Int) = saveIssued(issued.value.filter { it.serial != serial })

    private fun saveIssued(list: List<IssuedLicense>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("serial", it.serial).put("name", it.name).put("deviceId", it.deviceId)
                .put("nights", it.nights).put("deadlineDays", it.deadlineDays).put("created", it.created)
                .put("code", it.code).put("max", it.maxClients).put("chat", it.chatLimit))
        }
        prefs?.edit()?.putString("issued2", arr.toString())?.apply()
        issued.value = list
    }

    private fun loadIssued(p: SharedPreferences): List<IssuedLicense> = try {
        val a = JSONArray(p.getString("issued2", "[]"))
        (0 until a.length()).map {
            val o = a.getJSONObject(it)
            val max = o.optInt("max", 4)
            IssuedLicense(o.getInt("serial"), o.optString("name"), o.getString("deviceId"), o.getInt("nights"),
                o.getInt("deadlineDays"), o.getLong("created"), o.getString("code"), max, o.optInt("chat", max))
        }
    } catch (_: Exception) { emptyList() }

    // ---------------------------------------------------------------- datas

    private fun dayToLocal(day: Int): Long {
        val u = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            timeInMillis = LicenseCore.EPOCH_MS + day * LicenseCore.DAY_MS
        }
        return Calendar.getInstance().apply {
            clear(); set(u.get(Calendar.YEAR), u.get(Calendar.MONTH), u.get(Calendar.DAY_OF_MONTH), 0, 0, 0)
        }.timeInMillis
    }

    fun startOfDay(ms: Long): Long = Calendar.getInstance().apply {
        timeInMillis = ms; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    fun endOfDay(ms: Long): Long = startOfDay(ms) + LicenseCore.DAY_MS - 1

    fun day(ms: Long): String = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date(ms))
    fun dayTime(ms: Long): String = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date(ms))
}
