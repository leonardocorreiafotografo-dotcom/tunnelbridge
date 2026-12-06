package com.tunnelbridge.mesh

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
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
import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelUuid
import com.tunnelbridge.AppState
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Transporte Bluetooth LE da malha. Cada aparelho:
 *  - anuncia o serviço da malha (com uma etiqueta que muda a cada 10 min) e abre um servidor GATT para receber;
 *  - procura vizinhos com o mesmo serviço e, quando tem algo a entregar, conecta, escreve os pacotes e desconecta.
 * Não há pareamento Bluetooth. Os pacotes são cifrados pela camada de cima; aqui só se leva bytes.
 */
@SuppressLint("MissingPermission")
class MeshTransport(private val ctx: Context) {
    companion object {
        val SERVICE: UUID = UUID.fromString("7b1d0a50-5c3e-4b8e-9d2a-54424d455348")
        val RX: UUID = UUID.fromString("7b1d0a51-5c3e-4b8e-9d2a-54424d455348")
        const val MFR_ID = 0xFFFF
        const val MAX_SEND = 48 * 1024
        const val MAX_RECV_PER_LINK = 256 * 1024
        private const val TAG_ROTATE_MS = 10 * 60_000L
        private const val TICK_MS = 1500L
        private const val CONNECT_TIMEOUT_MS = 20_000L
    }

    private class Nb(var rssi: Double, var tag: String, var seen: Long) {
        var lastTry = 0L
        var fails = 0
    }

    private class Conn(val addr: String, val ents: List<PacketStore.Entry>, val payload: ByteArray) {
        var off = 0
        var chunk = 20
        var ok = false
        var done = false
        var gatt: BluetoothGatt? = null
    }

    private val rnd = SecureRandom()
    private val thread = HandlerThread("mesh-ble").also { it.start() }
    private val h = Handler(thread.looper)

    private var adapter: BluetoothAdapter? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var scanner: BluetoothLeScanner? = null
    private var server: BluetoothGattServer? = null

    private val nbs = ConcurrentHashMap<String, Nb>()
    private val sent = ConcurrentHashMap<String, MutableSet<String>>()
    private val readers = ConcurrentHashMap<String, FrameReader>()
    private val recvBytes = ConcurrentHashMap<String, Int>()

    @Volatile var tag: String = ""
        private set
    @Volatile private var running = false
    @Volatile private var up = false
    @Volatile private var busy = false
    private var tagSince = 0L
    private var current: Conn? = null

    // ------------------------------------------------------------ ciclo de vida

    fun start() {
        if (running) return
        running = true
        h.post { tick() }
    }

    fun stop() {
        running = false
        h.post {
            teardown()
            AppState.meshRssi.value = emptyMap()
        }
    }

    fun kick() { if (running) h.post { connectNext() } }

    private fun bluetoothOn(): Boolean {
        val bm = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        adapter = bm?.adapter
        return adapter?.isEnabled == true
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
            srv.addService(svc)
            server = srv
        } catch (e: Exception) {
            AppState.log("mesh: gatt ${e.message}")
            AppState.meshError.value = "ble.nogatt"
            return
        }
        advertiser = ad.bluetoothLeAdvertiser
        scanner = ad.bluetoothLeScanner
        if (advertiser == null) AppState.meshError.value = "ble.noadv" else AppState.meshError.value = null
        advertise()
        try {
            val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE)).build()
            val st = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED).build()
            scanner?.startScan(listOf(filter), st, scanCb)
        } catch (e: Exception) {
            AppState.log("mesh: scan ${e.message}")
        }
        up = true
    }

    private fun teardown() {
        up = false
        try { scanner?.stopScan(scanCb) } catch (_: Exception) { }
        try { advertiser?.stopAdvertising(advCb) } catch (_: Exception) { }
        try { current?.gatt?.disconnect(); current?.gatt?.close() } catch (_: Exception) { }
        current = null; busy = false
        try { server?.close() } catch (_: Exception) { }
        server = null; scanner = null; advertiser = null
        nbs.clear(); sent.clear(); readers.clear(); recvBytes.clear()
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
        try { adv.startAdvertising(settings, data, advCb) } catch (e: Exception) { AppState.log("mesh: adv ${e.message}") }
    }

    private val advCb = object : AdvertiseCallback() {
        override fun onStartFailure(errorCode: Int) {
            AppState.log("mesh: anúncio falhou ($errorCode)")
            if (errorCode == ADVERTISE_FAILED_FEATURE_UNSUPPORTED) AppState.meshError.value = "ble.noadv"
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
        }
    }

    // ------------------------------------------------------------ servidor GATT (recebe)

    private val serverCb = object : BluetoothGattServerCallback() {
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                readers.remove(device.address); recvBytes.remove(device.address)
            }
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
                    val r = readers.getOrPut(addr) { FrameReader() }
                    r.feed(value).forEach { MeshManager.onFrame(it) }
                }
            }
            if (responseNeeded) {
                try { server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value) } catch (_: Exception) { }
            }
        }
    }

    // ------------------------------------------------------------ ciclo periódico e envio

    private fun tick() {
        if (!running) return
        try {
            val on = bluetoothOn()
            if (on && !up) bringUp()
            if (!on && up) { teardown(); AppState.meshError.value = "bt.off" }
            if (!on) AppState.meshError.value = "bt.off"
            if (up) {
                val now = System.currentTimeMillis()
                if (now - tagSince > TAG_ROTATE_MS) { newTag(); advertise(); MeshManager.presenceNow() }
                nbs.entries.removeAll { now - it.value.seen > 30_000 }
                sent.keys.removeAll { it !in nbs.keys }
                val live = nbs.values.filter { now - it.seen < 12_000 }
                AppState.meshNeighbors.value = live.size
                AppState.meshRssi.value = live.filter { it.tag.isNotEmpty() }.associate { it.tag to it.rssi.toInt() }
                connectNext()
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
            if (ents.isEmpty()) continue
            val out = java.io.ByteArrayOutputStream()
            val used = ArrayList<PacketStore.Entry>()
            for (e in ents) {
                if (out.size() + e.bytes.size + 2 > MAX_SEND) break
                out.write(FrameReader.frame(e.bytes)); used.add(e)
            }
            if (used.isEmpty()) continue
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
            sent[c.addr]?.addAll(c.ents.map { it.packet.idHex })
            MeshManager.onSent(c.ents)
            nb?.fails = 0
        } else nb?.let { it.fails = minOf(it.fails + 1, 6) }
        if (current === c) current = null
        busy = false
        if (ok) h.postDelayed({ connectNext() }, 400)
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
                val ch = gatt.getService(SERVICE)?.getCharacteristic(RX)
                if (status != BluetoothGatt.GATT_SUCCESS || ch == null) { finish(c, false); return@post }
                writeNext(c, gatt, ch)
            }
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
            finish(c, true)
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
