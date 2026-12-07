package com.tunnelnet

import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tunnelnet.mesh.MeshManager
import kotlinx.coroutines.delay
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/** Uma posição de um membro que dá pra usar: "ao vivo" se veio há menos de 2 minutos. */
private fun livePos(m: GroupMember, now: Long) = m.lat != null && m.lon != null && now - m.locAt < 2 * 60_000L

private fun niceScale(maxM: Double): Double {
    val steps = listOf(50.0, 100.0, 200.0, 500.0, 1000.0, 2000.0, 5000.0, 10_000.0, 20_000.0, 50_000.0, 100_000.0, 500_000.0)
    return steps.firstOrNull { it >= maxM } ?: maxM
}

@Composable
fun RadarTab(onOpenChat: (String) -> Unit) {
    val g by Group.current.collectAsState()
    var sub by remember { mutableIntStateOf(if (Group.has()) 0 else 1) }
    Column(Modifier.fillMaxSize().background(Brand.Bg)) {
        SubTabs(listOf(t("radar.tab.group"), t("radar.tab.mesh")), sub) { sub = it }
        if (sub == 0 && g == null) { SoloNoGroup(); return@Column }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            if (sub == 0) GroupRadar(onOpenChat) else MeshRadar()
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun sweepAngle(): Float {
    val sweep by rememberInfiniteTransition(label = "sweep").animateFloat(
        0f, 360f, infiniteRepeatable(tween(3500, easing = LinearEasing), RepeatMode.Restart), label = "a",
    )
    return sweep
}

// ------------------------------------------------------------------ radar do meu grupo (GPS real)

@Composable
private fun GroupRadar(onOpenChat: (String) -> Unit) {
    val ctx = LocalContext.current
    val members by Group.members.collectAsState()
    val me by AppState.myLoc.collectAsState()
    val meshOn by AppState.meshOn.collectAsState()
    var tick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var sel by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { while (true) { delay(1000); tick = System.currentTimeMillis() } }
    val heading by rememberHeading(true, me)
    val sweep = sweepAngle()

    val list = members.values.sortedWith(compareByDescending<GroupMember> { Group.isOnline(it, tick) }.thenBy { it.name.lowercase() })
    val withPos = list.filter { it.lat != null && it.lon != null }
    val dists = if (me == null) emptyMap() else withPos.associate { it.id to Geo.haversine(me!!.latitude, me!!.longitude, it.lat!!, it.lon!!) }
    val scale = niceScale(max(50.0, dists.values.maxOrNull() ?: 50.0))

    if (!meshOn) Banner(t("radar.meshOff"), Brand.Red)
    if (me == null) Banner(t("radar.noGps"), Brand.Amber, t("radar.noGps.btn")) {
        try { ctx.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) } catch (_: Exception) { }
    }

    UCard {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(280.dp)) {
                val c = Offset(size.width / 2, size.height / 2)
                val rMax = size.minDimension / 2 * 0.94f
                drawCircle(Color(0xFF0A1F5C), rMax, c)
                for (i in 1..4) drawCircle(Color(0x5519C3F5), rMax * i / 4f, c, style = Stroke(width = 1.5f))
                drawLine(Color(0x3319C3F5), Offset(c.x - rMax, c.y), Offset(c.x + rMax, c.y))
                drawLine(Color(0x3319C3F5), Offset(c.x, c.y - rMax), Offset(c.x, c.y + rMax))
                val a = Math.toRadians(sweep.toDouble() - 90)
                drawLine(Color(0xAA19C3F5), c, Offset(c.x + rMax * cos(a).toFloat(), c.y + rMax * sin(a).toFloat()), strokeWidth = 3f)
                // "para cima" = para onde o celular aponta (se tiver bússola); senão, o norte
                val rot = heading ?: 0f
                val mine = me
                if (mine != null) withPos.forEach { m ->
                    val d = dists[m.id] ?: return@forEach
                    val b = Geo.bearing(mine.latitude, mine.longitude, m.lat!!, m.lon!!) - rot
                    val r = (rMax * (d / scale)).toFloat().coerceAtMost(rMax)
                    val ang = Math.toRadians(b - 90)
                    val p = Offset(c.x + r * cos(ang).toFloat(), c.y + r * sin(ang).toFloat())
                    val live = livePos(m, tick) && Group.isOnline(m, tick)
                    val col = if (live) colorOf(m.id) else Color(0xFF8A94A6)
                    if (m.id == sel) drawCircle(Brand.Yellow, 17f, p)
                    drawCircle(col, 11f, p)
                    drawCircle(Color.White, 11f, p, style = Stroke(2f))
                }
                drawCircle(Brand.Yellow, 10f, c)
                drawCircle(Color.White, 10f, c, style = Stroke(3f))
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(t("radar.scale", fmtMeters(scale / 4), fmtMeters(scale)) + if (heading == null) " · " + t("radar.northUp") else " · " + t("radar.phoneUp"),
            fontSize = 11.sp, color = Brand.Grey)
        Spacer(Modifier.height(6.dp))
        Hint("ⓘ " + t("radar.precision"), Brand.Amber)
        me?.accuracy?.let { if (it > 50f) Hint(t("radar.weakgps"), Brand.Red) }
    }

    val s = sel?.let { members[it] }
    if (s != null) MemberFinder(s, me, heading, tick, onChat = { onOpenChat(s.id) })

    UCard(padding = 0.dp) {
        Text(t("radar.members", list.size), Modifier.padding(14.dp, 12.dp, 14.dp, 6.dp), fontWeight = FontWeight.Bold)
        if (list.isEmpty()) Box(Modifier.padding(14.dp)) { Hint(t("chat.members.none")) }
        list.forEachIndexed { i, m ->
            val on = Group.isOnline(m, tick)
            val d = dists[m.id]
            Row(
                Modifier.fillMaxWidth().clickable { sel = if (sel == m.id) null else m.id }
                    .background(if (sel == m.id) Color(0xFFEFF4FF) else Color.White).padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AvatarCircle(m.name, m.id, 40.dp, on)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(m.name + if (m.base && on) "  📶" else "", fontWeight = FontWeight.SemiBold)
                    val line = buildString {
                        append(if (on) t("member.online") else t("member.seen", fmtAgo(m.lastSeen, tick)))
                        if (d != null) append(" · " + fmtMeters(d))
                        if (d != null && !livePos(m, tick)) append(" (" + t("radar.lastPoint") + ")")
                    }
                    Text(line, fontSize = 12.sp, color = Brand.Text2)
                }
            }
            if (i < list.size - 1) HorizontalDivider(Modifier.padding(start = 66.dp), color = Color(0xFFEDF0F5))
        }
    }
}

/** Seta real (bússola + GPS) até o membro escolhido, ou o último ponto em que ele foi visto. */
@Composable
private fun MemberFinder(m: GroupMember, me: android.location.Location?, heading: Float?, now: Long, onChat: () -> Unit) {
    val ctx = LocalContext.current
    val live = livePos(m, now) && Group.isOnline(m, now)
    UCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AvatarCircle(m.name, m.id, 36.dp, Group.isOnline(m, now))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(m.name, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Pill(if (live) t("radar.live") else t("radar.lastSeen"), if (live) Brand.Green else Brand.Amber)
            }
        }
        Spacer(Modifier.height(8.dp))
        if (me != null && m.lat != null && m.lon != null) {
            val bearing = Geo.bearing(me.latitude, me.longitude, m.lat, m.lon).toFloat()
            val dist = Geo.haversine(me.latitude, me.longitude, m.lat, m.lon)
            val angle = if (heading != null) (bearing - heading + 360f) % 360f else bearing
            Row(verticalAlignment = Alignment.CenterVertically) {
                Canvas(Modifier.size(110.dp)) {
                    val c = Offset(size.width / 2, size.height / 2)
                    val r = size.minDimension / 2
                    drawCircle(Color(0xFFE8F0FF), r, c)
                    rotate(angle, c) {
                        val p = Path().apply {
                            moveTo(c.x, c.y - r * 0.85f); lineTo(c.x + r * 0.38f, c.y + r * 0.55f)
                            lineTo(c.x, c.y + r * 0.3f); lineTo(c.x - r * 0.38f, c.y + r * 0.55f); close()
                        }
                        drawPath(p, if (live) Brand.Blue else Brand.Grey)
                    }
                }
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(fmtMeters(dist), fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, color = Color(0xFF1B2333))
                    Text(t("radar.straight"), fontSize = 12.sp, color = Brand.Text2)
                    if (heading == null) Text(t("radar.noCompass"), fontSize = 11.sp, color = Brand.Amber)
                }
            }
            Spacer(Modifier.height(6.dp))
            Hint(if (live) t("radar.pos.age", fmtAgo(m.locAt, now)) else t("radar.pos.last", fmtDateTime(m.locAt)))
            // margem combinada: a sua imprecisão de GPS + a do outro aparelho
            val margin = ((me.accuracy) + (m.acc?.toFloat() ?: 0f)).toInt()
            if (margin > 0) Text(t("radar.margin", margin), fontSize = 12.sp, color = Brand.Amber, fontWeight = FontWeight.SemiBold)
        } else {
            Hint(if (me == null) t("find.nopos.me") else t("radar.noPosThem"))
            if (m.lastSeen > 0) Hint(t("radar.seenAt", fmtDateTime(m.lastSeen)))
        }
        Spacer(Modifier.height(10.dp))
        Row {
            OutlinedButton(onClick = {
                MeshManager.sendRing(m.id)
                Toast.makeText(ctx, t("radar.sent", m.name), Toast.LENGTH_SHORT).show()
            }, modifier = Modifier.weight(1f)) {
                Icon(Icons.Filled.NotificationsActive, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text(t("radar.ring"))
            }
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = onChat, modifier = Modifier.weight(1f)) {
                Icon(Icons.AutoMirrored.Filled.Chat, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text(t("radar.chat"))
            }
        }
    }
}

// ------------------------------------------------------------------ radar da malha (quantos apps por perto)

@Composable
private fun MeshRadar() {
    val anon by AppState.anonPeers.collectAsState()
    val rssi by AppState.meshRssi.collectAsState()
    val meshOn by AppState.meshOn.collectAsState()
    val sweep = sweepAngle()
    val now = System.currentTimeMillis()
    val peers = anon.values.filter { now - it.lastSeen < 3 * 60_000L }
    val est = peers.associate { p ->
        val r = if (p.hops == 0 && p.tag.isNotEmpty()) rssi[p.tag] else null
        p.id to (if (r != null) Geo.bleMeters(r).toDouble() else Geo.hopsMeters(p.hops).toDouble())
    }
    val far = est.values.maxOrNull()
    val scale = niceScale(max(30.0, far ?: 30.0))

    if (!meshOn) Banner(t("radar.meshOff"), Brand.Red)
    UCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("${peers.size}", fontSize = 34.sp, fontWeight = FontWeight.ExtraBold, color = Brand.Blue)
                Text(t("mesh.radar.count"), fontSize = 13.sp, color = Brand.Text2)
            }
            Column(Modifier.weight(1f)) {
                Text(far?.let { "≈ " + fmtMeters(it) } ?: "—", fontSize = 26.sp, fontWeight = FontWeight.ExtraBold, color = Color(0xFF1B2333))
                Text(t("mesh.radar.far"), fontSize = 13.sp, color = Brand.Text2)
            }
        }
    }
    UCard {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(280.dp)) {
                val c = Offset(size.width / 2, size.height / 2)
                val rMax = size.minDimension / 2 * 0.94f
                drawCircle(Color(0xFF0A1F5C), rMax, c)
                for (i in 1..4) drawCircle(Color(0x5519C3F5), rMax * i / 4f, c, style = Stroke(width = 1.5f))
                val a = Math.toRadians(sweep.toDouble() - 90)
                drawLine(Color(0xAA19C3F5), c, Offset(c.x + rMax * cos(a).toFloat(), c.y + rMax * sin(a).toFloat()), strokeWidth = 3f)
                peers.forEach { p ->
                    val d = est[p.id] ?: return@forEach
                    val r = (rMax * (d / scale)).toFloat().coerceIn(rMax * 0.12f, rMax)
                    // a direção não é conhecida pelo Bluetooth: o ângulo é só para separar os pontos no desenho
                    val ang = ((p.id.hashCode() and 0x7fffffff) % 360) * Math.PI / 180
                    drawCircle(if (p.hops == 0) Brand.Yellow else Color(0xFF19C3F5), 9f, Offset(c.x + r * cos(ang).toFloat(), c.y + r * sin(ang).toFloat()))
                }
                drawCircle(Color.White, 10f, c)
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(t("radar.scale", fmtMeters(scale / 4), fmtMeters(scale)), fontSize = 11.sp, color = Brand.Grey)
        Spacer(Modifier.height(4.dp))
        Hint(t("mesh.radar.note"))
        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).background(Brand.Yellow, androidx.compose.foundation.shape.CircleShape)); Spacer(Modifier.width(6.dp))
            Text(t("mesh.radar.direct"), fontSize = 12.sp); Spacer(Modifier.width(14.dp))
            Box(Modifier.size(10.dp).background(Color(0xFF19C3F5), androidx.compose.foundation.shape.CircleShape)); Spacer(Modifier.width(6.dp))
            Text(t("mesh.radar.relayed"), fontSize = 12.sp)
        }
    }
}
