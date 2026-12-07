package com.tunnelnet

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.tunnelnet.mesh.MeshManager
import com.tunnelnet.mesh.MeshService
import kotlinx.coroutines.delay

private val MBlue = Color(0xFF0B3D91)
private val MGreen = Color(0xFF2E7D32)
private val MRed = Color(0xFFC62828)
private val MAmber = Color(0xFFB26A00)

/** Permissões do Bluetooth (e das notificações) para a malha. */
object MeshPerms {
    private fun btNeeded(): List<String> =
        if (Build.VERSION.SDK_INT >= 31) listOf(
            Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT,
        ) else listOf(Manifest.permission.ACCESS_FINE_LOCATION)

    private fun granted(ctx: Context, p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

    fun btMissing(ctx: Context): List<String> = btNeeded().filter { !granted(ctx, it) }

    /** Tudo o que vale pedir de uma vez (inclui o aviso de notificação no Android 13+). */
    fun toAsk(ctx: Context): Array<String> {
        val l = ArrayList(btMissing(ctx))
        if (Build.VERSION.SDK_INT >= 33 && !granted(ctx, Manifest.permission.POST_NOTIFICATIONS)) l.add(Manifest.permission.POST_NOTIFICATIONS)
        return l.toTypedArray()
    }
}

private fun mToast(ctx: Context, m: String) = Toast.makeText(ctx, m, Toast.LENGTH_LONG).show()

class MeshController(val enable: () -> Unit, val disable: () -> Unit)

/** Liga a malha: mostra o aceite (uma vez), pede as permissões e inicia o serviço. */
@Composable
fun rememberMeshController(role: String): MeshController {
    val ctx = LocalContext.current
    var consent by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (MeshPerms.btMissing(ctx).isEmpty()) MeshService.start(ctx, role) else mToast(ctx, t("mesh.perm.denied"))
    }
    val go = {
        val ask = MeshPerms.toAsk(ctx)
        if (MeshPerms.btMissing(ctx).isEmpty() && ask.isEmpty()) MeshService.start(ctx, role) else launcher.launch(ask)
    }
    if (consent) {
        AlertDialog(
            onDismissRequest = { consent = false },
            title = { Text(t("mesh.consent.title")) },
            text = { Text(t("mesh.consent.body"), fontSize = 14.sp) },
            confirmButton = { TextButton(onClick = { consent = false; MeshManager.setConsented(); go() }) { Text(t("mesh.consent.accept")) } },
            dismissButton = { TextButton(onClick = { consent = false }) { Text(t("mesh.consent.cancel")) } },
        )
    }
    return remember(role) {
        MeshController(
            enable = { if (MeshManager.consented()) go() else consent = true },
            disable = { MeshService.stop(ctx) },
        )
    }
}

// ------------------------------------------------------------------ utilidades de exibição

private val animals = listOf("🐙", "🦊", "🐼", "🐸", "🦄", "🐯", "🐵", "🦉", "🐧", "🦁")
private fun animal(name: String) = animals[(name.hashCode() and 0x7fffffff) % animals.size]

/** Nível pelo sinal Bluetooth: 0 = pertinho ... 4 = no limite. */
fun bleLevel(rssi: Int): Int = when {
    rssi >= -55 -> 0
    rssi >= -67 -> 1
    rssi >= -77 -> 2
    rssi >= -87 -> 3
    else -> 4
}

private fun bars(level: Int) = when (level) { 0 -> "▂▄▆█"; 1 -> "▂▄▆▁"; 2 -> "▂▄▁▁"; 3 -> "▂▁▁▁"; else -> "▁▁▁▁" }

private fun fmtDist(m: Float): String = if (m < 1000f) "${m.toInt()} m" else String.format(java.util.Locale.US, "%.1f km", m / 1000f)

private fun fmtAge(ms: Long): String {
    val s = ms / 1000
    return if (s < 90) "${s}s" else "${s / 60} min"
}

private val cardinals = listOf("N", "NE", "E", "SE", "S", "SO", "O", "NO")
private fun cardinal(deg: Float) = cardinals[(((deg + 22.5f) % 360f) / 45f).toInt().coerceIn(0, 7)]

private fun locOf(m: MeshMember): Location? =
    if (m.lat != null && m.lon != null) Location("mesh").apply { latitude = m.lat; longitude = m.lon } else null

/** Direção para o norte verdadeiro do celular (graus), com a correção magnética; null se o aparelho não tem bússola. */
@Composable
private fun rememberHeading(active: Boolean, at: Location?): State<Float?> {
    val ctx = LocalContext.current
    val st = remember { mutableStateOf<Float?>(null) }
    val decl = remember(at?.latitude?.toInt(), at?.longitude?.toInt()) {
        if (at == null) 0f else try {
            GeomagneticField(at.latitude.toFloat(), at.longitude.toFloat(), at.altitude.toFloat(), System.currentTimeMillis()).declination
        } catch (_: Exception) { 0f }
    }
    DisposableEffect(active, decl) {
        val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val sensor = sm?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        val l = object : SensorEventListener {
            val r = FloatArray(9)
            val o = FloatArray(3)
            override fun onSensorChanged(e: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(r, e.values)
                SensorManager.getOrientation(r, o)
                val now = ((Math.toDegrees(o[0].toDouble()).toFloat() + decl) + 360f) % 360f
                val prev = st.value
                st.value = if (prev == null) now else {
                    var d = now - prev
                    while (d > 180f) d -= 360f
                    while (d < -180f) d += 360f
                    (prev + d * 0.25f + 360f) % 360f
                }
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) { }
        }
        if (active && sm != null && sensor != null) sm.registerListener(l, sensor, SensorManager.SENSOR_DELAY_UI)
        onDispose { sm?.unregisterListener(l) }
    }
    return st
}

// ------------------------------------------------------------------ procurar um aparelho (seta + distância)

@Composable
fun FindDialog(initial: MeshMember, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val members by AppState.meshMembers.collectAsState()
    val rssiMap by AppState.meshRssi.collectAsState()
    val me by AppState.myLoc.collectAsState()
    var tick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val samples = remember { mutableStateOf(listOf<Int>()) }
    LaunchedEffect(Unit) { while (true) { delay(1000); tick = System.currentTimeMillis() } }

    val m = members[initial.id] ?: initial
    val direct = if (m.hops == 0 && m.tag.isNotEmpty() && tick - m.lastSeen < 60_000) rssiMap[m.tag] else null
    LaunchedEffect(tick) { if (direct != null) samples.value = (samples.value + direct).takeLast(8) else samples.value = emptyList() }

    val target = locOf(m)?.takeIf { tick - m.locAt < 10 * 60_000L }
    val heading by rememberHeading(true, me)

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text((if (m.base) "🏠 " else animal(m.name) + " ") + m.name) },
        text = {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                if (me != null && target != null) {
                    val bearing = (me!!.bearingTo(target) + 360f) % 360f
                    val dist = me!!.distanceTo(target)
                    val angle = if (heading != null) (bearing - heading!! + 360f) % 360f else bearing
                    Canvas(Modifier.size(150.dp)) {
                        val c = Offset(size.width / 2, size.height / 2)
                        val r = size.minDimension / 2
                        drawCircle(Color(0xFFE3F2FD), r, c)
                        rotate(angle, c) {
                            val p = Path().apply {
                                moveTo(c.x, c.y - r * 0.85f)
                                lineTo(c.x + r * 0.38f, c.y + r * 0.55f)
                                lineTo(c.x, c.y + r * 0.3f)
                                lineTo(c.x - r * 0.38f, c.y + r * 0.55f)
                                close()
                            }
                            drawPath(p, if (dist < 20f) MGreen else MBlue)
                        }
                    }
                    Text(fmtDist(dist), fontSize = 32.sp, fontWeight = FontWeight.Bold)
                    Text(
                        if (heading != null) t("find.follow") else t("find.nocompass", cardinal(bearing)),
                        fontSize = 12.sp, color = Color.Gray,
                    )
                    val acc = listOfNotNull(me!!.accuracy.takeIf { it > 0f }?.toInt(), m.acc).maxOrNull()
                    Text(t("find.pos.age", fmtAge(tick - m.locAt)) + (if (acc != null) " · ±$acc m" else ""), fontSize = 12.sp, color = Color.Gray)
                    if (dist < 40f) Text(t("find.gps.close"), fontSize = 12.sp, color = MAmber)
                } else {
                    Text(
                        when {
                            target == null && me != null -> t("find.nopos.them")
                            target != null && me == null -> t("find.nopos.me")
                            else -> t("find.nopos.both")
                        },
                        fontSize = 13.sp, color = MAmber,
                    )
                }
                Spacer(Modifier.height(10.dp))
                HorizontalDivider()
                Spacer(Modifier.height(8.dp))
                if (direct != null) {
                    val lv = bleLevel(direct)
                    Text("${bars(lv)}  ${t("mesh.l$lv")}", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    val s = samples.value
                    if (s.size >= 6) {
                        val a = s.take(3).average()
                        val b = s.takeLast(3).average()
                        Text(
                            when {
                                b - a > 2.5 -> t("find.hot")
                                a - b > 2.5 -> t("find.cold")
                                else -> t("find.same")
                            },
                            fontSize = 15.sp,
                        )
                    } else Text(t("find.walk"), fontSize = 12.sp, color = Color.Gray)
                } else {
                    Text(
                        if (m.hops == 0) t("find.direct.lost") else t("find.via", m.hops),
                        fontSize = 13.sp, color = Color.Gray,
                    )
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { MeshManager.sendRing(m.id); mToast(ctx, t("radar.sent", m.name)) }, modifier = Modifier.fillMaxWidth()) {
                    Text(t("mesh.ring"))
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(t("btn.close")) } },
    )
}

// ------------------------------------------------------------------ radar da malha (aba Achar)

/** Versão compacta do radar da malha, aberta a partir do botão na aba Achar — mesma lista de
 * membros e o mesmo "Procurar" (seta + distância reais, sem nada simulado) de MeshSection,
 * mas sem os ajustes de modo/limite de repetição (esses ficam só em Configurações). */
@Composable
fun MeshRadarDialog(onClose: () -> Unit) {
    val on by AppState.meshOn.collectAsState()
    val members by AppState.meshMembers.collectAsState()
    val rssiMap by AppState.meshRssi.collectAsState()
    val me by AppState.myLoc.collectAsState()
    var find by remember { mutableStateOf<MeshMember?>(null) }
    var tick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(on) { while (on) { delay(2000); tick = System.currentTimeMillis() } }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(t("mesh.radar.title")) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                if (!on) {
                    Text(t("mesh.radar.off"), fontSize = 13.sp, color = Color.Gray)
                } else {
                    val list = members.values.sortedWith(
                        compareByDescending<MeshMember> { it.base }.thenBy { it.hops }.thenBy { it.name },
                    )
                    if (list.isEmpty()) Text(t("mesh.members.none"), fontSize = 13.sp, color = Color.Gray)
                    list.take(20).forEach { m ->
                        val age = tick - m.lastSeen
                        val rssi = if (m.hops == 0 && m.tag.isNotEmpty() && age < 60_000) rssiMap[m.tag] else null
                        val mine = me
                        val ml = locOf(m)?.takeIf { tick - m.locAt < 10 * 60_000L }
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
                            Box(Modifier.size(12.dp).background(if (age < 90_000) MGreen else Color.LightGray, CircleShape))
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text((if (m.base) "🏠 " else animal(m.name) + " ") + m.name, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                val line = buildString {
                                    append(
                                        when {
                                            rssi != null -> "${bars(bleLevel(rssi))} ${t("mesh.l${bleLevel(rssi)}")}"
                                            m.hops == 0 -> t("mesh.direct")
                                            else -> t("mesh.hops", m.hops)
                                        },
                                    )
                                    if (mine != null && ml != null) append(" · 📍 ${fmtDist(mine.distanceTo(ml))}")
                                    else if (ml != null) append(" · 📍")
                                }
                                Text(line, fontSize = 12.sp, color = Color.Gray)
                            }
                            OutlinedButton(onClick = { find = m }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp)) {
                                Text(t("mesh.find"), fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(t("btn.close")) } },
    )
    find?.let { FindDialog(it) { find = null } }
}

// ------------------------------------------------------------------ seção da malha

@Composable
fun MeshSection(role: String, advanced: Boolean) {
    val ctx = LocalContext.current
    val ctl = rememberMeshController(role)
    val on by AppState.meshOn.collectAsState()
    val members by AppState.meshMembers.collectAsState()
    val rssiMap by AppState.meshRssi.collectAsState()
    val stats by AppState.meshStats.collectAsState()
    val err by AppState.meshError.collectAsState()
    val me by AppState.myLoc.collectAsState()
    var mode by remember { mutableIntStateOf(MeshManager.mode()) }
    var limit by remember { mutableIntStateOf(MeshManager.limitMb()) }
    var loc by remember { mutableIntStateOf(MeshManager.locMode()) }
    var find by remember { mutableStateOf<MeshMember?>(null) }
    var wantLoc by remember { mutableIntStateOf(0) }
    var tick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(on) { while (on) { delay(2000); tick = System.currentTimeMillis() } }

    val locLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok && wantLoc > 0) { loc = wantLoc; MeshManager.setLocMode(wantLoc); if (on) MeshService.start(ctx, role) }
        else mToast(ctx, t("mesh.loc.denied"))
    }
    fun chooseLoc(m: Int) {
        if (m == 0 || MeshManager.hasLocationPermission()) { loc = m; MeshManager.setLocMode(m); if (on && m > 0) MeshService.start(ctx, role) }
        else { wantLoc = m; locLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION) }
    }

    Section(t("mesh.title")) {
        Text(t("mesh.desc"), fontSize = 13.sp)
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = on, onCheckedChange = { if (it) ctl.enable() else ctl.disable() })
            Spacer(Modifier.width(10.dp))
            Text(if (on) t("mesh.on") else t("mesh.off"), Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
        }
        err?.let {
            Text(
                when (it) { "bt.off" -> t("mesh.err.bt"); "ble.noadv" -> t("mesh.err.noadv"); else -> t("mesh.err.nogatt") },
                Modifier.fillMaxWidth().padding(top = 6.dp).background(Color(0xFFFFEBEE)).padding(8.dp), color = MRed, fontSize = 13.sp,
            )
        }
        if (on) {
            Text(t("mesh.stats", stats.neighbors, stats.members, stats.relayed), fontSize = 13.sp, color = Color.DarkGray)
            Spacer(Modifier.height(6.dp))
            val list = members.values.sortedWith(
                compareByDescending<MeshMember> { it.base }.thenBy { it.hops }.thenBy { it.name },
            )
            if (list.isEmpty()) Text(t("mesh.members.none"), fontSize = 13.sp, color = Color.Gray)
            list.take(12).forEach { m ->
                val age = tick - m.lastSeen
                val rssi = if (m.hops == 0 && m.tag.isNotEmpty() && age < 60_000) rssiMap[m.tag] else null
                val mine = me
                val ml = locOf(m)?.takeIf { tick - m.locAt < 10 * 60_000L }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
                    Box(Modifier.size(12.dp).background(if (age < 90_000) MGreen else Color.LightGray, CircleShape))
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text((if (m.base) "🏠 " else animal(m.name) + " ") + m.name, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        val line = buildString {
                            append(
                                when {
                                    rssi != null -> "${bars(bleLevel(rssi))} ${t("mesh.l${bleLevel(rssi)}")}"
                                    m.hops == 0 -> t("mesh.direct")
                                    else -> t("mesh.hops", m.hops)
                                },
                            )
                            if (mine != null && ml != null) append(" · 📍 ${fmtDist(mine.distanceTo(ml))}")
                            else if (ml != null) append(" · 📍")
                            if (age > 90_000) append(" · ${t("mesh.seen", fmtAge(age))}")
                        }
                        Text(line, fontSize = 12.sp, color = Color.Gray)
                    }
                    OutlinedButton(onClick = { find = m }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp)) {
                        Text(t("mesh.find"), fontSize = 12.sp)
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        HorizontalDivider()
        Spacer(Modifier.height(8.dp))
        Text(t("mesh.loc.title"), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(0 to "mesh.loc.off", 1 to "mesh.loc.see", 2 to "mesh.loc.share").forEach { (v, k) ->
                if (loc == v) Button(onClick = { chooseLoc(v) }, Modifier.weight(1f), contentPadding = androidx.compose.foundation.layout.PaddingValues(4.dp)) { Text(t(k), fontSize = 12.sp) }
                else OutlinedButton(onClick = { chooseLoc(v) }, Modifier.weight(1f), contentPadding = androidx.compose.foundation.layout.PaddingValues(4.dp)) { Text(t(k), fontSize = 12.sp) }
            }
        }
        Text(
            when (loc) { 2 -> t("mesh.loc.share.desc"); 1 -> t("mesh.loc.see.desc"); else -> t("mesh.loc.off.desc") },
            fontSize = 12.sp, color = if (loc == 2) MAmber else Color.Gray,
        )
        if (role == "base") Text(t("mesh.loc.basehint"), fontSize = 12.sp, color = Color.Gray)

        if (advanced) {
            Spacer(Modifier.height(8.dp))
            HorizontalDivider()
            Spacer(Modifier.height(8.dp))
            Text(t("mesh.relay.title"), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            Text(t("mesh.relay.desc"), fontSize = 12.sp, color = Color.Gray)
            Row {
                listOf(0 to "mesh.relay.always", 1 to "mesh.relay.charging").forEach { (v, k) ->
                    TextButton(onClick = { mode = v; MeshManager.setMode(v) }) {
                        Text(t(k), fontWeight = if (mode == v) FontWeight.Bold else FontWeight.Normal, color = if (mode == v) MBlue else Color.Gray)
                    }
                }
            }
            Text(t("mesh.limit.title"), fontSize = 13.sp)
            Row {
                listOf(5, 20, 100).forEach { mb ->
                    TextButton(onClick = { limit = mb; MeshManager.setLimitMb(mb) }) {
                        Text("$mb MB", fontWeight = if (limit == mb) FontWeight.Bold else FontWeight.Normal, color = if (limit == mb) MBlue else Color.Gray)
                    }
                }
            }
            Text(t("mesh.relayed", NetUtils.human(stats.relayedBytes)), fontSize = 12.sp, color = Color.Gray)
        }
        Spacer(Modifier.height(6.dp))
        Text(t("mesh.privacy"), fontSize = 11.sp, color = Color.Gray)
    }

    find?.let { FindDialog(it) { find = null } }
}

// ------------------------------------------------------------------ malha social (conhecer gente, fora do grupo)

@Composable
private fun AgeGateDialog(onAccept: () -> Unit, onCancel: () -> Unit) {
    var checked by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(t("social.gate.title")) },
        text = {
            Column {
                Text(t("social.gate.body"), fontSize = 14.sp)
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { checked = !checked }) {
                    Checkbox(checked = checked, onCheckedChange = { checked = it })
                    Spacer(Modifier.width(4.dp))
                    Text(t("social.gate.checkbox"), fontSize = 13.sp)
                }
            }
        },
        confirmButton = { TextButton(onClick = onAccept, enabled = checked) { Text(t("social.gate.accept")) } },
        dismissButton = { TextButton(onClick = onCancel) { Text(t("btn.cancel")) } },
    )
}

/** Caixa de texto + envio, só texto (sem foto), com o mesmo limite de tamanho e anti-flood do chat do grupo. */
@Composable
private fun SocialComposer(target: String, onSend: (String) -> Unit) {
    val ctx = LocalContext.current
    var text by remember(target) { mutableStateOf("") }
    val key = "soc:$target"
    Spacer(Modifier.height(6.dp))
    OutlinedTextField(
        text, { text = it.take(ChatThrottle.CHAR_LIMIT) }, Modifier.fillMaxWidth(), maxLines = 3,
        label = { Text(t("chat.input")) },
    )
    Text("${text.length}/${ChatThrottle.CHAR_LIMIT}", fontSize = 11.sp, color = Color.Gray, modifier = Modifier.fillMaxWidth())
    Spacer(Modifier.height(6.dp))
    Button(
        enabled = text.isNotBlank(),
        onClick = {
            if (ChatThrottle.tryUse(key)) { onSend(text.trim()); text = "" }
            else mToast(ctx, t("chat.throttle", ChatThrottle.waitSeconds(key)))
        },
        modifier = Modifier.fillMaxWidth(),
    ) { Text(t("chat.send"), fontSize = 13.sp) }
}

@Composable
private fun SocialBody() {
    val ctx = LocalContext.current
    val mySocialId = remember { MeshManager.mySocialId() }
    val msgs by AppState.socialChat.collectAsState()
    val invitesIn by AppState.socialInvitesIn.collectAsState()
    val accepted by AppState.socialAccepted.collectAsState()
    val members by AppState.socialMembers.collectAsState()
    var openPeer by remember { mutableStateOf<String?>(null) }
    var invited by remember { mutableStateOf(setOf<String>()) }

    // conta as respostas pra destravar o anti-flood (mural = "", privado = id da outra pessoa)
    LaunchedEffect(msgs) {
        msgs.forEach { m -> if (m.fromId.isNotEmpty() && m.fromId != mySocialId) ChatThrottle.noteIncoming("soc:" + if (m.to.isEmpty()) "" else m.fromId, m.time) }
    }

    fun nameOf(id: String) = members[id]?.name ?: msgs.lastOrNull { it.fromId == id }?.from ?: id

    if (invitesIn.isNotEmpty()) {
        invitesIn.forEach { pid ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(t("social.invite.from", nameOf(pid)), Modifier.weight(1f), fontSize = 13.sp)
                TextButton(onClick = { MeshManager.socialAccept(pid) }) { Text(t("social.invite.accept")) }
                TextButton(onClick = { MeshManager.socialDecline(pid) }) { Text(t("social.invite.decline")) }
            }
        }
        Spacer(Modifier.height(4.dp))
        HorizontalDivider()
        Spacer(Modifier.height(4.dp))
    }

    val peer = openPeer
    if (peer == null) {
        Text(t("social.mural.hint"), fontSize = 12.sp, color = Color.Gray)
        Spacer(Modifier.height(4.dp))
        val mural = AppState.visibleTo(msgs, mySocialId).filter { it.to.isEmpty() && it.kind == "text" }
        if (mural.isEmpty()) Text(t("social.mural.empty"), fontSize = 13.sp, color = Color.Gray)
        mural.takeLast(30).forEach { m ->
            val mine = m.fromId == mySocialId
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.Top) {
                Text(
                    animal(m.from) + " " + m.from,
                    fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                    color = if (mine) Color.Gray else MBlue,
                    modifier = if (mine) Modifier else Modifier.clickable {
                        when {
                            m.fromId in accepted -> openPeer = m.fromId
                            m.fromId in invited -> mToast(ctx, t("social.invite.waiting"))
                            else -> { MeshManager.socialInvite(m.fromId); invited = invited + m.fromId; mToast(ctx, t("social.invite.sent")) }
                        }
                    },
                )
            }
            Text(m.text, fontSize = 14.sp, modifier = Modifier.padding(start = 2.dp, bottom = 2.dp))
        }
        if (accepted.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            HorizontalDivider()
            Spacer(Modifier.height(6.dp))
            Text(t("social.private.list"), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color.Gray)
            accepted.forEach { pid ->
                Row(Modifier.fillMaxWidth().clickable { openPeer = pid }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(animal(nameOf(pid)) + " " + nameOf(pid), Modifier.weight(1f), fontSize = 13.sp)
                    Text("🔒", fontSize = 13.sp)
                }
            }
        }
        SocialComposer("") { txt -> MeshManager.socialSend(txt, "") }
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { openPeer = null }) { Text("← " + t("btn.back")) }
            Text("🔒 " + nameOf(peer), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        }
        val thread = msgs.filter {
            it.kind == "text" && ((it.to == peer && it.fromId == mySocialId) || (it.to == mySocialId && it.fromId == peer))
        }
        if (thread.isEmpty()) Text(t("social.mural.empty"), fontSize = 13.sp, color = Color.Gray)
        thread.takeLast(30).forEach { m ->
            val mine = m.fromId == mySocialId
            Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
                Column(Modifier.widthIn(max = 260.dp).padding(vertical = 3.dp)) {
                    Text(m.from, fontSize = 11.sp, color = Color.Gray)
                    Text(m.text, fontSize = 14.sp)
                }
            }
        }
        SocialComposer(peer) { txt -> MeshManager.socialSend(txt, peer) }
    }
}

/** Aba social da malha: conhecer gente nova por perto (qualquer app, de qualquer grupo), com
 * declaração de maior de idade, filtro de palavrão automático e convite de conversa privada
 * (só pedido tocando no nome de alguém no mural público). */
@Composable
fun SocialSection() {
    val ageOk = MeshManager.socialAgeOk()
    var ageDialog by remember { mutableStateOf(false) }
    var on by remember { mutableStateOf(MeshManager.socialOn()) }

    Section(t("social.title")) {
        if (!ageOk) {
            Text(t("social.gate.desc"), fontSize = 13.sp, color = Color.Gray)
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = { ageDialog = true }, modifier = Modifier.fillMaxWidth()) { Text(t("social.gate.open")) }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(t("social.enable"), Modifier.weight(1f), fontSize = 14.sp)
                Switch(checked = on, onCheckedChange = { on = it; MeshManager.setSocialOn(it) })
            }
            if (on) { Spacer(Modifier.height(6.dp)); SocialBody() } else Text(t("social.off.hint"), fontSize = 12.sp, color = Color.Gray)
        }
        Spacer(Modifier.height(6.dp))
        Text(t("social.privacy"), fontSize = 11.sp, color = Color.Gray)
    }

    if (ageDialog) {
        AgeGateDialog(
            onAccept = { ageDialog = false; MeshManager.setSocialAgeOk(); MeshManager.setSocialOn(true); on = true },
            onCancel = { ageDialog = false },
        )
    }
}
