package com.tunnelnet

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.security.PrivateKey
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.spec.SecretKeySpec

/** Membro do grupo como este aparelho o conhece (guardado, pra mostrar o "último visto"). */
data class GroupMember(
    val id: String,
    val name: String,
    val pub: String = "",
    val lastSeen: Long = 0L,
    val base: Boolean = false,
    val lat: Double? = null,
    val lon: Double? = null,
    val acc: Int? = null,
    val locAt: Long = 0L,
    val hops: Int = -1,
    val tag: String = "",
)

/** O que a Base do grupo anuncia (pela malha cifrada do grupo) para os membros conectarem na internet dela. */
data class BaseAnnounce(val id: String, val name: String, val ips: List<String>, val socks: Int, val ctl: Int,
                        val used: Int, val max: Int, val at: Long)

/**
 * O grupo deste aparelho. Qualquer membro cria um grupo (chave aleatória + QR de convite) ou entra
 * lendo o QR de alguém. A chave do grupo cifra a malha do grupo, o canal Wi-Fi com a Base e o
 * túnel de internet. Membro é grátis; Base é um papel que qualquer membro pode assumir.
 */
object Group {
    const val ONLINE_MS = 90_000L

    private var prefs: SharedPreferences? = null
    val current = MutableStateFlow<GroupInvite?>(null)
    val members = MutableStateFlow<Map<String, GroupMember>>(emptyMap())
    val bases = MutableStateFlow<Map<String, BaseAnnounce>>(emptyMap())
    private var lastSave = 0L

    @Synchronized
    fun init(ctx: Context) {
        if (prefs != null) return
        val p = ctx.applicationContext.getSharedPreferences("tb_group", Context.MODE_PRIVATE)
        prefs = p
        val id = p.getString("id", null)
        val key = p.getString("key", null)
        if (!id.isNullOrBlank() && !key.isNullOrBlank()) current.value = GroupInvite(id, key, p.getString("name", "Grupo") ?: "Grupo")
        members.value = try {
            val a = JSONArray(p.getString("members", "[]"))
            (0 until a.length()).associate {
                val o = a.getJSONObject(it)
                val m = GroupMember(
                    o.getString("id"), o.optString("n"), o.optString("pk"), o.optLong("ls"), false,
                    if (o.has("la")) o.getDouble("la") else null, if (o.has("lo")) o.getDouble("lo") else null,
                    if (o.has("ac")) o.getInt("ac") else null, o.optLong("lt"),
                )
                m.id to m
            }
        } catch (_: Exception) { emptyMap() }
        Identity.init(ctx)
    }

    fun has(): Boolean = current.value != null
    fun key(): String = current.value?.key ?: ""
    fun id(): String = current.value?.id ?: ""
    fun name(): String = current.value?.name ?: ""
    fun qrText(): String = current.value?.let { GroupQr.build(it.id, it.key, it.name) } ?: ""

    @Synchronized
    fun create(name: String) {
        set(GroupInvite(randomToken(12), randomToken(32), name.trim().ifBlank { "Meu grupo" }.take(40)))
    }

    @Synchronized
    fun join(inv: GroupInvite) {
        if (inv.id == id() && inv.key == key()) return
        set(inv.copy(legacyBase = null))
    }

    @Synchronized
    fun rename(name: String) { current.value?.let { set(it.copy(name = name.trim().ifBlank { it.name }.take(40)), keepMembers = true) } }

    @Synchronized
    fun leave() {
        prefs?.edit()?.clear()?.apply()
        current.value = null
        members.value = emptyMap()
        bases.value = emptyMap()
        ChatStore.clearGroup()
    }

    private fun set(g: GroupInvite, keepMembers: Boolean = false) {
        val e = prefs?.edit()
        if (e != null) {
            e.putString("id", g.id).putString("key", g.key).putString("name", g.name)
            if (!keepMembers) e.remove("members")
            e.apply()
        }
        if (!keepMembers) { members.value = emptyMap(); bases.value = emptyMap(); ChatStore.clearGroup() }
        current.value = g
        try { com.tunnelnet.mesh.MeshManager.onGroupChanged() } catch (_: Exception) { }
    }

    fun isOnline(m: GroupMember, now: Long = System.currentTimeMillis()) = now - m.lastSeen < ONLINE_MS

    /** Presença de um membro (pela malha do grupo, ou pelo Wi-Fi da Base). */
    @Synchronized
    fun onPresence(id: String, name: String, pub: String?, base: Boolean, lat: Double?, lon: Double?, acc: Int?,
                   hops: Int = -1, tag: String = "", now: Long = System.currentTimeMillis()) {
        if (id.isBlank() || id == AppState.deviceId || !has()) return
        val old = members.value[id]
        val m = GroupMember(
            id = id, name = name.ifBlank { old?.name ?: "?" }.take(40), pub = pub?.takeIf { it.isNotBlank() } ?: old?.pub ?: "",
            lastSeen = now, base = base,
            lat = lat ?: old?.lat, lon = lon ?: old?.lon, acc = if (lat != null) acc else old?.acc,
            locAt = if (lat != null && lon != null) now else old?.locAt ?: 0L,
            hops = if (hops >= 0) hops else old?.hops ?: -1, tag = tag.ifBlank { if (hops == 0) "" else old?.tag ?: "" },
        )
        members.value = members.value + (id to m)
        if (pub != null && pub.isNotBlank() && pub != old?.pub) Identity.onNewKey(id)
        if (!base) bases.value = bases.value - id
        saveSoon(now)
    }

    /** Sinal de vida vindo do Wi-Fi da Base (não traz posição nem chave). */
    fun touch(id: String, name: String, base: Boolean = false) {
        val old = members.value[id]
        onPresence(id, name.ifBlank { old?.name ?: "" }, null, base || (old?.base == true && System.currentTimeMillis() - (old?.lastSeen ?: 0L) < ONLINE_MS), null, null, null)
    }

    fun onBaseAnnounce(b: BaseAnnounce) { if (b.id != AppState.deviceId) bases.value = bases.value + (b.id to b) }

    /** A Base ativa do grupo (outra que não eu), se alguma foi vista há pouco. */
    fun activeBase(now: Long = System.currentTimeMillis()): GroupMember? =
        members.value.values.filter { it.base && now - it.lastSeen < ONLINE_MS }.maxByOrNull { it.lastSeen }

    private fun saveSoon(now: Long) {
        if (now - lastSave < 30_000) return
        lastSave = now
        save()
    }

    @Synchronized
    fun save() {
        val a = JSONArray()
        members.value.values.sortedByDescending { it.lastSeen }.take(60).forEach { m ->
            val o = JSONObject().put("id", m.id).put("n", m.name).put("pk", m.pub).put("ls", m.lastSeen).put("lt", m.locAt)
            if (m.lat != null && m.lon != null) { o.put("la", m.lat); o.put("lo", m.lon) }
            m.acc?.let { o.put("ac", it) }
            a.put(o)
        }
        prefs?.edit()?.putString("members", a.toString())?.apply()
    }
}

/** Par de chaves deste aparelho para a conversa privada de ponta a ponta. */
object Identity {
    private var priv: PrivateKey? = null
    @Volatile var pub: String = ""
        private set
    private val cache = ConcurrentHashMap<String, Pair<String, SecretKeySpec>>()
    /** Envelopes que chegaram antes da chave de quem mandou (tentados de novo quando ela chegar). */
    private val pending = ConcurrentHashMap<String, MutableList<() -> Unit>>()

    @Synchronized
    fun init(ctx: Context) {
        if (priv != null) return
        Vault.init(ctx)
        val p = ctx.applicationContext.getSharedPreferences("tb_id", Context.MODE_PRIVATE)
        val stored = p.getString("priv", null)?.let { s -> try { Vault.open(Base64.getDecoder().decode(s)) } catch (_: Exception) { null } }
        val pk = stored?.let { E2E.privFromBytes(it) }
        val pubS = p.getString("pub", null)
        if (pk != null && !pubS.isNullOrBlank()) { priv = pk; pub = pubS; return }
        val kp = E2E.newKeyPair()
        priv = kp.private
        pub = E2E.pubToString(kp.public)
        p.edit().putString("priv", Base64.getEncoder().encodeToString(Vault.seal(E2E.privToBytes(kp.private))))
            .putString("pub", pub).apply()
    }

    fun keyFor(peerId: String): SecretKeySpec? {
        val m = Group.members.value[peerId] ?: return null
        if (m.pub.isBlank()) return null
        cache[peerId]?.let { (p, k) -> if (p == m.pub) return k }
        val mine = priv ?: return null
        val theirs = E2E.pubFromString(m.pub) ?: return null
        val k = E2E.pairKey(mine, theirs, AppState.deviceId, peerId)
        cache[peerId] = m.pub to k
        return k
    }

    fun canTalk(peerId: String) = keyFor(peerId) != null

    fun later(peerId: String, retry: () -> Unit) {
        val l = pending.getOrPut(peerId) { mutableListOf() }
        synchronized(l) { if (l.size < 50) l.add(retry) }
    }

    fun onNewKey(peerId: String) {
        cache.remove(peerId)
        val l = pending.remove(peerId) ?: return
        synchronized(l) { l.forEach { try { it() } catch (_: Exception) { } } }
    }
}
