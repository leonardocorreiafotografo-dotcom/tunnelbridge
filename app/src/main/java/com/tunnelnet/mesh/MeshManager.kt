package com.tunnelnet.mesh

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.tunnelnet.Alerts
import com.tunnelnet.AppState
import com.tunnelnet.MeshMember
import com.tunnelnet.MeshStats
import com.tunnelnet.Notif
import com.tunnelnet.client.ControlClient
import com.tunnelnet.host.Pairing
import com.tunnelnet.t
import java.util.concurrent.Executors

/**
 * Cérebro da malha: cifra e abre mensagens, decide o que repassar (com limites), junta a malha ao chat
 * e ao radar do app e cuida da posição (GPS). O Bluetooth fica em [MeshTransport].
 */
@SuppressLint("MissingPermission")
object MeshManager {
    private var app: Context? = null
    private var crypto: MeshCrypto? = null
    private var cryptoKey = ""
    private val store = PacketStore()
    private var transport: MeshTransport? = null
    private val work = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var active = false
    /** "base" enquanto este aparelho está compartilhando a internet (é a Base do grupo); senão "client". */
    val role: String get() = if (AppState.hostRunning.value) "base" else "client"
    private var anonId = ""
    private var anonDay = -1L
    private var lastAnon = 0L

    private var relayedMsgs = 0
    private var relayedBytes = 0L
    private var budgetDay = 0L
    private var lastPres = 0L
    private var lastNotif = 0L
    private var lastUpd = System.currentTimeMillis() - 5 * 3600_000L

    // ------------------------------------------------------------ malha social (fora do grupo)

    /** Chave pública fixa (não é um segredo de grupo): qualquer app consegue ler, serve só pra
     * fechar o mural social pra quem não tem o app instalado. */
    private val socialCrypto by lazy { MeshCrypto(Mesh.SOCIAL_KEY) }
    /** Pseudônimo gerado à parte do deviceId real, pra não ligar a malha social ao grupo da pessoa. */
    private var socialId = ""
    private var lastSocPres = 0L

    // ------------------------------------------------------------ configuração (guardada em "tb")

    private fun prefs() = app?.getSharedPreferences("tb", Context.MODE_PRIVATE)
    /** 0 = sempre, 1 = só carregando. */
    fun mode(): Int = prefs()?.getInt("meshMode", 0) ?: 0
    fun limitMb(): Int = prefs()?.getInt("meshLimitMb", 20) ?: 20
    /** 0 = desligada, 1 = só ver minha posição, 2 = compartilhar com o grupo. */
    fun locMode(): Int = prefs()?.getInt("meshLoc", 2) ?: 2
    fun setLocMode(m: Int) { prefs()?.edit()?.putInt("meshLoc", m)?.apply(); if (active) main.post { updateLocation() } }
    fun setMode(m: Int) { prefs()?.edit()?.putInt("meshMode", m)?.apply() }
    fun setLimitMb(mb: Int) { prefs()?.edit()?.putInt("meshLimitMb", mb)?.apply() }
    fun consented(): Boolean = prefs()?.getBoolean("meshConsent", false) ?: false
    fun setConsented() { prefs()?.edit()?.putBoolean("meshConsent", true)?.apply() }
    fun wantedOn(): Boolean = prefs()?.getBoolean("meshOn", true) ?: true
    fun wantedRole(): String = prefs()?.getString("meshRole", "client") ?: "client"
    fun setWanted(on: Boolean, role: String) { prefs()?.edit()?.putBoolean("meshOn", on)?.putString("meshRole", role)?.apply() }

    /** Declaração de maior de idade (só isso, sem verificação real) pra acessar a malha social. */
    fun socialAgeOk(): Boolean = prefs()?.getBoolean("social18", false) ?: false
    fun setSocialAgeOk() { prefs()?.edit()?.putBoolean("social18", true)?.apply() }
    fun socialOn(): Boolean = socialAgeOk() && (prefs()?.getBoolean("socialOn", false) ?: false)
    fun setSocialOn(on: Boolean) { prefs()?.edit()?.putBoolean("socialOn", on)?.apply() }
    fun mySocialId(): String = socialId

    fun init(ctx: Context) {
        if (app != null) return
        app = ctx.applicationContext
        com.tunnelnet.AppInit.ensure(ctx)
        socialId = prefs()?.getString("socialId", null)
            ?: AppState.newUid().also { id -> prefs()?.edit()?.putString("socialId", id)?.apply() }
        // A Base espelha o chat dela na malha (e a malha no chat dela).
        AppState.chatHook = { m -> work.execute { mirrorFromBase(m) } }
    }

    // ------------------------------------------------------------ ligar e desligar

    fun start(ctx: Context, @Suppress("UNUSED_PARAMETER") role: String = "client") {
        init(ctx)
        if (active) return
        active = true
        budgetDay = System.currentTimeMillis() / 86_400_000L
        refreshKey()
        val tr = MeshTransport(ctx.applicationContext)
        transport = tr
        tr.start()
        AppState.meshOn.value = true
        AppState.log(t("log.mesh.on"))
        main.post { updateLocation(); loop() }
    }

    fun stop() {
        if (!active) return
        active = false
        transport?.stop()
        transport = null
        stopLocation()
        AppState.meshOn.value = false
        AppState.meshOnline.value = false
        AppState.meshMembers.value = emptyMap()
        AppState.meshNeighbors.value = 0
        AppState.log(t("log.mesh.off"))
    }

    fun isActive() = active

    /** O Bluetooth acabou de subir (ou voltar): anuncia tudo na hora, sem esperar os intervalos. */
    fun onLinkUp() {
        if (!active) return
        lastPres = 0L; lastAnon = 0L; lastSocPres = 0L
        main.post {
            presenceNow()
            anonPresenceNow(System.currentTimeMillis())
            if (socialOn()) socialPresenceNow()
        }
    }

    /** Chamado ao abrir/voltar ao app: se a malha não estiver no ar de verdade, refaz a conexão já. */
    fun ensureNow(ctx: Context) {
        init(ctx)
        if (!wantedOn() || com.tunnelnet.MeshPerms.btMissing(ctx).isNotEmpty()) return
        if (!active) { MeshService.start(ctx, "client"); return }
        transport?.refresh()
        onLinkUp()
    }

    private fun refreshKey() {
        val k = com.tunnelnet.Group.key()
        if (k == cryptoKey) return
        cryptoKey = k
        crypto = if (k.isBlank()) null else MeshCrypto(k)
        if (k.isBlank()) AppState.log(t("log.mesh.nokey"))
        else { lastPres = 0L; if (active) presenceNow() } // novo grupo: reanuncia na hora
    }

    /** Chamado quando o grupo muda (criar/entrar): garante que a malha pegue a chave nova e reanuncie já. */
    fun onGroupChanged() {
        if (!active) return
        work.execute { refreshKey() }
        main.post { presenceNow() }
    }

    /** Roda a cada poucos segundos na thread principal: presença, limpeza, notificação. */
    private fun loop() {
        if (!active) return
        val now = System.currentTimeMillis()
        refreshKey()
        if (now - lastPres > 8_000) presenceNow()
        if (socialOn() && now - lastSocPres > 20_000) socialPresenceNow()
        if (now - lastAnon > 30_000) anonPresenceNow(now)
        AppState.anonPeers.value = AppState.anonPeers.value.filterValues { now - it.lastSeen < 3 * 60_000L }
        // membros: junta o sinal Bluetooth de quem está ao alcance direto
        AppState.meshMembers.value = AppState.meshMembers.value.filterValues { now - it.lastSeen < 10 * 60_000L }
        AppState.socialMembers.value = AppState.socialMembers.value.filterValues { now - it.lastSeen < 10 * 60_000L }
        val day = now / 86_400_000L
        if (day != budgetDay) { budgetDay = day; relayedBytes = 0; relayedMsgs = 0 }
        AppState.meshStats.value = MeshStats(
            neighbors = AppState.meshNeighbors.value,
            members = AppState.meshMembers.value.size,
            relayed = relayedMsgs, relayedBytes = relayedBytes, stored = store.size(),
        )
        if (now - lastNotif > 10_000) { lastNotif = now; updateNotification() }
        if (now - lastUpd > 6 * 3600_000L) { lastUpd = now; app?.let { c -> work.execute { com.tunnelnet.Updater.backgroundCheck(c) } } }
        main.postDelayed({ loop() }, 3000)
    }

    private fun updateNotification() {
        val c = app ?: return
        val s = AppState.meshStats.value
        val stop = Intent(c, MeshService::class.java).setAction(MeshService.ACTION_STOP)
        Notif.update(c, Notif.ID_MESH, Notif.build(c, t("mesh.notif.title"), t("mesh.notif.text", s.neighbors, s.members, s.relayed), stop))
    }

    // ------------------------------------------------------------ envio

    private fun myName(): String = AppState.deviceName.ifBlank { android.os.Build.MODEL }

    private fun publish(p: Packet) {
        store.markSeen(p.idHex)
        store.keep(p, mine = true)
        transport?.kick()
    }

    fun presenceNow() {
        lastPres = System.currentTimeMillis()
        work.execute {
            val cr = crypto ?: return@execute
            val loc = AppState.myLoc.value
            val share = locMode() == 2 && loc != null && System.currentTimeMillis() - loc.time < 5 * 60_000L
            val base = role == "base"
            val bi = if (base) AppState.hostInfo.value?.session?.let { s ->
                MeshMsgs.baseInfo(s.ips, s.socksPort, s.ctlPort, Pairing.netAllowedIds.size, Pairing.netLimit())
            } else null
            val j = MeshMsgs.pres(
                AppState.deviceId, myName(), base, transport?.tag ?: "",
                if (share) loc!!.latitude else null, if (share) loc!!.longitude else null, if (share) loc!!.accuracy else null,
                com.tunnelnet.Identity.pub, bi,
            )
            try { publish(cr.seal(Mesh.T_PRES, j, ephemeral = true)) } catch (_: Exception) { }
        }
    }

    /** Envia mensagem do grupo (texto, chamar atenção ou foto pequena) pela malha. */
    fun sendChat(uid: String, name: String, text: String, kind: String, photo: ByteArray? = null, fromId: String = AppState.deviceId) {
        work.execute {
            val cr = crypto ?: return@execute
            try {
                val blob = photo ?: ByteArray(0)
                publish(cr.seal(Mesh.T_CHAT, MeshMsgs.chat(fromId.ifBlank { AppState.deviceId }, name, text, kind), blob, id = hexToBytes(uid)))
            } catch (e: Exception) { AppState.log("mesh: envio ${e.message}") }
        }
    }

    /** Conversa privada: o envelope já vem cifrado de ponta a ponta; a malha do grupo só embrulha e repassa. */
    fun sendPrivate(uid: String, fromId: String, name: String, to: String, env: String) {
        work.execute {
            val cr = crypto ?: return@execute
            try { publish(cr.seal(Mesh.T_PRIV, MeshMsgs.priv(fromId, name, to, env), id = hexToBytes(uid))) }
            catch (e: Exception) { AppState.log("mesh: privado ${e.message}") }
        }
    }

    /** "Tem um app aqui", sem nome nem grupo (id aleatório que muda todo dia): só alimenta o radar da malha. */
    private fun anonPresenceNow(now: Long) {
        lastAnon = now
        val day = now / 86_400_000L
        if (day != anonDay || anonId.isEmpty()) { anonDay = day; anonId = AppState.newUid() }
        val id = anonId
        work.execute {
            try { publish(socialCrypto.seal(Mesh.T_ANON, MeshMsgs.anon(id, transport?.tag ?: ""), ephemeral = true)) } catch (_: Exception) { }
        }
    }

    /** Anuncia meu pseudônimo social (nome + id à parte, sem ligação com o grupo) pra quem estiver perto. */
    fun socialPresenceNow() {
        lastSocPres = System.currentTimeMillis()
        work.execute {
            try { publish(socialCrypto.seal(Mesh.T_SOC_PRES, MeshMsgs.socPres(socialId, myName()), ephemeral = true)) } catch (_: Exception) { }
        }
    }

    /** Manda uma mensagem na malha social: mural (to="") ou direcionada (convite/aceite/privado). */
    fun socialSend(text: String, to: String = "", kind: String = "text") {
        work.execute {
            try {
                val name = myName()
                val clean = if (kind == "text") com.tunnelnet.mesh.ProfanityFilter.censor(text) else text
                val uid = AppState.newUid()
                AppState.addSocial(name, socialId, clean, to, kind, uid)
                publish(socialCrypto.seal(Mesh.T_SOC_CHAT, MeshMsgs.socChat(socialId, name, clean, to, kind), id = hexToBytes(uid)))
            } catch (e: Exception) { AppState.log("social: envio ${e.message}") }
        }
    }

    /** Convite de conversa privada: só pode ser pedido tocando no nome de alguém no mural público. */
    fun socialInvite(peerId: String) { socialSend("", peerId, "invite") }

    fun socialAccept(peerId: String) {
        AppState.socialInvitesIn.value = AppState.socialInvitesIn.value - peerId
        AppState.socialAccepted.value = AppState.socialAccepted.value + peerId
        socialSend("", peerId, "accept")
    }

    fun socialDecline(peerId: String) { AppState.socialInvitesIn.value = AppState.socialInvitesIn.value - peerId }

    /** Faz outro aparelho do grupo (ou a Base, "base") tocar e vibrar. */
    fun sendRing(to: String) {
        work.execute {
            val cr = crypto ?: return@execute
            try { publish(cr.seal(Mesh.T_RING, MeshMsgs.ring(AppState.deviceId, myName(), to))) } catch (_: Exception) { }
        }
    }

    /** Pedido de "tocar aparelho" do B: se o alvo não está ligado à Base por Wi-Fi, tenta pela malha. */
    fun ringViaMesh(to: String) { if (active) sendRing(to) }

    private fun mirrorFromBase(m: com.tunnelnet.ChatMsg) {
        if (!active || role != "base" || crypto == null) return
        if (m.kind == "e2e") { sendPrivate(m.uid, m.fromId.ifBlank { AppState.deviceId }, m.from, m.to, m.text); return }
        if (m.to.isNotEmpty()) return
        val photo = m.photoId?.let { AppState.photos[it] }?.let { MeshPhoto.thumb(it) }
        if (m.photoId != null && photo == null) return
        sendChat(m.uid, m.from, m.text, m.kind, photo, m.fromId.ifBlank { AppState.deviceId })
    }

    // ------------------------------------------------------------ recebimento

    /** Chamado pelo Bluetooth com cada pacote recebido. */
    fun onFrame(bytes: ByteArray) {
        work.execute { handle(bytes) }
    }

    private fun handle(bytes: ByteArray) {
        if (!active) return
        val p = Packet.decode(bytes) ?: return
        if (!store.plausible(p)) return
        if (!store.markSeen(p.idHex)) return
        val msg = crypto?.open(p)
        if (msg != null) {
            try { process(p, msg) } catch (e: Exception) { AppState.log("mesh: msg ${e.message}") }
        } else {
            socialCrypto.open(p)?.let { sm ->
                try {
                    if (sm.type == Mesh.T_ANON) processAnon(p, sm)
                    else if (socialOn()) processSocial(sm)
                } catch (e: Exception) { AppState.log("social: msg ${e.message}") }
            }
        }
        p.nextHop()?.let { store.keep(it, mine = false) }
        transport?.kick()
    }

    private fun process(p: Packet, m: Msg) {
        val from = m.json.optString("d")
        if (from.isBlank() || from == AppState.deviceId) return
        val name = m.json.optString("n", "?")
        when (m.type) {
            Mesh.T_PRES -> {
                val old = AppState.meshMembers.value[from]
                val hasLoc = m.json.has("la") && m.json.has("lo")
                val nm = MeshMember(
                    id = from, name = name, base = m.json.optBoolean("b"), tag = m.json.optString("g"),
                    lastSeen = System.currentTimeMillis(), hops = p.hops,
                    lat = if (hasLoc) m.json.optDouble("la") else null,
                    lon = if (hasLoc) m.json.optDouble("lo") else null,
                    acc = if (hasLoc) m.json.optInt("ac", -1).takeIf { it >= 0 } else null,
                    locAt = if (hasLoc) System.currentTimeMillis() else old?.locAt ?: 0L,
                )
                AppState.meshMembers.value = AppState.meshMembers.value + (from to nm)
                com.tunnelnet.Group.onPresence(
                    from, name, m.json.optString("pk").ifBlank { null }, nm.base, nm.lat, nm.lon, nm.acc, p.hops, nm.tag,
                )
                m.json.optJSONObject("bi")?.let { bi ->
                    val a = bi.optJSONArray("ip")
                    com.tunnelnet.Group.onBaseAnnounce(
                        com.tunnelnet.BaseAnnounce(
                            from, name, if (a == null) emptyList() else (0 until a.length()).map { a.getString(it) },
                            bi.optInt("sp"), bi.optInt("cp"), bi.optInt("u"), bi.optInt("m"), System.currentTimeMillis(),
                        ),
                    )
                }
            }
            Mesh.T_CHAT -> {
                val uid = p.idHex
                val kind = m.json.optString("k", "text")
                val text = m.json.optString("x")
                val fresh = System.currentTimeMillis() / 1000 - p.ts < 90
                var pid: String? = null
                if (m.blob.isNotEmpty()) {
                    pid = "m$uid"
                    AppState.photos[pid] = m.blob
                    com.tunnelnet.ChatStore.putPhoto(pid, m.blob)
                }
                if (role == "base") AppState.addChat(name, text, pid, kind, uid, fromMesh = true, fromId = from)
                com.tunnelnet.Messenger.onGroup(name, from, text, kind, uid, p.ts * 1000, pid, fresh)
            }
            Mesh.T_PRIV -> {
                val uid = p.idHex
                val to = m.json.optString("to")
                val env = m.json.optString("e")
                val fresh = System.currentTimeMillis() / 1000 - p.ts < 90
                // A Base repassa o envelope (sem conseguir ler) para quem está só no Wi-Fi dela.
                if (role == "base") AppState.addChat(name, env, null, "e2e", uid, fromMesh = true, to = to, fromId = from)
                com.tunnelnet.Messenger.onEnvelope(from, to, env, uid, p.ts * 1000, fresh)
            }
            Mesh.T_RING -> {
                val to = m.json.optString("to")
                if (System.currentTimeMillis() / 1000 - p.ts > 60) return
                if (to == AppState.deviceId || (to == "base" && role == "base")) { Alerts.ring(); Notif.incoming(app, p.idHex, name, "", "ring") }
                else if (role == "base" && Pairing.isPaired(to)) AppState.ringQueue[to] = true
            }
        }
    }

    /** Radar da malha: só conta quantos apps há por perto e a que distância (sem nome, sem grupo). */
    private fun processAnon(p: Packet, m: Msg) {
        val id = m.json.optString("d")
        if (id.isBlank() || id == anonId) return
        AppState.anonPeers.value = AppState.anonPeers.value +
            (id to com.tunnelnet.AnonPeer(id, System.currentTimeMillis(), p.hops, m.json.optString("g")))
    }

    /** Mensagens da malha social: pseudônimo à parte, sem grupo — qualquer app por perto participa. */
    private fun processSocial(m: Msg) {
        val from = m.json.optString("d")
        if (from.isBlank() || from == socialId) return
        val name = m.json.optString("n", "?")
        when (m.type) {
            Mesh.T_SOC_PRES -> {
                AppState.socialMembers.value = AppState.socialMembers.value + (from to AppState.SocialMember(from, name, System.currentTimeMillis()))
            }
            Mesh.T_SOC_CHAT -> {
                val to = m.json.optString("to")
                val kind = m.json.optString("k", "text")
                val text = m.json.optString("x")
                when (kind) {
                    "invite" -> if (to == socialId) AppState.socialInvitesIn.value = AppState.socialInvitesIn.value + from
                    "accept" -> if (to == socialId) AppState.socialAccepted.value = AppState.socialAccepted.value + from
                }
                AppState.addSocial(name, from, text, to, kind)
                if (to.isEmpty() || to == socialId) {
                    Notif.incoming(app, "", name, if (kind == "invite") t("social.notif.invite") else text.ifBlank { "…" }, "text")
                }
            }
        }
    }

    // ------------------------------------------------------------ o que repassar (limites)

    private fun charging(): Boolean {
        val c = app ?: return false
        val i = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val s = i?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        return s == BatteryManager.BATTERY_STATUS_CHARGING || s == BatteryManager.BATTERY_STATUS_FULL
    }

    private fun canRelay(): Boolean {
        if (mode() == 1 && !charging()) return false
        return relayedBytes < limitMb() * 1_000_000L
    }

    /** O que falta entregar a um vizinho. Mensagens de outros só saem se o repasse estiver permitido agora. */
    fun pending(sent: Set<String>): List<PacketStore.Entry> = store.pending(sent, canRelay(), MeshTransport.MAX_SEND)

    fun onSent(list: List<PacketStore.Entry>) {
        for (e in list) if (!e.mine) { relayedMsgs++; relayedBytes += e.bytes.size }
    }

    // ------------------------------------------------------------ posição (GPS)

    private var lm: LocationManager? = null
    private val locListener = object : LocationListener {
        override fun onLocationChanged(l: Location) {
            val cur = AppState.myLoc.value
            if (cur == null || l.time >= cur.time - 2000 || l.accuracy < cur.accuracy) {
                AppState.myLoc.value = l
                if (locMode() == 2 && System.currentTimeMillis() - lastPres > 8000) presenceNow()
            }
        }
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) { }
        override fun onProviderEnabled(provider: String) { }
        override fun onProviderDisabled(provider: String) { }
    }

    fun hasLocationPermission(): Boolean = app?.let {
        ContextCompat.checkSelfPermission(it, android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
    } ?: false

    fun updateLocation() {
        stopLocation()
        if (!active || locMode() == 0 || !hasLocationPermission()) { if (locMode() == 0) AppState.myLoc.value = null; return }
        val m = app?.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        lm = m
        try {
            for (prov in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
                if (m.isProviderEnabled(prov)) m.requestLocationUpdates(prov, 3_000L, 0f, locListener, Looper.getMainLooper())
            }
            val last = listOfNotNull(
                try { m.getLastKnownLocation(LocationManager.GPS_PROVIDER) } catch (_: Exception) { null },
                try { m.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) } catch (_: Exception) { null },
            ).maxByOrNull { it.time }
            if (last != null && System.currentTimeMillis() - last.time < 10 * 60_000L) AppState.myLoc.value = last
        } catch (e: Exception) {
            AppState.log("mesh: gps ${e.message}")
        }
    }

    private fun stopLocation() {
        try { lm?.removeUpdates(locListener) } catch (_: Exception) { }
        lm = null
    }

    // ------------------------------------------------------------ utilidades

    fun hexToBytes(h: String): ByteArray {
        if (h.length != 16 || !h.all { it in '0'..'9' || it in 'a'..'f' }) return ByteArray(8).also { java.security.SecureRandom().nextBytes(it) }
        return ByteArray(8) { h.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}
