package com.tunnelnet

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Histórico guardado no aparelho, cifrado pelo [Vault]:
 *  - conversa do grupo: só as últimas 24 h (o resto é apagado sozinho);
 *  - conversas privadas: tudo, até a pessoa tocar em "Excluir conversa".
 * Sobrevive a fechar o app, reiniciar o celular e atualizar o app.
 */
object ChatStore {
    val group = MutableStateFlow<List<ChatMsg>>(emptyList())
    val privates = MutableStateFlow<Map<String, List<ChatMsg>>>(emptyMap())
    /** Não lidas: "" = conversa do grupo; senão, id do membro. */
    val unread = MutableStateFlow<Map<String, Int>>(emptyMap())
    /** Conversa aberta na tela agora (não conta como não lida). */
    @Volatile var openChat: String? = null

    private var dir: File? = null
    private val io = Executors.newSingleThreadScheduledExecutor()
    @Volatile private var dirtyG = false
    @Volatile private var dirtyP = false

    @Synchronized
    fun init(ctx: Context) {
        if (dir != null) return
        Vault.init(ctx)
        val d = File(ctx.filesDir, "chat").apply { mkdirs() }
        File(d, "ph").mkdirs()
        dir = d
        group.value = ChatRetention.pruneGroup(readList(File(d, "g.bin")), System.currentTimeMillis())
        privates.value = try {
            val o = Vault.readFile(File(d, "p.bin"))?.let { JSONObject(String(it, Charsets.UTF_8)) } ?: JSONObject()
            o.keys().asSequence().associateWith { k -> fromJson(o.getJSONArray(k)) }.filterValues { it.isNotEmpty() }
        } catch (_: Exception) { emptyMap() }
        unread.value = try {
            val p = ctx.getSharedPreferences("tb_unread", Context.MODE_PRIVATE)
            p.all.mapNotNull { (k, v) -> (v as? Int)?.let { k to it } }.toMap()
        } catch (_: Exception) { emptyMap() }
        unreadPrefs = ctx.getSharedPreferences("tb_unread", Context.MODE_PRIVATE)
        io.scheduleWithFixedDelay({ try { flush(); prune() } catch (_: Exception) { } }, 5, 5, TimeUnit.SECONDS)
    }

    private var unreadPrefs: android.content.SharedPreferences? = null

    private fun toJson(l: List<ChatMsg>): JSONArray {
        val a = JSONArray()
        l.forEach { m ->
            a.put(JSONObject().put("f", m.from).put("x", m.text).put("t", m.time).put("k", m.kind).put("u", m.uid)
                .put("to", m.to).put("fi", m.fromId).apply { m.photoId?.let { put("p", it) } })
        }
        return a
    }

    private fun fromJson(a: JSONArray): List<ChatMsg> = (0 until a.length()).map {
        val o = a.getJSONObject(it)
        ChatMsg(it + 1, o.optString("f"), o.optString("x"), o.optLong("t"), o.optString("p").ifBlank { null },
            o.optString("k", "text"), o.optString("u"), o.optString("to"), o.optString("fi"))
    }

    private fun readList(f: File): List<ChatMsg> = try {
        Vault.readFile(f)?.let { fromJson(JSONArray(String(it, Charsets.UTF_8))) } ?: emptyList()
    } catch (_: Exception) { emptyList() }

    @Synchronized
    fun addGroup(m: ChatMsg): Boolean {
        val cur = group.value
        val next = ChatRetention.merge(cur, m)
        if (next === cur) return false
        group.value = ChatRetention.pruneGroup(next, System.currentTimeMillis())
        dirtyG = true
        if (m.fromId != AppState.deviceId) bump("")
        return true
    }

    @Synchronized
    fun addPrivate(peer: String, m: ChatMsg): Boolean {
        val cur = privates.value[peer] ?: emptyList()
        val next = ChatRetention.merge(cur, m)
        if (next === cur) return false
        privates.value = privates.value + (peer to ChatRetention.prunePrivate(next))
        dirtyP = true
        if (m.fromId != AppState.deviceId) bump(peer)
        return true
    }

    /** Exclusão permanente de uma conversa privada (só deste aparelho). */
    @Synchronized
    fun deletePrivate(peer: String) {
        privates.value = privates.value - peer
        dirtyP = true
        markRead(peer)
        flush()
    }

    @Synchronized
    fun clearGroup() {
        group.value = emptyList()
        dirtyG = true
        markRead("")
        dir?.let { d -> File(d, "ph").listFiles()?.forEach { it.delete() } }
    }

    private fun bump(k: String) {
        if (openChat == k && AppState.appVisible) return
        unread.value = unread.value + (k to ((unread.value[k] ?: 0) + 1))
        unreadPrefs?.edit()?.putInt(k, unread.value[k] ?: 0)?.apply()
    }

    fun markRead(k: String) {
        if ((unread.value[k] ?: 0) == 0) return
        unread.value = unread.value - k
        unreadPrefs?.edit()?.remove(k)?.apply()
    }

    // ---- fotos do grupo (somem junto com a mensagem, depois de 24 h)

    fun putPhoto(id: String, bytes: ByteArray) {
        val d = dir ?: return
        io.execute { try { Vault.writeFile(File(File(d, "ph"), safe(id)), bytes) } catch (_: Exception) { } }
    }

    fun photo(id: String): ByteArray? = dir?.let { Vault.readFile(File(File(it, "ph"), safe(id))) }

    private fun safe(id: String) = id.filter { it.isLetterOrDigit() }.take(40)

    // ---- disco

    @Synchronized
    fun flush() {
        val d = dir ?: return
        if (dirtyG) { dirtyG = false; Vault.writeFile(File(d, "g.bin"), toJson(group.value).toString().toByteArray(Charsets.UTF_8)) }
        if (dirtyP) {
            dirtyP = false
            val o = JSONObject()
            privates.value.forEach { (k, v) -> o.put(k, toJson(v)) }
            Vault.writeFile(File(d, "p.bin"), o.toString().toByteArray(Charsets.UTF_8))
        }
    }

    @Synchronized
    fun prune() {
        val now = System.currentTimeMillis()
        val cur = group.value
        val next = ChatRetention.pruneGroup(cur, now)
        if (next.size != cur.size) {
            group.value = next
            dirtyG = true
            val keep = next.mapNotNull { it.photoId }.map { safe(it) }.toSet()
            dir?.let { d -> File(d, "ph").listFiles()?.filter { it.name !in keep }?.forEach { it.delete() } }
        }
    }
}
