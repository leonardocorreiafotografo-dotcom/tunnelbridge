package com.tunnelnet

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

private val XBlue = Color(0xFF0B3D91)
private val XGreen = Color(0xFF2E7D32)
private val XRed = Color(0xFFC62828)
private val XAmber = Color(0xFFF9A825)
private val XAmberText = Color(0xFFB26A00)

// ------------------------------------------------------------------ passo a passo

enum class StepState { DONE, OPTIONAL, REQUIRED }

/** Um passo: [state] DONE = ok (verde), OPTIONAL = opcional ainda não feito (amarelo), REQUIRED = necessário ainda não feito (vermelho). */
data class Step(val text: String, val state: StepState, val hint: String? = null)

@Composable
fun StepsSection(title: String, steps: List<Step>) {
    Section(title) {
        val missing = steps.count { it.state == StepState.REQUIRED }
        if (missing == 0) Text(t("step.ready"), color = XGreen, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        else Text(t("step.missing", missing), color = XRed, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        Text(t("step.legend"), fontSize = 12.sp, color = Color.Gray)
        Spacer(Modifier.height(6.dp))
        steps.forEachIndexed { i, st ->
            val c = when (st.state) { StepState.DONE -> XGreen; StepState.OPTIONAL -> XAmber; StepState.REQUIRED -> XRed }
            val tag = when (st.state) { StepState.DONE -> t("step.ok"); StepState.OPTIONAL -> t("step.opt"); StepState.REQUIRED -> t("step.req") }
            val tagColor = if (st.state == StepState.OPTIONAL) XAmberText else c
            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.Top) {
                Box(Modifier.size(28.dp).background(c, CircleShape), contentAlignment = Alignment.Center) {
                    Text("${i + 1}", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(st.text, fontSize = 14.sp)
                    if (st.state != StepState.DONE && st.hint != null) Text(st.hint, fontSize = 12.sp, color = Color.Gray)
                }
                Spacer(Modifier.width(8.dp))
                Text(tag, color = tagColor, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
        }
    }
}

// ------------------------------------------------------------------ chat divertido

private val bubbleColors = listOf(0xFFE3F2FD, 0xFFFCE4EC, 0xFFE8F5E9, 0xFFFFF3E0, 0xFFF3E5F5, 0xFFE0F7FA, 0xFFFFFDE7, 0xFFEFEBE9)
private val dotColors = listOf(0xFF1E88E5, 0xFFD81B60, 0xFF43A047, 0xFFFB8C00, 0xFF8E24AA, 0xFF00ACC1, 0xFFC0A800, 0xFF6D4C41)
private val avatars = listOf("🐙", "🦊", "🐼", "🐸", "🦄", "🐯", "🐵", "🦉", "🐧", "🦁")
private fun hashOf(s: String) = s.hashCode() and 0x7fffffff
private fun avatarOf(name: String) = avatars[hashOf(name) % avatars.size]
private fun dotColor(name: String) = Color(dotColors[hashOf(name) % dotColors.size])

private fun isOnlyEmoji(s: String): Boolean {
    val x = s.trim()
    return x.isNotEmpty() && x.codePointCount(0, x.length) <= 4 && x.none { it.isLetterOrDigit() }
}

/** Fotos já baixadas/decodificadas, por id. */
private object PhotoCache { val map = HashMap<String, ImageBitmap>() }

@Composable
private fun Avatar(name: String) {
    Box(Modifier.size(32.dp).background(Color.White, CircleShape), contentAlignment = Alignment.Center) {
        Text(avatarOf(name), fontSize = 18.sp)
    }
}

@Composable
private fun PhotoView(id: String, loadPhoto: suspend (String) -> ByteArray?, onOpen: (ImageBitmap) -> Unit) {
    var bmp by remember(id) { mutableStateOf(PhotoCache.map[id]) }
    LaunchedEffect(id) {
        var tries = 0
        while (bmp == null && tries < 4) {
            val b = withContext(Dispatchers.IO) {
                loadPhoto(id)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            }
            if (b != null) { val ib = b.asImageBitmap(); PhotoCache.map[id] = ib; bmp = ib } else { tries++; delay(1500) }
        }
    }
    val b = bmp
    if (b == null) Text("📷 …", fontSize = 14.sp, color = Color.Gray)
    else Image(
        b, contentDescription = null, contentScale = ContentScale.Crop,
        modifier = Modifier.size(200.dp).clip(RoundedCornerShape(10.dp)).clickable { onOpen(b) },
    )
}

/** Reduz a foto para uso no chat: JPEG qualidade 80, lado maior até 800 px, com
 * degradação extra apenas se o arquivo ainda assim ficar grande demais (> ~500 KB)
 * para trafegar rápido pela rede local. Quando a entrega só é possível pela malha
 * Bluetooth (sem Wi-Fi com a Base), [mesh.MeshPhoto] reduz ainda mais este resultado. */
@Suppress("DEPRECATION")
fun scalePhoto(ctx: Context, uri: Uri): ByteArray? = try {
    scalePhotoImpl(ctx, uri)
} catch (_: Exception) { null }

/** Teto de uma foto do chat em grupo/privado (via Base): não pesar no 3G/4G de quem recebe. */
private const val GROUP_PHOTO_MAX_BYTES = 50_000

@Suppress("DEPRECATION")
private fun scalePhotoImpl(ctx: Context, uri: Uri): ByteArray? {
    val cr = ctx.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / sample > 2048) sample *= 2
    val orig: Bitmap = cr.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
    } ?: return null
    val rot = try {
        cr.openInputStream(uri)?.use {
            when (android.media.ExifInterface(it).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) {
                6 -> 90f; 3 -> 180f; 8 -> 270f; else -> 0f
            }
        } ?: 0f
    } catch (_: Exception) { 0f }
    // Vai encolhendo o tamanho (e, dentro de cada tamanho, a qualidade) até caber no teto; se nem
    // no menor tamanho couber, fica com o melhor resultado conseguido (imagem bem detalhada).
    var maxSide = 800f
    var out = ByteArray(0)
    var attempt = 0
    while (attempt < 6) {
        val scale = maxSide / max(orig.width, orig.height).toFloat()
        val m = Matrix().apply { if (scale < 1f) postScale(scale, scale); if (rot != 0f) postRotate(rot) }
        val bm = Bitmap.createBitmap(orig, 0, 0, orig.width, orig.height, m, true)
        var q = 80
        do {
            val bos = ByteArrayOutputStream()
            bm.compress(Bitmap.CompressFormat.JPEG, q, bos)
            out = bos.toByteArray()
            q -= 10
        } while (out.size > GROUP_PHOTO_MAX_BYTES && q >= 25)
        if (bm !== orig) bm.recycle()
        if (out.size <= GROUP_PHOTO_MAX_BYTES || maxSide <= 160f) break
        maxSide *= 0.72f
        attempt++
    }
    return out
}

// ------------------------------------------------------------------ localizador de aproximação (radar)

/** Faixa de distância pelo sinal Wi-Fi até a Base: 0 (pertinho) a 4 (no limite); -1 = sem dado. */
fun proxLevel(rssi: Int?): Int = when {
    rssi == null -> -1
    rssi >= -50 -> 0
    rssi >= -60 -> 1
    rssi >= -70 -> 2
    rssi >= -80 -> 3
    else -> 4
}

private fun bars(level: Int) = when (level) { 0 -> "▂▄▆█"; 1 -> "▂▄▆▁"; 2 -> "▂▄▁▁"; 3 -> "▂▁▁▁"; 4 -> "▁▁▁▁"; else -> "—" }

