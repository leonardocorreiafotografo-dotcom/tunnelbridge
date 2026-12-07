package com.tunnelnet.mesh

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelUuid
import com.tunnelnet.AppState
import java.security.SecureRandom
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Transporte Bluetooth LE da malha. Cada aparelho:
 *  - anuncia o serviço e abre um servidor GATT com duas características: RX (o outro ESCREVE aqui)
 *    e TX (este aparelho NOTIFICA o outro aqui);
 *  - procura vizinhos e, ao conectar para entregar, também ASSINA o TX e recebe de volta na MESMA
 *    conexão. Assim a troca é de mão dupla mesmo quando um dos aparelhos não consegue anunciar
 *    (muitos Android não têm o modo de anúncio BLE): quem anuncia é achado, quem não anuncia conecta
 *    e, nessa conexão, envia E recebe.
 * Não há pareamento Bluetooth. Os pacotes são cifrados pela camada de cima; aqui só se leva bytes.
 */
@SuppressLint("MissingPermission")
class MeshTransport(private val ctx: Context) {
    companion object {
        val SERVICE: UUID = UUID.fromString("7b1d0a50-5c3e-4b8e-9d2a-54424d455348")
        val RX: UUID = UUID.fromString("7b1d0a51-5c3e-4b8e-9d2a-54424d455348")
        val TX: UUID = UUID.fromString("7b1d0a52-5c3e-4b8e-9d2a-54424d455348")
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        const val MFR_ID = 0xFFFF
        const val MAX_SEND = 48 * 1024
        const val MAX_RECV_PER_LINK = 256 * 1024
        private const val TAG_ROTATE_MS = 10 * 60_000L
        private const val TICK_MS = 1500L
        private const val CONNECT_TIMEOUT_MS = 20_000L
        /** Depois que o Bluetooth religa, o Android leva um instante para aceitar busca e anúncio BLE. */
        private const val BT_SETTLE_MS = 1200L
        /** Reinicia a busca de tempos em tempos: o Android rebaixa buscas muito longas e às vezes a para sem avisar. */
        private const val SCAN_REFRESH_MS = 5 * 60_000L
        private const val RETRY_MS = 4000L
        /** O Android ignora (sem avisar) quem inicia busca mais de 5 vezes em 30 s: nunca reiniciamos antes disso. */
        private const val SCAN_MIN_GAP_MS = 8000L
    }

    private class Nb(var rssi: Double, var tag: String, var seen: Long) {
        var lastTry = 0L
        var fails = 0
    }

    /** Conexão que ESTE aparelho abriu num vizinho: escreve no RX dele e recebe pelo TX dele. */
    private class Conn(val addr: String, val ents: List<PacketStore.Entry>, val payload: ByteArray) {
        var off = 0
        var chunk = 20
        var ok = false
        var done = false
        var gatt: BluetoothGatt? = null
        var rx: BluetoothGattCharacteristic? = null
        val reader = FrameReader()
    }

    /** Fila de notificações para um cliente que assinou o nosso TX (empurramos pacotes a ele). */
    private class Sub(val device: BluetoothDevice) {
        var mtu = 20
        val queue = ArrayDeque<ByteArray>()
        var inFlight = false
        val sent = java.util.Collections.synchronizedSet(HashSet<String>())
    }

    private val rnd = SecureRandom()
    private val thread = HandlerThread("mesh-ble").also { it.start() }
    private val h = Handler(thread.looper)

    private var adapter: BluetoothAdapter? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var scanner: BluetoothLeScanner? = null
    private var server: BluetoothGattServer? = null
    private var txChar: BluetoothGattCharacteristic? = null

    private val nbs = ConcurrentHashMap<String, Nb>()
    private val sent = ConcurrentHashMap<String, MutableSet<String>>()
    private val recvBytes = ConcurrentHashMap<String, Int>()
    private val serverReaders = ConcurrentHashMap<String, FrameReader>()
    private val subs = ConcurrentHashMap<String, Sub>()

    @Volatile var tag: String = ""
        private set
    @Volatile private var running = false
    @Volatile private var up = false
    @Volatile private var busy = false
    // Saúde real de cada parte: "up" só diz que tentamos subir; estes dizem se o Android aceitou.
    @Volatile private var scanOk = false
    @Volatile private var advOk = false
    @Volatile private var advUnsupported = false
    @Volatile private var gattOk = false
    private var scanStartedAt = 0L
    private var advTriedAt = 0L
    private var upAt = 0L
    private var btOnAt = 0L
    private var receiverOn = false
    private var tagSince = 0L
    private var current: Conn? = null

    // ------------------------------------------------------------ ciclo de vida

    fun start() {
        if (running) return
        running = true
        try {
            androidx.core.content.ContextCompat.registerReceiver(
                ctx, btReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
                androidx.core.content.ContextCompat.RECEIVER_EXPORTED,
            )
            receiverOn = true
        } catch (e: Exception) { AppState.log("mesh: receiver ${e.message}") }
        h.post { tick() }
    }

    fun stop() {
        running = false
        if (receiverOn) { try { ctx.unregisterReceiver(btReceiver) } catch (_: Exception) { }; receiverOn = false }
        h.post {
            teardown()
            AppState.meshRssi.value = emptyMap()
            publishOnline()
        }
    }

    /** Derruba e sobe de novo tudo (busca, anúncio, servidor). Usado ao voltar para o app se algo não estiver no ar. */
    fun refresh(force: Boolean = false) {
        if (!running) return
        h.post {
            if (force || !isOnline()) { teardown(); if (bluetoothOn()) bringUp() }
            else {
                if (System.currentTimeMillis() - scanStartedAt > 30_000L) restartScan()
                if (!advOk && !advUnsupported) advertise()
            }
            publishOnline()
        }
    }

    /** Bluetooth desligou/ligou: reage na hora, sem esperar o ciclo. */
    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> h.post {
                    teardown(); AppState.meshError.value = "bt.off"; publishOnline()
                }
                BluetoothAdapter.STATE_ON -> {
                    btOnAt = System.currentTimeMillis()
                    h.postDelayed({
                        if (running && bluetoothOn()) {
                            teardown(); bringUp(); publishOnline()
                            AppState.log("mesh: Bluetooth religado, malha de volta")
                        }
                    }, BT_SETTLE_MS)
                }
            }
        }
    }

    /** Online de verdade: Bluetooth ligado, servidor aceito pelo Android e busca rodando. */
    fun isOnline(): Boolean = running && up && gattOk && scanOk && adapter?.isEnabled == true

    private fun publishOnline() {
        AppState.meshOnline.value = isOnline()
    }

    fun kick() { if (running) h.post { connectNext(); pushToAllSubs() } }

    private fun bluetoothOn(): Boolean {
        val bm = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        adapter = bm?.adapter
        return adapter?.isEnabled == true && adapter?.state == BluetoothAdapter.STATE_ON
    }

    private fun bringUp() {
        if (up) return
        val bm = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val ad = adapter ?: return
        newTag()
        try {
            val srv = bm.openGattServer(ctx, serverCb)
            if (srv == null) { AppState.meshError.value = "ble.nogatt"; return }
            val svc = BluetoothGattService(SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
            svc.addCharacteristic(
                BluetoothGattCharacteristic(
                    RX,
                    BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
                    BluetoothGattCharacteristic.PERMISSION_WRITE,
                ),
            )
            val tx = BluetoothGattCharacteristic(
                TX, BluetoothGattCharacteristic.PROPERTY_NOTIFY, BluetoothGattCharacteristic.PERMISSION_READ,
            )
            tx.addDescriptor(
                BluetoothGattDescriptor(CCCD, BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE),
            )
            svc.addCharacteristic(tx)
            txChar = tx
            gattOk = false
            server = srv
            if (!srv.addService(svc)) { AppState.log("mesh: serviço GATT recusado"); try { srv.close() } catch (_: Exception) { }; server = null; return }
        } catch (e: Exception) {
            AppState.log("mesh: gatt ${e.message}")
            AppState.meshError.value = "ble.nogatt"
            return
        }
        advertiser = ad.bluetoothLeAdvertiser
        scanner = ad.bluetoothLeScanner
        if (advertiser == null) AppState.meshError.value = "ble.noadv" else AppState.meshError.value = null
        advUnsupported = advertiser == null
        advertise()
        up = true
        upAt = System.currentTimeMillis()
        startScan()
        // voltou: anuncia presença já, para os outros nos verem sem esperar o ciclo
        MeshManager.onLinkUp()
    }

    private fun startScan() {
        val sc = scanner ?: adapter?.bluetoothLeScanner?.also { scanner = it } ?: run { scanOk = false; return }
        scanStartedAt = System.currentTimeMillis()
        try {
            val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE)).build()
            val st = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED).build()
            sc.startScan(listOf(filter), st, scanCb)
            scanOk = true // se o Android recusar, onScanFailed põe false e o ciclo tenta de novo
        } catch (e: Exception) {
            scanOk = false
            AppState.log("mesh: scan ${e.message}")
        }
    }

    private fun restartScan() {
        try { scanner?.stopScan(scanCb) } catch (_: Exception) { }
        startScan()
    }

    private fun teardown() {
        up = false; scanOk = false; advOk = false; gattOk = false
        try { scanner?.stopScan(scanCb) } catch (_: Exception) { }
        try { advertiser?.stopAdvertising(advCb) } catch (_: Exception) { }
        try { current?.gatt?.disconnect(); current?.gatt?.close() } catch (_: Exception) { }
        current = null; busy = false
        try { server?.close() } catch (_: Exception) { }
        server = null; scanner = null; advertiser = null; txChar = null
        nbs.clear(); sent.clear(); recvBytes.clear(); serverReaders.clear(); subs.clear()
        AppState.meshNeighbors.value = 0
    }

    // ------------------------------------------------------------ anúncio

    private fun newTag() {
        val b = ByteArray(4).also { rnd.nextBytes(it) }
        tag = b.joinToString("") { "%02x".format(it) }
        tagSince = System.currentTimeMillis()
    }

    private fun tagBytes(): ByteArray = ByteArray(4) { tag.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private fun advertise() {
        val adv = advertiser ?: return
        try { adv.stopAdvertising(advCb) } catch (_: Exception) { }
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(true).setTimeout(0).build()
        val data = AdvertiseData.Builder().setIncludeDeviceName(false)
            .addServiceUuid(ParcelUuid(SERVICE))
            .addManufacturerData(MFR_ID, tagBytes()).build()
        advTriedAt = System.currentTimeMillis()
        try { adv.startAdvertising(settings, data, advCb) } catch (e: Exception) { advOk = false; AppState.log("mesh: adv ${e.message}") }
    }

    private val advCb = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) { advOk = true }
        override fun onStartFailure(errorCode: Int) {
            advOk = false
            AppState.log("mesh: anúncio falhou ($errorCode)")
            if (errorCode == ADVERTISE_FAILED_FEATURE_UNSUPPORTED) { advUnsupported = true; AppState.meshError.value = "ble.noadv" }
            // ALREADY_STARTED (3) quer dizer que já está anunciando
            if (errorCode == ADVERTISE_FAILED_ALREADY_STARTED) advOk = true
        }
    }

    // ------------------------------------------------------------ procura de vizinhos

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, r: ScanResult) {
            val addr = r.device?.address ?: return
            val md = r.scanRecord?.getManufacturerSpecificData(MFR_ID)
            val t = if (md != null && md.size == 4) md.joinToString("") { "%02x".format(it) } else ""
            if (t.isNotEmpty() && t == tag) return
            val now = System.currentTimeMillis()
            val nb = nbs[addr]
            if (nb == null) nbs[addr] = Nb(r.rssi.toDouble(), t, now)
            else { nb.rssi = nb.rssi * 0.7 + r.rssi * 0.3; if (t.isNotEmpty()) nb.tag = t; nb.seen = now }
        }

        override fun onScanFailed(errorCode: Int) {
            AppState.log("mesh: busca falhou ($errorCode)")
            // ALREADY_STARTED (1) não é falha real
            if (errorCode != SCAN_FAILED_ALREADY_STARTED) scanOk = false
        }
    }

    // ------------------------------------------------------------ servidor GATT (recebe e NOTIFICA de volta)

    private val serverCb = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService?) {
            gattOk = status == BluetoothGatt.GATT_SUCCESS
            if (!gattOk) AppState.log("mesh: serviço GATT falhou ($status)")
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                serverReaders.remove(device.address); recvBytes.remove(device.address); subs.remove(device.address)
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            subs[device.address]?.mtu = (mtu - 3).coerceIn(20, 512)
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice, requestId: Int, characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?,
        ) {
            val addr = device.address
            if (characteristic.uuid == RX && value != null && !preparedWrite) {
                val total = (recvBytes[addr] ?: 0) + value.size
                if (total <= MAX_RECV_PER_LINK) {
                    recvBytes[addr] = total
                    val r = serverReaders.getOrPut(addr) { FrameReader() }
                    r.feed(value).forEach { MeshManager.onFrame(it) }
                }
                // alguém nos escreveu: provavelmente quer trocar — empurramos o que temos pra ele também
                h.post { pushTo(subs.getOrPut(addr) { Sub(device) }) }
            }
            if (responseNeeded) {
                try { server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value) } catch (_: Exception) { }
            }
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?,
        ) {
            if (descriptor.uuid == CCCD) {
                val enable = value != null && value.isNotEmpty() && value[0].toInt() != 0
                if (enable) h.post { pushTo(subs.getOrPut(device.address) { Sub(device) }) }
                else subs.remove(device.address)
            }
            if (responseNeeded) {
                try { server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value) } catch (_: Exception) { }
            }
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            h.post {
                val s = subs[device.address] ?: return@post
                s.inFlight = false
                pumpSub(s)
            }
        }
    }

    /** Empurra para um cliente (que nos achou e conectou) os pacotes que ele ainda não viu. */
    private fun pushTo(s: Sub) {
        if (!up) return
        val ents = MeshManager.pending(HashSet(s.sent))
        if (ents.isEmpty()) return
        val out = java.io.ByteArrayOutputStream()
        val used = ArrayList<PacketStore.Entry>()
        for (e in ents) {
            if (out.size() + e.bytes.size + 2 > MAX_SEND) break
            out.write(FrameReader.frame(e.bytes)); used.add(e)
        }
        if (used.isEmpty()) return
        val data = out.toByteArray()
        val chunk = s.mtu.coerceIn(20, 512)
        var off = 0
        while (off < data.size) {
            val n = minOf(chunk, data.size - off)
            s.queue.add(data.copyOfRange(off, off + n)); off += n
        }
        used.forEach { s.sent.add(it.packet.idHex) }
        MeshManager.onSent(used)
        pumpSub(s)
    }

    @Suppress("DEPRECATION")
    private fun pumpSub(s: Sub) {
        if (s.inFlight) return
        val tx = txChar ?: return
        val srv = server ?: return
        val chunk = s.queue.poll() ?: return
        s.inFlight = true
        try {
            tx.value = chunk
            val ok = srv.notifyCharacteristicChanged(s.device, tx, false)
            if (!ok) { s.inFlight = false }
        } catch (_: Exception) { s.inFlight = false }
    }

    private fun pushToAllSubs() { subs.values.forEach { pushTo(it) } }

    // ------------------------------------------------------------ ciclo periódico e envio

    private fun tick() {
        if (!running) return
        try {
            val on = bluetoothOn()
            val now = System.currentTimeMillis()
            if (on && !up && now - btOnAt > BT_SETTLE_MS) bringUp()
            if (!on && up) teardown()
            if (!on) AppState.meshError.value = "bt.off"
            else if (AppState.meshError.value == "bt.off") AppState.meshError.value = null
            if (up) {
                // Vigia: se o Android recusou alguma parte, tenta de novo em vez de ficar "no ar" sem funcionar.
                if (server == null || (!gattOk && now - upAt > RETRY_MS)) { teardown(); bringUp() }
                if (!scanOk && now - scanStartedAt > SCAN_MIN_GAP_MS) restartScan()
                else if (now - scanStartedAt > SCAN_REFRESH_MS) restartScan()
                if (!advOk && !advUnsupported && now - advTriedAt > RETRY_MS) advertise()
            }
            publishOnline()
            if (up) {
                if (now - tagSince > TAG_ROTATE_MS) { newTag(); advertise(); MeshManager.presenceNow() }
                nbs.entries.removeAll { now - it.value.seen > 30_000 }
                sent.keys.removeAll { it !in nbs.keys }
                val live = nbs.values.filter { now - it.seen < 12_000 }
                AppState.meshNeighbors.value = live.size + subs.size
                AppState.meshRssi.value = live.filter { it.tag.isNotEmpty() }.associate { it.tag to it.rssi.toInt() }
                connectNext()
                pushToAllSubs()
            }
        } catch (e: Exception) {
            AppState.log("mesh: tick ${e.message}")
        }
        h.postDelayed({ tick() }, TICK_MS)
    }

    private fun connectNext() {
        if (!running || !up || busy) return
        val now = System.currentTimeMillis()
        val order = nbs.entries.filter { now - it.value.seen < 10_000 }
            .filter { now - it.value.lastTry > minOf(8_000L * (1 + it.value.fails), 60_000L) }
            .sortedBy { it.value.lastTry }
        for ((addr, nb) in order) {
            val done = sent.getOrPut(addr) { java.util.Collections.synchronizedSet(HashSet()) }
            val ents = MeshManager.pending(HashSet(done))
            // conecta se houver algo a enviar OU se ainda não trocou com este vizinho (para receber dele)
            val out = java.io.ByteArrayOutputStream()
            val used = ArrayList<PacketStore.Entry>()
            for (e in ents) {
                if (out.size() + e.bytes.size + 2 > MAX_SEND) break
                out.write(FrameReader.frame(e.bytes)); used.add(e)
            }
            nb.lastTry = now
            val c = Conn(addr, used, out.toByteArray())
            current = c; busy = true
            try {
                val dev = adapter!!.getRemoteDevice(addr)
                c.gatt = dev.connectGatt(ctx, false, clientCb(c), BluetoothDevice.TRANSPORT_LE)
                h.postDelayed({ if (!c.done) finish(c, false) }, CONNECT_TIMEOUT_MS)
            } catch (e: Exception) {
                finish(c, false)
            }
            return
        }
    }

    private fun finish(c: Conn, ok: Boolean) {
        if (c.done) return
        c.done = true
        try { c.gatt?.disconnect() } catch (_: Exception) { }
        try { c.gatt?.close() } catch (_: Exception) { }
        val nb = nbs[c.addr]
        if (ok) {
            if (c.ents.isNotEmpty()) {
                sent.getOrPut(c.addr) { java.util.Collections.synchronizedSet(HashSet()) }.addAll(c.ents.map { it.packet.idHex })
                MeshManager.onSent(c.ents)
            }
            nb?.fails = 0
        } else nb?.let { it.fails = minOf(it.fails + 1, 6) }
        if (current === c) current = null
        busy = false
        if (ok) h.postDelayed({ connectNext() }, 300)
    }

    private fun clientCb(c: Conn) = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            h.post {
                if (c.done) return@post
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    try { gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) } catch (_: Exception) { }
                    val asked = try { gatt.requestMtu(247) } catch (_: Exception) { false }
                    if (!asked) gatt.discoverServices()
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    finish(c, c.ok)
                }
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            h.post {
                if (c.done) return@post
                if (status == BluetoothGatt.GATT_SUCCESS) c.chunk = (mtu - 3).coerceIn(20, 244)
                gatt.discoverServices()
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            h.post {
                if (c.done) return@post
                val svc = gatt.getService(SERVICE)
                val rx = svc?.getCharacteristic(RX)
                if (status != BluetoothGatt.GATT_SUCCESS || rx == null) { finish(c, false); return@post }
                c.rx = rx
                // assina o TX do vizinho para RECEBER as mensagens dele nesta mesma conexão
                val tx = svc.getCharacteristic(TX)
                val cccd = tx?.getDescriptor(CCCD)
                if (tx != null && cccd != null) {
                    try {
                        gatt.setCharacteristicNotification(tx, true)
                        @Suppress("DEPRECATION")
                        run { cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE; gatt.writeDescriptor(cccd) }
                    } catch (_: Exception) { writeNext(c, gatt, rx) }
                } else {
                    writeNext(c, gatt, rx)
                }
            }
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            h.post {
                if (c.done) return@post
                // notificações ligadas; agora envia o que temos (se houver)
                writeNext(c, gatt, c.rx ?: return@post)
            }
        }

        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (characteristic.uuid != TX) return
            val v = characteristic.value ?: return
            h.post { c.reader.feed(v).forEach { MeshManager.onFrame(it) } }
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            h.post {
                if (c.done) return@post
                if (status != BluetoothGatt.GATT_SUCCESS) { finish(c, false); return@post }
                writeNext(c, gatt, characteristic)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun writeNext(c: Conn, gatt: BluetoothGatt, ch: BluetoothGattCharacteristic) {
        if (c.off >= c.payload.size) {
            c.ok = true
            // não fecha na hora: dá um tempo para receber as notificações do vizinho
            if (c.payload.isEmpty()) h.postDelayed({ finish(c, true) }, 2500)
            else h.postDelayed({ finish(c, true) }, 1500)
            return
        }
        val n = minOf(c.chunk, c.payload.size - c.off)
        ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        ch.value = c.payload.copyOfRange(c.off, c.off + n)
        c.off += n
        val ok = try { gatt.writeCharacteristic(ch) } catch (_: Exception) { false }
        if (!ok) finish(c, false)
    }
}
