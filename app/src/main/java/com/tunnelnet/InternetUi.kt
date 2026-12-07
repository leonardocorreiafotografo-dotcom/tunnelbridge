package com.tunnelnet

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.VpnService
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.DataUsage
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tunnelnet.client.ClientVpnService
import com.tunnelnet.host.HostService
import com.tunnelnet.host.Pairing
import com.tunnelnet.license.LicenseManager
import com.tunnelnet.mesh.MeshManager
import kotlinx.coroutines.delay

private fun toastI(ctx: Context, m: String) = Toast.makeText(ctx, m, Toast.LENGTH_LONG).show()

@Composable
fun InternetTab(onBrowser: () -> Unit) {
    val ctx = LocalContext.current
    val grp by Group.current.collectAsState()
    if (grp == null) {
        Column(Modifier.fillMaxSize().background(Brand.Bg).verticalScroll(rememberScrollState())) {
            UCard { CardTitle(t("solo.net.title")); Hint(t("solo.net.desc")) }
            GroupJoinCreate()
        }
        return
    }
    val hostOn by AppState.hostRunning.collectAsState()
    val cliRun by AppState.clientRunning.collectAsState()
    var page by remember { mutableStateOf("main") }
    if (page == "license") {
        LaunchedEffect(Unit) {
            while (true) {
                delay(1500)
                if (LicenseManager.mode(ctx) != LicenseManager.Mode.NONE) { page = "main"; toastI(ctx, t("net.planReady")); break }
            }
        }
        LicenseScreen(onBack = { page = "main" }, onCreator = {
            ctx.getSharedPreferences("tb", Context.MODE_PRIVATE).edit().putBoolean("creator_ok", true).apply()
        })
        return
    }
    Column(Modifier.fillMaxSize().background(Brand.Bg).verticalScroll(rememberScrollState())) {
        when {
            hostOn -> BasePanel()
            cliRun -> MemberConnected(onBrowser)
            else -> NetChooser(onLicense = { page = "license" })
        }
        ShareAppSection()
        Spacer(Modifier.height(16.dp))
    }
}

// ------------------------------------------------------------------ escolher: usar a Base ou ser a Base

@Composable
private fun NetChooser(onLicense: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = ctx.getSharedPreferences("tb", Context.MODE_PRIVATE)
    val members by Group.members.collectAsState()
    val bases by Group.bases.collectAsState()
    val notice by AppState.hostNotice.collectAsState()
    val cliStatus by AppState.clientStatus.collectAsState()
    var tick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(3000); tick = System.currentTimeMillis() } }
    var risk by remember { mutableStateOf<(() -> Unit)?>(null) }
    var pending by remember { mutableStateOf<Session?>(null) }
    val askNotif = rememberNotifPermission()
    val base = remember(members, tick) { Group.activeBase(tick) }
    val ann = base?.let { bases[it.id] }
    val mode = remember(tick) { LicenseManager.mode(ctx) }

    val vpn = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val s = pending
        if (r.resultCode == android.app.Activity.RESULT_OK && s != null) ClientVpnService.start(ctx, s, true)
        else toastI(ctx, t("client.vpnDenied"))
    }
    fun connect() {
        val s = Session(
            baseId = base?.id ?: "", key = Group.key(), ips = ann?.ips ?: emptyList(),
            socksPort = ann?.socks?.takeIf { it > 0 } ?: HostService.SOCKS_PORT, ctlPort = ann?.ctl?.takeIf { it > 0 } ?: HostService.CTL_PORT,
            hostName = base?.name ?: t("radar.base"),
        )
        prefs.edit().putString("session", s.toJson()).apply()
        AppState.clientSession.value = s
        askNotif()
        pending = s
        val i = VpnService.prepare(ctx)
        if (i != null) vpn.launch(i) else ClientVpnService.start(ctx, s, true)
    }

    notice?.let { Banner(it, Brand.Red) }
    if (cliStatus.isNotBlank()) Banner(cliStatus, Brand.Amber)

    UCard {
        CardTitle(t("net.use.title"), Icons.Filled.Wifi)
        if (base != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AvatarCircle(base.name, base.id, 40.dp, true)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(t("net.base.is", base.name), fontWeight = FontWeight.SemiBold)
                    if (ann != null) Text(t("net.slots", ann.used, ann.max), fontSize = 12.sp, color = Brand.Text2)
                }
            }
        } else Hint(t("net.noBase"))
        Spacer(Modifier.height(10.dp))
        Text(t("net.use.s1"), fontSize = 14.sp)
        Text(t("net.use.s2"), fontSize = 14.sp)
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = {
            try { ctx.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { }
        }, modifier = Modifier.fillMaxWidth()) { Text(t("net.openWifi")) }
        Spacer(Modifier.height(8.dp))
        BigButton(if (base != null) t("net.connect", base.name) else t("net.search"), {
            if (prefs.getBoolean("riskOk", false)) connect()
            else risk = { prefs.edit().putBoolean("riskOk", true).apply(); connect() }
        }, icon = Icons.Filled.Wifi)
        Spacer(Modifier.height(6.dp))
        Hint(t("net.free"))
    }

    val otherBase = base != null
    UCard {
        CardTitle(t("net.be.title"), Icons.Filled.CellTower, Brand.Green)
        Hint(t("net.be.desc"))
        Spacer(Modifier.height(8.dp))
        PlanLine(mode)
        Spacer(Modifier.height(10.dp))
        if (otherBase) Banner(t("net.be.taken", base!!.name), Brand.Amber)
        BigButton(t("net.be.btn"), {
            if (mode == LicenseManager.Mode.NONE) onLicense()
            else risk = {
                askNotif()
                if (!MeshManager.isActive() && MeshPerms.btMissing(ctx).isEmpty()) com.tunnelnet.mesh.MeshService.start(ctx, "base")
                HostService.start(ctx)
            }
        }, icon = Icons.Filled.CellTower, color = Brand.Green, enabled = !otherBase)
        if (mode == LicenseManager.Mode.NONE) {
            Spacer(Modifier.height(6.dp))
            TextButton(onClick = onLicense, modifier = Modifier.fillMaxWidth()) { Text(t("net.be.plan")) }
        }
    }
    risk?.let { a -> RiskDialog(onAccept = { risk = null; a() }, onCancel = { risk = null }) }
}

@Composable
private fun PlanLine(mode: LicenseManager.Mode) {
    val ctx = LocalContext.current
    val lic by LicenseManager.active.collectAsState()
    val trialStart by LicenseManager.trialStart.collectAsState()
    val now = LicenseManager.now()
    when (mode) {
        LicenseManager.Mode.CREATOR -> Pill(t("plan.creator", LicenseManager.maxClients(ctx).coerceAtMost(LicenseManager.MAX_NET)), Brand.Green)
        LicenseManager.Mode.LICENSE -> lic?.let { l ->
            if (l.start == 0L) Pill(t("plan.pending", l.nights, l.maxClients.coerceAtMost(LicenseManager.MAX_NET)), Brand.Amber)
            else Column {
                Pill(t("plan.active", LicenseManager.dayTime(l.end)), Brand.Green)
                Text(t("plan.remaining", fmtRemaining(l.end - now)), fontSize = 12.sp, color = Brand.Text2)
            }
        }
        LicenseManager.Mode.TRIAL -> Pill(t("plan.trial", fmtRemaining(trialStart + LicenseManager.TRIAL_MS - now)), Brand.Amber)
        LicenseManager.Mode.NONE -> Pill(t("plan.none"), Brand.Red)
    }
}

// ------------------------------------------------------------------ eu sou a Base

@Composable
private fun BasePanel() {
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    val prefs = ctx.getSharedPreferences("tb", Context.MODE_PRIVATE)
    val paired by Pairing.devices.collectAsState()
    val views by AppState.devices.collectAsState()
    val stats by AppState.hostStats.collectAsState()
    val dailyUsed by AppState.dailyUsedBytes.collectAsState()
    val alert by AppState.dataAlert.collectAsState()
    var tick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(2000); tick = System.currentTimeMillis() } }
    var confirm by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    val internet = remember(tick) { NetUtils.hasInternet(ctx) }
    val upstream = remember(tick) { NetUtils.upstream(ctx) }
    val ifaces = remember(tick) { NetUtils.localIfaces() }
    val mode = remember(tick) { LicenseManager.mode(ctx) }
    var dailyCapMb by remember { mutableIntStateOf(prefs.getInt("dailyCapMb", 2048)) }
    var alertMb by remember { mutableIntStateOf(prefs.getInt("alertMb", 1024)) }
    val hsName = remember { prefs.getString("hsName", null) ?: NetUtils.suggestHotspotName().also { prefs.edit().putString("hsName", it).apply() } }
    val hsPass = remember { prefs.getString("hsPass", null) ?: NetUtils.randomDigits(8).also { prefs.edit().putString("hsPass", it).apply() } }
    var hsConfirmed by remember { mutableStateOf(prefs.getBoolean("hsConfirmed", false)) }
    val wifiQr: Bitmap = remember(hsName, hsPass) { QrUtils.make("WIFI:T:WPA;S:$hsName;P:$hsPass;;") }
    val netIds = Pairing.netAllowedIds
    val limit = Pairing.netLimit()

    UCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(t("base.you"), fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Spacer(Modifier.height(4.dp))
                Pill(if (internet) t("check.internet.ok", upstreamLabel(upstream)) else t("check.internet.no"), if (internet) Brand.Green else Brand.Red)
            }
        }
        Spacer(Modifier.height(8.dp))
        PlanLine(mode)
        Spacer(Modifier.height(10.dp))
        BigButton(t("base.stop"), { HostService.stop(ctx) }, icon = Icons.Filled.PowerSettingsNew, color = Brand.Red)
    }

    UCard {
        CardTitle(t("base.users", netIds.size, limit), Icons.Filled.Groups)
        if (paired.isEmpty()) Hint(t("base.users.none"))
        paired.forEachIndexed { i, p ->
            val v = views[p.deviceId]
            val name = v?.name ?: p.name
            val online = v != null && tick - v.lastSeen < 15_000
            val net = p.deviceId in netIds
            if (i > 0) HorizontalDivider(Modifier.padding(vertical = 6.dp), color = androidx.compose.ui.graphics.Color(0xFFEDF0F5))
            Row(verticalAlignment = Alignment.CenterVertically) {
                AvatarCircle(name, p.deviceId, 38.dp, online)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(name, fontWeight = FontWeight.SemiBold)
                    Text(
                        (if (!online) t("dev.offline") else if (net) t("dev.netOn") else t("dev.netOff")) +
                            " · " + t("dev.traffic", NetUtils.human(v?.up ?: 0L), NetUtils.human(v?.down ?: 0L)),
                        fontSize = 12.sp, color = if (online && net) Brand.Green else Brand.Text2,
                    )
                }
                TextButton(onClick = {
                    confirm = t("dev.disconnect.confirm", name) to { Pairing.remove(p.deviceId); AppState.log(t("log.removed", name)) }
                }) { Text(t("btn.disconnect"), color = Brand.Red, fontSize = 12.sp) }
            }
        }
        Spacer(Modifier.height(6.dp))
        Hint(t("base.users.rule", limit))
        val blocked = Pairing.blockedIds()
        if (blocked.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            TextButton(onClick = { blocked.forEach { Pairing.unblock(it) }; toastI(ctx, t("base.unblocked")) }) { Text(t("base.unblock", blocked.size)) }
        }
    }

    UCard {
        CardTitle(t("tether.title"), Icons.Filled.WifiTethering)
        Hint(t("tether.howto"))
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(t("check.suggest.name", hsName), fontSize = 13.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
            TextButton(onClick = { clip.setText(AnnotatedString(hsName)); toastI(ctx, t("toast.copied")) }) { Text(t("btn.copy")) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(t("check.suggest.pass", hsPass), fontSize = 13.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
            TextButton(onClick = { clip.setText(AnnotatedString(hsPass)); toastI(ctx, t("toast.copied")) }) { Text(t("btn.copy")) }
        }
        OutlinedButton(onClick = { openTether(ctx) }, modifier = Modifier.fillMaxWidth()) { Text(t("btn.openTether")) }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = hsConfirmed, onCheckedChange = { hsConfirmed = it; prefs.edit().putBoolean("hsConfirmed", it).apply() })
            Spacer(Modifier.width(10.dp))
            Text(t("tether.confirm"), Modifier.weight(1f), fontSize = 13.sp)
        }
        if (hsConfirmed) {
            Spacer(Modifier.height(8.dp))
            Hint(t("tether.qr.hint"))
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Image(wifiQr.asImageBitmap(), contentDescription = "QR Wi-Fi", modifier = Modifier.size(210.dp))
            }
        } else Hint(t("tether.qr.needsConfirm"))
        if (ifaces.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(ifaces.joinToString(" · ") { "${kindLabel(it.kind)} ${it.ip}" }, fontSize = 11.sp, color = Brand.Grey)
        }
    }

    UCard {
        CardTitle(t("daily.title"), Icons.Filled.DataUsage)
        Text(
            t("daily.used", NetUtils.human(dailyUsed), if (dailyCapMb == 0) t("daily.off") else NetUtils.human(dailyCapMb * 1024L * 1024L)),
            fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
        )
        Hint(t("daily.desc"))
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            listOf(512, 1024, 2048, 4096, 0).forEach { mb ->
                TextButton(onClick = { dailyCapMb = mb; prefs.edit().putInt("dailyCapMb", mb).apply() }) {
                    Text(when { mb == 0 -> t("daily.off"); mb < 1024 -> "$mb MB"; else -> "${mb / 1024} GB" },
                        fontWeight = if (dailyCapMb == mb) FontWeight.Bold else FontWeight.Normal,
                        color = if (dailyCapMb == mb) Brand.Blue else Brand.Grey, fontSize = 13.sp)
                }
            }
        }
        Text(t("alert.title"), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
        Row {
            listOf(500, 1024, 2048, 5120).forEach { mb ->
                TextButton(onClick = { alertMb = mb; prefs.edit().putInt("alertMb", mb).apply() }) {
                    Text(if (mb < 1024) "$mb MB" else "${mb / 1024} GB", fontWeight = if (alertMb == mb) FontWeight.Bold else FontWeight.Normal,
                        color = if (alertMb == mb) Brand.Blue else Brand.Grey, fontSize = 13.sp)
                }
            }
        }
        if (alert) Banner(t("alert.reached"), Brand.Red)
        Text(t("dev.total", NetUtils.human(stats.bytesUp), NetUtils.human(stats.bytesDown)), fontSize = 12.sp, color = Brand.Grey)
    }
    UCard {
        CardTitle(t("net.secure.title"), Icons.Filled.Security)
        Hint(t("net.secure.desc"))
    }
    confirm?.let { (msg, a) -> ConfirmDialog(msg, onOk = { confirm = null; a() }, onCancel = { confirm = null }) }
}

// ------------------------------------------------------------------ eu uso a internet da Base

@Composable
private fun MemberConnected(onBrowser: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = ctx.getSharedPreferences("tb", Context.MODE_PRIVATE)
    val connected by AppState.clientConnected.collectAsState()
    val status by AppState.clientStatus.collectAsState()
    val session by AppState.clientSession.collectAsState()
    val since by AppState.clientSince.collectAsState()
    val stats by AppState.clientStats.collectAsState()
    var trafficMode by remember { mutableStateOf(prefs.getString("trafficMode", "essential") ?: "essential") }
    var trafficRisk by remember { mutableStateOf(false) }

    UCard {
        Text(session?.hostName ?: t("radar.base"), fontWeight = FontWeight.Bold, fontSize = 18.sp)
        Spacer(Modifier.height(4.dp))
        Pill(status.ifBlank { t("client.idle") }, if (connected) Brand.Green else Brand.Amber)
        since?.let { if (connected) Text(t("dev.since", AppState.hhmm(it)), fontSize = 12.sp, color = Brand.Text2) }
        Spacer(Modifier.height(8.dp))
        Text(t("client.sent", NetUtils.human(stats.txBytes)) + "  ·  " + t("client.recv", NetUtils.human(stats.rxBytes)), fontSize = 13.sp)
        Spacer(Modifier.height(10.dp))
        BigButton(t("client.disconnect"), { ClientVpnService.stop(ctx) }, icon = Icons.Filled.PowerSettingsNew, color = Brand.Red)
    }
    UCard {
        CardTitle(t("traffic.title"), Icons.Filled.DataUsage)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { trafficMode = "essential"; prefs.edit().putString("trafficMode", "essential").apply() }, Modifier.weight(1f)) {
                Text(t("traffic.essential.name"), fontWeight = if (trafficMode == "essential") FontWeight.Bold else FontWeight.Normal, fontSize = 13.sp)
            }
            OutlinedButton(onClick = { if (trafficMode != "all") trafficRisk = true }, Modifier.weight(1f)) {
                Text(t("traffic.all.name"), fontWeight = if (trafficMode == "all") FontWeight.Bold else FontWeight.Normal,
                    color = if (trafficMode == "all") Brand.Red else Brand.Blue, fontSize = 13.sp)
            }
        }
        Spacer(Modifier.height(6.dp))
        Hint(if (trafficMode == "essential") t("traffic.essential.desc") else t("traffic.all.desc"))
        Hint(t("traffic.reconnect"), Brand.Amber)
    }
    UCard {
        CardTitle(t("browser.title"), Icons.Filled.Language)
        Hint(t("browser.desc"))
        Spacer(Modifier.height(8.dp))
        BigButton(t("browser.open"), onBrowser, icon = Icons.Filled.Language)
    }
    if (trafficRisk) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { trafficRisk = false },
            title = { Text(t("traffic.risk.title")) },
            text = { Text(t("traffic.risk.text"), fontSize = 14.sp) },
            confirmButton = {
                TextButton(onClick = { trafficRisk = false; trafficMode = "all"; prefs.edit().putString("trafficMode", "all").apply() }) {
                    Text(t("traffic.risk.accept"), color = Brand.Red)
                }
            },
            dismissButton = { TextButton(onClick = { trafficRisk = false }) { Text(t("btn.cancel")) } },
        )
    }
}
