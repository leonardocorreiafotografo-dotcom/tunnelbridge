package com.tunnelbridge

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue

data class HostInfo(val session: Session, val qrText: String)
data class SeenClient(val device: String, val ip: String, val lastSeen: Long, val info: String)
data class HostStats(val activeTcp: Int = 0, val activeUdp: Int = 0, val totalConnections: Long = 0,
                     val bytesUp: Long = 0, val bytesDown: Long = 0)
data class ClientStats(val txPackets: Long = 0, val txBytes: Long = 0, val rxPackets: Long = 0, val rxBytes: Long = 0)

/** Estado compartilhado entre serviços e interface (mesmo processo). */
object AppState {
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    val logs = MutableStateFlow<List<String>>(emptyList())

    // ---- Aparelho A (gateway)
    val hostRunning = MutableStateFlow(false)
    val hostInfo = MutableStateFlow<HostInfo?>(null)
    val hostClients = MutableStateFlow<Map<String, SeenClient>>(emptyMap())
    val hostInbox = MutableStateFlow<List<String>>(emptyList())
    val hostStats = MutableStateFlow(HostStats())
    /** Mensagens do A para o B, entregues no próximo heartbeat do B. */
    val outbox = ConcurrentLinkedQueue<String>()

    // ---- Aparelho B (cliente)
    val clientRunning = MutableStateFlow(false)
    val clientConnected = MutableStateFlow(false)
    val clientStatus = MutableStateFlow("Desconectado")
    val clientHostIp = MutableStateFlow<String?>(null)
    val clientSession = MutableStateFlow<Session?>(null)
    /** Código de acesso digitado no B e identificação fixa deste aparelho. */
    val clientCode = MutableStateFlow("")
    @Volatile var deviceId: String = ""
    val clientAccess = MutableStateFlow<String?>(null)
    val clientStats = MutableStateFlow(ClientStats())
    val clientApps = MutableStateFlow<List<String>>(emptyList())
    val clientInbox = MutableStateFlow<List<String>>(emptyList())

    fun now(): String = synchronized(fmt) { fmt.format(Date()) }

    fun log(msg: String) {
        Log.i("TunnelBridge", msg)
        val line = "${now()}  $msg"
        logs.update { (listOf(line) + it).take(300) }
    }

    fun hostInboxAdd(s: String) = hostInbox.update { (listOf("${now()}  $s") + it).take(100) }
    fun clientInboxAdd(s: String) = clientInbox.update { (listOf("${now()}  $s") + it).take(100) }
}
