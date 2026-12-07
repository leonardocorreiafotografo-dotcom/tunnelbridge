package com.tunnelnet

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
/** to/fromId vazios = mensagem de grupo (todo mundo vê). to preenchido = chat privado
 * (deviceId do destinatário, ou "base"); só quem mandou (fromId) e quem recebeu (to) veem. */
data class ChatMsg(val id: Int, val from: String, val text: String, val time: Long,
                   val photoId: String? = null, val kind: String = "text", val uid: String = "",
                   val to: String = "", val fromId: String = "")
/** Aparelho do grupo visto pela malha Bluetooth (lat/lon só se ele compartilha a posição). */
data class MeshMember(val id: String, val name: String, val base: Boolean, val tag: String, val lastSeen: Long, val hops: Int,
                      val lat: Double?, val lon: Double?, val acc: Int?, val locAt: Long)
data class MeshStats(val neighbors: Int = 0, val members: Int = 0, val relayed: Int = 0, val relayedBytes: Long = 0, val stored: Int = 0)
/** Aparelho do grupo no radar: rssi = sinal Wi-Fi até a Base (dBm) ou null se não há dado. */
data class Peer(val id: String, val name: String, val rssi: Int?, val online: Boolean)
data class PhotoReq(val id: String, val bytes: ByteArray)

/** Estado compartilhado entre serviços e interface (mesmo processo). */
object AppState {
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val hm = SimpleDateFormat("HH:mm", Locale.US)

    val logs = MutableStateFlow<List<String>>(emptyList())

    /** Aba que a tela do Cliente deve abrir ao voltar do mini navegador (a barra de abas
     * fica visível lá também; isso lembra qual aba a pessoa tocou). Lido uma vez e limpo. */
    var pendingClientTab: MainTab? = null

    // ---- Base (A)
    val hostRunning = MutableStateFlow(false)
    val hostInfo = MutableStateFlow<HostInfo?>(null)
    val hostStats = MutableStateFlow(HostStats())
    val devices = MutableStateFlow<Map<String, DeviceView>>(emptyMap())
    val chat = MutableStateFlow<List<ChatMsg>>(emptyList())
    val dataAlert = MutableStateFlow(false)
    /** Soma de todos os aparelhos conectados hoje (reseta à meia-noite) — pra manter o
     * consumo parecido com o de um único celular, não de uma rede inteira. */
    val dailyUsedBytes = MutableStateFlow(0L)
    /** true quando o limite diário foi atingido e a Base foi parada automaticamente. */
    val dailyCapHit = MutableStateFlow(false)
    /** Fotos do chat guardadas na Base: id -> bytes JPEG. */
    val photos = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
    /** Latência (ms) do último /ping por aparelho, para o localizador de aproximação. */
    val pingMs = MutableStateFlow<Map<String, Long>>(emptyMap())
    /** Sinal Wi-Fi (dBm) que cada aparelho reporta até a Base. */
    val rssi = MutableStateFlow<Map<String, Int>>(emptyMap())
    /** Pedidos de "tocar aparelho" pendentes: deviceId -> true. */
    val ringQueue = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    val hostNotice = MutableStateFlow<String?>(null)

    // ---- Malha Bluetooth
    val meshOn = MutableStateFlow(false)
    val meshMembers = MutableStateFlow<Map<String, MeshMember>>(emptyMap())
    /** Sinal Bluetooth (dBm) de quem está ao alcance direto: etiqueta -> dBm. */
    val meshRssi = MutableStateFlow<Map<String, Int>>(emptyMap())
    val meshNeighbors = MutableStateFlow(0)
    val meshStats = MutableStateFlow(MeshStats())
    val meshError = MutableStateFlow<String?>(null)
    /** Mensagens recebidas só pela malha (aparelho B sem Wi-Fi da Base). */
    val meshChat = MutableStateFlow<List<ChatMsg>>(emptyList())
    val meshPhotos = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
    val myLoc = MutableStateFlow<android.location.Location?>(null)
    @Volatile var appVisible = false
    /** A Base chama isto a cada mensagem nova do chat dela (para espelhar na malha). */
    @Volatile var chatHook: ((ChatMsg) -> Unit)? = null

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
        Log.i("TunnelNet", msg)
        val line = "${now()}  $msg"
        logs.update { (listOf(line) + it).take(300) }
    }

    private val rnd = java.security.SecureRandom()
    /** Identificador de mensagem (8 bytes em hexadecimal): o mesmo vale no Wi-Fi e na malha, para não repetir. */
    fun newUid(): String = ByteArray(8).also { rnd.nextBytes(it) }.joinToString("") { "%02x".format(it) }
    fun validUid(u: String) = u.length == 16 && u.all { it in '0'..'9' || it in 'a'..'f' }

    @Synchronized
    fun addChat(from: String, text: String, photoId: String? = null, kind: String = "text",
                uid: String = "", fromMesh: Boolean = false, to: String = "", fromId: String = ""): ChatMsg {
        if (validUid(uid)) chat.value.firstOrNull { it.uid == uid }?.let { return it }
        val u = if (validUid(uid)) uid else newUid()
        val m = ChatMsg((chat.value.lastOrNull()?.id ?: 0) + 1, from.take(60), text.take(2000), System.currentTimeMillis(), photoId, kind, u, to.take(60), fromId.take(60))
        chat.value = (chat.value + m).takeLast(200)
        if (!fromMesh) try { chatHook?.invoke(m) } catch (_: Exception) { }
        return m
    }

    /** Quais dessas mensagens o aparelho `viewerId` pode ver: de grupo (sem destinatário), ou
     * um chat privado do qual ele é remetente ou destinatário. "base" é o id da própria Base. */
    fun visibleTo(msgs: List<ChatMsg>, viewerId: String): List<ChatMsg> =
        msgs.filter { it.to.isEmpty() || it.to == viewerId || it.fromId == viewerId }

    /** Mensagem do aparelho B vinda da malha (ou enviada por ele mesmo pela malha). */
    @Synchronized
    fun addMeshLocal(uid: String, from: String, text: String, kind: String, photo: ByteArray?) {
        if (meshChat.value.any { it.uid == uid }) return
        var pid: String? = null
        if (photo != null) { pid = "m$uid"; meshPhotos[pid] = photo }
        meshChat.value = (meshChat.value + ChatMsg(0, from.take(60), text.take(2000), System.currentTimeMillis(), pid, kind, uid)).takeLast(200)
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
        fresh.filter { it.kind == "buzz" && it.from != deviceName && nowMs - it.time < 15_000 }.forEach { Alerts.buzzOnce(it.uid) }
        clientChat.value = (clientChat.value + fresh).takeLast(200)
        clientLastChat = fresh.last().id
    }
}
