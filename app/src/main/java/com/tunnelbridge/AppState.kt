package com.tunnelbridge

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class HostInfo(val session: Session, val qrText: String)
data class HostStats(val activeTcp: Int = 0, val activeUdp: Int = 0, val totalConnections: Long = 0,
                     val bytesUp: Long = 0, val bytesDown: Long = 0)
data class DeviceView(val deviceId: String, val name: String, val ip: String, val since: Long,
                      val lastSeen: Long, val up: Long, val down: Long)
data class ClientStats(val txPackets: Long = 0, val txBytes: Long = 0, val rxPackets: Long = 0, val rxBytes: Long = 0)
data class ChatMsg(val id: Int, val from: String, val text: String, val time: Long,
                   val photoId: String? = null, val kind: String = "text")
/** Aparelho do grupo no radar: rssi = sinal Wi-Fi até a Base (dBm) ou null se não há dado. */
data class Peer(val id: String, val name: String, val rssi: Int?, val online: Boolean)
data class PhotoReq(val id: String, val bytes: ByteArray)

/** Estado compartilhado entre serviços e interface (mesmo processo). */
object AppState {
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val hm = SimpleDateFormat("HH:mm", Locale.US)

    val logs = MutableStateFlow<List<String>>(emptyList())

    // ---- Base (A)
    val hostRunning = MutableStateFlow(false)
    val hostInfo = MutableStateFlow<HostInfo?>(null)
    val hostStats = MutableStateFlow(HostStats())
    val devices = MutableStateFlow<Map<String, DeviceView>>(emptyMap())
    val chat = MutableStateFlow<List<ChatMsg>>(emptyList())
    val dataAlert = MutableStateFlow(false)
    /** Fotos do chat guardadas na Base: id -> bytes JPEG. */
    val photos = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
    /** Latência (ms) do último /ping por aparelho, para o localizador de aproximação. */
    val pingMs = MutableStateFlow<Map<String, Long>>(emptyMap())
    /** Sinal Wi-Fi (dBm) que cada aparelho reporta até a Base. */
    val rssi = MutableStateFlow<Map<String, Int>>(emptyMap())
    /** Pedidos de "tocar aparelho" pendentes: deviceId -> true. */
    val ringQueue = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    val hostNotice = MutableStateFlow<String?>(null)
    /** Trava de segurança: com a VPN da Base pedida e fora do ar, a Base não repassa tráfego (evita vazar pela rede do local). */
    @Volatile var blockOutbound = false

    // ---- Cliente
    val clientRunning = MutableStateFlow(false)
    val clientConnected = MutableStateFlow(false)
    val clientStatus = MutableStateFlow("")
    val clientHostIp = MutableStateFlow<String?>(null)
    val clientSince = MutableStateFlow<Long?>(null)
    val clientSession = MutableStateFlow<Session?>(null)
    val clientStats = MutableStateFlow(ClientStats())
    val clientChat = MutableStateFlow<List<ChatMsg>>(emptyList())
    val clientRtt = MutableStateFlow(-1L)
    val clientPeers = MutableStateFlow<List<Peer>>(emptyList())
    @Volatile var deviceName: String = ""
    @Volatile var clientLastChat = 0
    @Volatile var clientEpoch = 0L
    @Volatile var deviceId: String = ""

    fun now(): String = synchronized(fmt) { fmt.format(Date()) }
    fun hhmm(ms: Long): String = synchronized(hm) { hm.format(Date(ms)) }

    fun log(msg: String) {
        Log.i("TunnelBridge", msg)
        val line = "${now()}  $msg"
        logs.update { (listOf(line) + it).take(300) }
    }

    @Synchronized
    fun addChat(from: String, text: String, photoId: String? = null, kind: String = "text"): ChatMsg {
        val m = ChatMsg((chat.value.lastOrNull()?.id ?: 0) + 1, from.take(60), text.take(2000), System.currentTimeMillis(), photoId, kind)
        chat.value = (chat.value + m).takeLast(200)
        return m
    }

    fun chatSince(id: Int): List<ChatMsg> = chat.value.filter { it.id > id }

    /** Junta mensagens recebidas da Base. Se a Base reiniciou (epoch novo), recomeça a lista. */
    @Synchronized
    fun mergeClientChat(epoch: Long, msgs: List<ChatMsg>) {
        if (epoch == 0L) return
        if (epoch != clientEpoch) {
            clientEpoch = epoch
            clientLastChat = 0
            clientChat.value = emptyList()
            return
        }
        val fresh = msgs.filter { it.id > clientLastChat }.sortedBy { it.id }
        if (fresh.isEmpty()) return
        val nowMs = System.currentTimeMillis()
        if (fresh.any { it.kind == "buzz" && it.from != deviceName && nowMs - it.time < 15_000 }) Alerts.buzz()
        clientChat.value = (clientChat.value + fresh).takeLast(200)
        clientLastChat = fresh.last().id
    }
}
