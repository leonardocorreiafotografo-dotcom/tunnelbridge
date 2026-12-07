package com.tunnelnet

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Cores da logo (azul, ciano e amarelo) e tons de apoio, para todo o app. */
object Brand {
    val Blue = Color(0xFF0A3FCC)
    val Deep = Color(0xFF062A8C)
    val Cyan = Color(0xFF19C3F5)
    val Yellow = Color(0xFFFFC107)
    val Bg = Color(0xFFF2F5FB)
    val Card = Color.White
    val Green = Color(0xFF1E9E5A)
    val Red = Color(0xFFD32F2F)
    val Amber = Color(0xFFB26A00)
    val Grey = Color(0xFF8A94A6)
    val Text2 = Color(0xFF5B6475)
    val MyBubble = Color(0xFFDCEBFF)
    val Header = Brush.horizontalGradient(listOf(Deep, Blue, Color(0xFF1468E8)))
}

private val avatarColors = listOf(
    0xFF0A3FCC, 0xFF19A7E0, 0xFF1E9E5A, 0xFFE08A00, 0xFF8E24AA, 0xFFD81B60, 0xFF00897B, 0xFF5D4037, 0xFF3949AB, 0xFFC0A800,
)

fun colorOf(key: String): Color = Color(avatarColors[(key.hashCode() and 0x7fffffff) % avatarColors.size])

fun initialsOf(name: String): String {
    val parts = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    return when {
        parts.isEmpty() -> "?"
        parts.size == 1 -> parts[0].take(2).uppercase()
        else -> (parts[0].take(1) + parts[1].take(1)).uppercase()
    }
}

@Composable
fun TopBar(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().background(Brand.Header).padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = t("btn.back"), tint = Color.White) }
        } else Spacer(Modifier.width(8.dp))
        if (leading != null) { leading(); Spacer(Modifier.width(10.dp)) }
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) Text(subtitle, color = Color(0xFFD6E4FF), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        actions()
    }
}

/** Topo das abas principais: logo pequena + título. */
@Composable
fun BrandBar(title: String, subtitle: String? = null, actions: @Composable RowScope.() -> Unit = {}) {
    TopBar(title, subtitle, leading = {
        Image(painterResource(R.drawable.logo), null, Modifier.size(34.dp).clip(RoundedCornerShape(8.dp)))
    }, actions = actions)
}

@Composable
fun UCard(modifier: Modifier = Modifier, padding: Dp = 14.dp, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val m = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp)
        .clip(RoundedCornerShape(16.dp)).background(Brand.Card)
        .let { if (onClick != null) it.clickable(onClick = onClick) else it }
        .padding(padding)
    Column(m, content = content)
}

@Composable
fun CardTitle(text: String, icon: ImageVector? = null, color: Color = Brand.Blue) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            Box(Modifier.size(30.dp).background(color.copy(alpha = 0.12f), CircleShape), contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(10.dp))
        }
        Text(text, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Color(0xFF1B2333))
    }
    Spacer(Modifier.height(8.dp))
}

@Composable
fun BigButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null,
              color: Color = Brand.Blue, enabled: Boolean = true) {
    Button(
        onClick = onClick, enabled = enabled, modifier = modifier.fillMaxWidth().height(52.dp),
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(containerColor = color),
    ) {
        if (icon != null) { Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)) }
        Text(text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun Pill(text: String, color: Color) {
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.12f)).padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Spacer(Modifier.width(6.dp))
        Text(text, color = color, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun AvatarCircle(name: String, key: String = name, size: Dp = 44.dp, online: Boolean? = null, emoji: String? = null) {
    Box(Modifier.size(size)) {
        Box(
            Modifier.size(size).background(colorOf(key), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(emoji ?: initialsOf(name), color = Color.White, fontWeight = FontWeight.Bold, fontSize = (size.value * 0.38f).sp)
        }
        if (online != null) {
            Box(
                Modifier.align(Alignment.BottomEnd).size(size * 0.3f).background(Color.White, CircleShape).padding(2.dp)
                    .background(if (online) Brand.Green else Brand.Grey, CircleShape),
            )
        }
    }
}

@Composable
fun Badge(n: Int) {
    if (n <= 0) return
    Box(Modifier.size(22.dp).background(Brand.Green, CircleShape), contentAlignment = Alignment.Center) {
        Text(if (n > 99) "99" else "$n", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

/** Abas internas em forma de pílula (ex.: Meu grupo | Malha). */
@Composable
fun SubTabs(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(50)).background(Color(0xFFE2E8F5)).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        labels.forEachIndexed { i, l ->
            val on = i == selected
            Box(
                Modifier.weight(1f).clip(RoundedCornerShape(50)).background(if (on) Color.White else Color.Transparent)
                    .then(if (on) Modifier.border(1.dp, Color(0x110A3FCC), RoundedCornerShape(50)) else Modifier)
                    .clickable { onSelect(i) }.padding(vertical = 9.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(l, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium, color = if (on) Brand.Blue else Brand.Text2,
                    fontSize = if (l.length > 14) 13.sp else 14.sp, maxLines = 2, lineHeight = 15.sp,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
    }
}

@Composable
fun Hint(text: String, color: Color = Brand.Text2) {
    Text(text, fontSize = 13.sp, color = color, lineHeight = 18.sp)
}

@Composable
fun Banner(text: String, color: Color = Brand.Amber, action: String? = null, onAction: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).clip(RoundedCornerShape(12.dp))
            .background(color.copy(alpha = 0.10f)).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f), color = color, fontSize = 13.sp)
        if (action != null && onAction != null) {
            Text(action, Modifier.clickable(onClick = onAction).padding(start = 10.dp), color = Brand.Blue, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        }
    }
}

/** Balão de mensagem no estilo WhatsApp, usado no chat do grupo e no da malha (mesmo visual). */
@Composable
fun MsgBubble(from: String, fromKey: String, text: String, mine: Boolean, showName: Boolean, hhmm: String, buzz: Boolean = false) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
        horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start,
    ) {
        Column(
            Modifier.widthIn(max = 290.dp)
                .clip(RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp, bottomStart = if (mine) 14.dp else 4.dp, bottomEnd = if (mine) 4.dp else 14.dp))
                .background(if (buzz) Color(0xFFFFE9A8) else if (mine) Brand.MyBubble else Color.White)
                .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            if (!mine && showName) Text(from, color = colorOf(fromKey), fontWeight = FontWeight.Bold, fontSize = 13.sp)
            if (buzz) Text("🔔 $text", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            else if (text.isNotBlank()) Text(text, fontSize = 15.sp, lineHeight = 20.sp)
            Text(hhmm, Modifier.align(Alignment.End), fontSize = 10.sp, color = Brand.Grey)
        }
    }
}

fun fmtMeters(m: Double): String = if (m < 1000) "${m.toInt()} m" else String.format(java.util.Locale.US, "%.1f km", m / 1000.0).replace('.', ',')

fun fmtDateTime(ms: Long): String = java.text.SimpleDateFormat("dd/MM/yyyy HH:mm", java.util.Locale.getDefault()).format(java.util.Date(ms))

fun fmtAgo(ms: Long, now: Long = System.currentTimeMillis()): String {
    val s = ((now - ms) / 1000).coerceAtLeast(0)
    return when {
        s < 60 -> t("ago.now")
        s < 3600 -> t("ago.min", s / 60)
        s < 86_400 -> t("ago.h", s / 3600)
        else -> fmtDateTime(ms)
    }
}
