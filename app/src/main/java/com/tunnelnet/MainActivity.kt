package com.tunnelnet

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Battery5Bar
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.FamilyRestroom
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.HelpOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QrCode
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.tunnelnet.client.ClientVpnService
import com.tunnelnet.client.ControlClient
import com.tunnelnet.host.AppShare
import com.tunnelnet.host.AppShareService
import com.tunnelnet.host.HostService
import androidx.core.content.FileProvider
import java.io.File
import com.tunnelnet.host.Pairing
import com.tunnelnet.license.IssuedLicense
import com.tunnelnet.license.LicenseCore
import com.tunnelnet.license.LicenseManager
import com.tunnelnet.IntegrityGuard
import com.tunnelnet.mesh.MeshManager
import com.tunnelnet.mesh.MeshService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Blue = Color(0xFF0B3D91)
private val Green = Color(0xFF2E7D32)
private val Red = Color(0xFFC62828)
private val Amber = Color(0xFFF9A825)
private val Grey = Color(0xFF9E9E9E)


/** As 3 abas principais depois que a rede já está no ar (conversa, achar, rede). */
enum class MainTab { CONVERSA, ACHAR, REDE }

class MainActivity : ComponentActivity() {
    override fun onStart() { super.onStart(); AppState.appVisible = true }
    override fun onStop() { AppState.appVisible = false; super.onStop() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppInit.ensure(this)
        IntegrityGuard.check(this)
        MeshManager.init(this)
        val prefs = getSharedPreferences("tb", MODE_PRIVATE)
        if (AppState.clientSession.value == null) {
            AppState.clientSession.value = Session.parse(prefs.getString("session", null))
        }
        // Volta o que estava ligado (malha, Base, conexão com a Base) — também depois de atualizar o app.
        try { RestartReceiver.restore(this) } catch (_: Exception) { }
        Thread { Ads.init(this) }.start()
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Brand.Blue, secondary = Brand.Cyan, tertiary = Brand.Yellow, background = Brand.Bg)) {
                Surface(Modifier.fillMaxSize(), color = Brand.Bg) {
                    val lang by I18n.lang.collectAsState()
                    var splash by remember { mutableStateOf(savedInstanceState == null) }
                    LaunchedEffect(Unit) { delay(1600); splash = false }
                    Box(Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxSize().systemBarsPadding().imePadding()) { key(lang) { AppRoot() } }
                        if (splash) {
                            Image(
                                androidx.compose.ui.res.painterResource(R.drawable.splash), null,
                                Modifier.fillMaxSize().background(Color(0xFF0A3FCC)),
                                contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                            )
                        }
                    }
                }
            }
        }
    }
}

// ------------------------------------------------------------------ componentes

@Composable
fun Header(title: String, subtitle: String, onBack: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().background(Blue).padding(16.dp)) {
        if (onBack != null) TextButton(onClick = onBack) { Text(t("btn.changeMode"), color = Color.White) }
        Text(title, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text(subtitle, color = Color(0xFFCFD8FF), fontSize = 13.sp)
    }
}

@Composable
fun StatusPill(text: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(12.dp).background(color, CircleShape))
        Spacer(Modifier.width(8.dp))
        Text(text, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun CheckRow(color: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 3.dp)) {
        Box(Modifier.size(10.dp).background(color, CircleShape))
        Spacer(Modifier.width(8.dp))
        Text(text, fontSize = 14.sp)
    }
}

/** Paleta de fundos claros — cada card pega uma cor diferente (fixa pro mesmo título),
 * só pra separar bem os blocos visualmente, nunca pra carregar significado. */
private val SectionPalette = listOf(
    Color(0xFFE3F2FD), Color(0xFFE8F5E9), Color(0xFFFFF3E0), Color(0xFFF3E5F5),
    Color(0xFFFCE4EC), Color(0xFFE0F2F1), Color(0xFFFFFDE7), Color(0xFFECEFF1),
)

@Composable
fun Section(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, step: Int? = null, content: @Composable () -> Unit) {
    val bg = remember(title) { SectionPalette[(title.hashCode() and 0x7fffffff) % SectionPalette.size] }
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = bg),
        shape = RoundedCornerShape(12.dp),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (step != null) {
                    Box(Modifier.size(22.dp).background(Blue, CircleShape), contentAlignment = Alignment.Center) {
                        Text("$step", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.width(8.dp))
                }
                if (icon != null) {
                    Icon(icon, contentDescription = null, tint = Blue, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                }
                Text(title, fontWeight = FontWeight.Bold, color = Blue)
            }
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

/** Perguntas frequentes — mesma seção usada na tela da Base e na do Cliente. */
@Composable
fun FaqSection() {
    Section(t("faq.title"), icon = Icons.Filled.HelpOutline) {
        listOf(1, 2, 3, 4, 5, 6).forEachIndexed { i, n ->
            if (i > 0) Spacer(Modifier.height(10.dp))
            Text(t("faq.q$n"), fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Text(t("faq.a$n"), fontSize = 13.sp, color = Color.Gray)
        }
    }
}

/** Barra de 3 abas (teto pedido pela reorganização de interface): Conversa, Achar, Rede.
 * Cada aba mostra só o essencial do dia a dia — o resto fica em "Configurações" (⚙). */
@Composable
fun LogsSection() {
    val logs by AppState.logs.collectAsState()
    var open by remember { mutableStateOf(false) }
    Section(t("logs.title"), icon = Icons.Filled.History) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(t("logs.count", logs.size), fontSize = 12.sp, color = Color.Gray)
            Spacer(Modifier.weight(1f))
            TextButton(
                onClick = { open = !open },
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            ) { Text(if (open) t("logs.hide") else t("logs.show"), fontSize = 12.sp) }
        }
        if (open) {
            if (logs.isEmpty()) Text(t("logs.empty"), color = Color.Gray)
            logs.take(60).forEach { Text(it, fontFamily = FontFamily.Monospace, fontSize = 11.sp) }
        }
    }
}

@Composable
fun BatterySection() {
    val ctx = LocalContext.current
    val pm = ctx.getSystemService(PowerManager::class.java)
    var ignoring by remember { mutableStateOf(pm.isIgnoringBatteryOptimizations(ctx.packageName)) }
    if (!ignoring) {
        Section(t("battery.title"), icon = Icons.Filled.Battery5Bar) {
            Text(t("battery.desc"), fontSize = 13.sp)
            Spacer(Modifier.height(6.dp))
            OutlinedButton(onClick = {
                try {
                    @SuppressLint("BatteryLife")
                    val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
                    ctx.startActivity(i)
                } catch (_: Exception) {
                    ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
                ignoring = true
            }) { Text(t("battery.btn")) }
        }
    }
}

@Composable
fun rememberNotifPermission(): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val ctx = LocalContext.current
    return {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}

@Composable
fun RiskDialog(onAccept: () -> Unit, onCancel: () -> Unit) {
    var checked by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(t("risk.title")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(t("risk.text"), fontSize = 14.sp)
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { checked = !checked }) {
                    Checkbox(checked = checked, onCheckedChange = { checked = it })
                    Spacer(Modifier.width(4.dp))
                    Text(t("risk.checkbox"), fontSize = 13.sp)
                }
            }
        },
        confirmButton = { TextButton(onClick = onAccept, enabled = checked) { Text(t("risk.accept")) } },
        dismissButton = { TextButton(onClick = onCancel) { Text(t("btn.cancel")) } },
    )
}

@Composable
fun ConfirmDialog(msg: String, onOk: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        text = { Text(msg) },
        confirmButton = { TextButton(onClick = onOk) { Text(t("btn.confirm")) } },
        dismissButton = { TextButton(onClick = onCancel) { Text(t("btn.back")) } },
    )
}

/** Abre as configurações de VPN do Android (para ligar uma VPN instalada pelo usuário). */
internal fun startActivityVpn(ctx: Context) {
    try { ctx.startActivity(Intent(Settings.ACTION_VPN_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    catch (_: Exception) { try { ctx.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { } }
}

internal fun toast(ctx: Context, msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()

internal fun shareText(ctx: Context, text: String, title: String) {
    val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    ctx.startActivity(Intent.createChooser(i, title))
}

/** Abre a tela de hotspot/compartilhamento do Android (com alternativas se o atalho não existir). */
internal fun openTether(ctx: Context) {
    val list = listOf(
        Intent("android.settings.TETHER_SETTINGS"),
        Intent().setClassName("com.android.settings", "com.android.settings.TetherSettings"),
        Intent(Settings.ACTION_WIRELESS_SETTINGS),
        Intent(Settings.ACTION_SETTINGS),
    )
    for (i in list) {
        try { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return } catch (_: Exception) { }
    }
}

internal fun kindLabel(k: NetUtils.Kind) = when (k) {
    NetUtils.Kind.HOTSPOT -> t("kind.hotspot")
    NetUtils.Kind.BLUETOOTH -> t("kind.bt")
    NetUtils.Kind.USB -> t("kind.usb")
    NetUtils.Kind.LAN -> t("kind.lan")
}

internal fun upstreamLabel(u: String?) = when (u) {
    "wifi" -> t("up.wifi")
    "mobile" -> t("up.mobile")
    "ethernet" -> t("up.ethernet")
    else -> t("up.other")
}

internal fun fmtRemaining(ms: Long): String {
    val m = ms.coerceAtLeast(0L) / 60_000L
    val d = m / 1440
    val h = (m % 1440) / 60
    val mm = m % 60
    return if (d > 0) t("time.dhm", d, h, mm) else t("time.hm", h, mm)
}

// ------------------------------------------------------------------ licença / teste (Base sem plano)

@Composable
fun LicenseScreen(onBack: () -> Unit, onCreator: () -> Unit) {
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    val lic by LicenseManager.active.collectAsState()
    val trialStart by LicenseManager.trialStart.collectAsState()
    val trialEnded by LicenseManager.trialEnded.collectAsState()
    var code by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    var trialAsk by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<String?>(null) }
    val master = remember(code) { code.isNotBlank() && Creator.check(code) }
    val check = remember(code, master) { if (code.isBlank() || master) null else LicenseManager.check(code) }
    val parsed = check?.first
    val err = check?.second
    val myId = LicenseCore.prettyDeviceId(LicenseManager.deviceId)

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header(t("lic.title"), t("lic.subtitle"), onBack)

        lic?.let { l ->
            if (l.start > 0L && LicenseManager.now() > l.end) {
                Section(t("lic.expired.title")) {
                    StatusPill(t("lic.expired", LicenseManager.dayTime(l.end)), Red)
                    Text(t("lic.expired.hint"), fontSize = 13.sp)
                }
            }
        }

        com.tunnelnet.license.PurchaseSection()

        if (LicenseManager.trialAvailable()) {
            Section(t("trial.title")) {
                Text(t("trial.desc"), fontSize = 14.sp)
                Spacer(Modifier.height(8.dp))
                Button(onClick = { trialAsk = true }, modifier = Modifier.fillMaxWidth()) { Text(t("trial.btn")) }
            }
        } else if (trialStart > 0L || trialEnded) {
            Section(t("trial.title")) { StatusPill(t("trial.used"), Grey) }
        }

        Section(t("lic.id.title")) {
            Text(t("lic.id.desc"), fontSize = 13.sp)
            Spacer(Modifier.height(6.dp))
            Text(myId, fontFamily = FontFamily.Monospace, fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Blue)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onClick = { shareText(ctx, t("lic.id.share", myId), t("btn.sendId")) }) { Text(t("btn.sendId")) }
                OutlinedButton(onClick = { clip.setText(AnnotatedString(myId)); toast(ctx, t("toast.copied")) }) { Text(t("btn.copy")) }
            }
        }

        Section(t("lic.code.title")) {
            OutlinedTextField(
                code, { code = it; msg = null }, Modifier.fillMaxWidth(),
                label = { Text(t("lic.code.hint")) }, minLines = 3, maxLines = 5,
            )
            Spacer(Modifier.height(6.dp))
            OutlinedButton(onClick = { clip.getText()?.text?.let { code = it; msg = null } }) { Text(t("btn.paste")) }
            Spacer(Modifier.height(6.dp))
            if (master) {
                StatusPill(t("lic.master.ok"), Green)
                Spacer(Modifier.height(8.dp))
                Button(onClick = { code = ""; onCreator(); toast(ctx, t("lic.activated")) }, modifier = Modifier.fillMaxWidth()) { Text(t("lic.btn.activate")) }
            }
            if (err != null) Text(err, color = Red, fontSize = 13.sp)
            if (parsed != null) {
                StatusPill(t("lic.code.valid", parsed.nights, parsed.maxClients), Green)
                Text(t("lic.code.startInfo"), fontSize = 13.sp)
                Text(t("lic.code.deadline", LicenseManager.day(LicenseManager.activateBy(parsed))), fontSize = 12.sp, color = Color.Gray)
                Spacer(Modifier.height(8.dp))
                Button(onClick = { confirm = true }, modifier = Modifier.fillMaxWidth()) { Text(t("lic.btn.activate")) }
            }
            msg?.let { Text(it, color = Red, fontSize = 13.sp) }
        }

        LogsSection()
        Spacer(Modifier.height(24.dp))
    }

    if (confirm && parsed != null) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(t("lic.confirm.title")) },
            text = { Text(t("lic.confirm", parsed.nights, parsed.maxClients)) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    val r = LicenseManager.activate(code)
                    if (r == null) { code = ""; toast(ctx, t("lic.activated")) } else msg = r
                }) { Text(t("lic.btn.activate")) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(t("btn.back")) } },
        )
    }
    if (trialAsk) {
        AlertDialog(
            onDismissRequest = { trialAsk = false },
            title = { Text(t("trial.title")) },
            text = { Text(t("trial.confirm")) },
            confirmButton = { TextButton(onClick = { trialAsk = false; LicenseManager.startTrial() }) { Text(t("trial.btn")) } },
            dismissButton = { TextButton(onClick = { trialAsk = false }) { Text(t("btn.back")) } },
        )
    }
}

// ------------------------------------------------------------------ apelido do aparelho

/** Apelido que identifica este aparelho no chat e na lista de conectados da Base.
 * Se a pessoa não definir um, o app continua usando o modelo do aparelho (como antes). */
@Composable
fun NicknameSection() {
    var name by remember { mutableStateOf(com.tunnelnet.client.ControlClient.nickname) }
    var saved by remember { mutableStateOf(false) }
    Section(t("nick.title")) {
        Text(t("nick.desc"), fontSize = 13.sp, color = Color.Gray)
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            name, { name = it.take(40); saved = false }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text(t("nick.label")) },
            placeholder = { Text(android.os.Build.MODEL) },
        )
        Spacer(Modifier.height(6.dp))
        Button(onClick = {
            com.tunnelnet.client.ControlClient.nickname = name
            saved = true
        }) { Text(t("nick.save")) }
        if (saved) {
            Spacer(Modifier.height(4.dp))
            Text(t("nick.saved"), fontSize = 12.sp, color = Green)
        }
    }
}

// ------------------------------------------------------------------ gerador de licenças (criador)

@Composable
fun GeneratorSection() {
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val issued by LicenseManager.issued.collectAsState()
    var unlocked by remember { mutableStateOf(LicenseManager.creatorUnlocked()) }
    var pw by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var pwErr by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var friendId by remember { mutableStateOf("") }
    var nights by remember { mutableStateOf(10) }
    var maxClients by remember { mutableStateOf(3) }
    var chatLimit by remember { mutableStateOf(3) }
    var showHelp by remember { mutableStateOf(false) }
    var deadline by remember { mutableStateOf(30) }
    var genErr by remember { mutableStateOf<String?>(null) }
    var created by remember { mutableStateOf<IssuedLicense?>(null) }
    var showChangePw by remember { mutableStateOf(false) }
    var newPw1 by remember { mutableStateOf("") }
    var newPw2 by remember { mutableStateOf("") }
    var changeMsg by remember { mutableStateOf<String?>(null) }

    fun licenseText(it: IssuedLicense) = t(
        "gen.share", it.name, it.nights, it.maxClients, it.chatLimit,
        LicenseManager.day(it.created + it.deadlineDays * 86_400_000L),
        LicenseCore.prettyDeviceId(it.deviceId), it.code,
    )

    Section(t("gen.title")) {
        if (!unlocked) {
            Text(t("gen.locked"), fontSize = 13.sp)
            OutlinedTextField(
                pw, { pw = it; pwErr = false }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(t("creator.pw")) }, visualTransformation = PasswordVisualTransformation(), isError = pwErr,
            )
            if (pwErr) Text(t("creator.wrong"), color = Red, fontSize = 13.sp)
            Spacer(Modifier.height(6.dp))
            Button(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    val ok = withContext(Dispatchers.Default) { LicenseManager.unlockGenerator(pw) }
                    busy = false; pwErr = !ok; unlocked = ok
                    if (ok) pw = ""
                }
            }) { Text(if (busy) t("gen.checking") else t("gen.open")) }
            return@Section
        }
        TextButton(onClick = { showHelp = !showHelp }) { Text(t("gen.help.show")) }
        if (showHelp) {
            Text(t("gen.help.title"), fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(t("gen.help.body"), fontSize = 13.sp, color = Color.Gray)
            Spacer(Modifier.height(8.dp))
        }
        Text(t("gen.hint"), fontSize = 13.sp, color = Color.Gray)
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(t("gen.name")) })
        OutlinedTextField(friendId, { friendId = it; genErr = null }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text(t("gen.deviceId")) })
        TextButton(onClick = {
            clip.getText()?.text?.let { friendId = LicenseCore.prettyDeviceId(LicenseManager.extractDeviceId(it)) }
        }) { Text(t("btn.pasteId")) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(t("gen.nights"), fontWeight = FontWeight.SemiBold)
            listOf(10, 20).forEach { n ->
                TextButton(onClick = { nights = n }) {
                    Text(t("gen.nightsN", n), fontWeight = if (nights == n) FontWeight.Bold else FontWeight.Normal,
                        color = if (nights == n) Blue else Color.Gray)
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(t("gen.devices"), fontWeight = FontWeight.SemiBold)
            OutlinedButton(onClick = { if (maxClients > 1) { maxClients--; if (chatLimit < maxClients) chatLimit = maxClients } }) { Text("−") }
            Text("  $maxClients  ", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            OutlinedButton(onClick = { if (maxClients < 3) { maxClients++; if (chatLimit < maxClients) chatLimit = maxClients } } ) { Text("+") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(t("gen.chat"), fontWeight = FontWeight.SemiBold)
            OutlinedButton(onClick = { if (chatLimit > maxClients) chatLimit-- }) { Text("−") }
            Text("  $chatLimit  ", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            OutlinedButton(onClick = { if (chatLimit < 30) chatLimit++ }) { Text("+") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(t("gen.deadline"), fontWeight = FontWeight.SemiBold)
            listOf(15, 30, 60).forEach { d ->
                TextButton(onClick = { deadline = d }) {
                    Text(t("gen.days", d), fontWeight = if (deadline == d) FontWeight.Bold else FontWeight.Normal,
                        color = if (deadline == d) Blue else Color.Gray)
                }
            }
        }
        genErr?.let { Text(it, color = Red, fontSize = 13.sp) }
        Button(onClick = {
            try {
                created = LicenseManager.generate(name, LicenseManager.extractDeviceId(friendId), nights, deadline, maxClients, chatLimit)
                name = ""; friendId = ""
            } catch (e: Exception) { genErr = e.message ?: "erro" }
        }, modifier = Modifier.fillMaxWidth()) { Text(t("gen.btn")) }

        if (issued.isNotEmpty()) {
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Text(t("gen.issued"), fontWeight = FontWeight.SemiBold)
            issued.forEach { item ->
                Spacer(Modifier.height(6.dp))
                Text(t("gen.item", item.name, item.nights, item.maxClients, item.chatLimit), fontWeight = FontWeight.Bold)
                Text(t("gen.item.sub", LicenseCore.prettyDeviceId(item.deviceId), LicenseManager.dayTime(item.created)),
                    fontSize = 12.sp, color = Color.Gray)
                Row {
                    TextButton(onClick = { shareText(ctx, licenseText(item), t("btn.send")) }) { Text(t("btn.send")) }
                    TextButton(onClick = { LicenseManager.deleteIssued(item.serial) }) { Text(t("btn.remove"), color = Red) }
                }
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        TextButton(onClick = { showChangePw = true; newPw1 = ""; newPw2 = ""; changeMsg = null }) {
            Text(t("gen.changepw"))
        }
    }

    if (showChangePw) {
        AlertDialog(
            onDismissRequest = { showChangePw = false },
            title = { Text(t("gen.changepw")) },
            text = {
                Column {
                    Text(t("gen.changepw.hint"), fontSize = 13.sp, color = Color.Gray)
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(newPw1, { newPw1 = it; changeMsg = null }, Modifier.fillMaxWidth(),
                        singleLine = true, label = { Text(t("gen.newpw")) },
                        visualTransformation = PasswordVisualTransformation())
                    OutlinedTextField(newPw2, { newPw2 = it; changeMsg = null }, Modifier.fillMaxWidth(),
                        singleLine = true, label = { Text(t("gen.newpw2")) },
                        visualTransformation = PasswordVisualTransformation())
                    changeMsg?.let { Text(it, color = Red, fontSize = 13.sp) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    when {
                        newPw1.trim().length < 4 -> changeMsg = t("gen.pw.short")
                        newPw1 != newPw2 -> changeMsg = t("gen.pw.nomatch")
                        LicenseManager.changeCreatorPassword(newPw1) -> showChangePw = false
                        else -> changeMsg = t("gen.pw.fail")
                    }
                }) { Text(t("btn.save")) }
            },
            dismissButton = { TextButton(onClick = { showChangePw = false }) { Text(t("btn.cancel")) } },
        )
    }

    created?.let { c ->
        AlertDialog(
            onDismissRequest = { created = null },
            title = { Text(t("gen.created")) },
            text = {
                Column {
                    Text(t("gen.item", c.name, c.nights, c.maxClients, c.chatLimit))
                    Spacer(Modifier.height(6.dp))
                    Text(c.code, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                }
            },
            confirmButton = { TextButton(onClick = { shareText(ctx, licenseText(c), t("btn.send")); created = null }) { Text(t("btn.send")) } },
            dismissButton = { TextButton(onClick = { clip.setText(AnnotatedString(c.code)); created = null }) { Text(t("btn.copy")) } },
        )
    }
}

// ------------------------------------------------------------------ Mini navegador

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val connected by AppState.clientConnected.collectAsState()
    var address by remember { mutableStateOf("https://www.google.com") }
    var pageTitle by remember { mutableStateOf("") }
    var progress by remember { mutableStateOf(0) }
    var reply by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }

    val webView = remember {
        WebView(ctx).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    if (url != null) address = url
                }
                override fun onPageFinished(view: WebView?, url: String?) {
                    pageTitle = view?.title ?: ""
                    if (url != null) address = url
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) { progress = newProgress }
            }
            loadUrl("https://www.google.com")
        }
    }

    BackHandler { if (webView.canGoBack()) webView.goBack() else onBack() }

    fun open(raw: String) {
        val s = raw.trim()
        if (s.isEmpty()) return
        val url = when {
            s.startsWith("http://") || s.startsWith("https://") -> s
            s.contains(".") && !s.contains(" ") -> "https://$s"
            else -> "https://www.google.com/search?q=" + Uri.encode(s)
        }
        webView.loadUrl(url)
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().background(Blue).padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹", color = Color.White, fontSize = 22.sp) }
            OutlinedTextField(
                value = address,
                onValueChange = { address = it },
                singleLine = true,
                modifier = Modifier.weight(1f),
                textStyle = MaterialTheme.typography.bodySmall.copy(color = Color.White),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { open(address) }),
            )
            TextButton(onClick = { open(address) }) { Text(t("browser.go"), color = Color.White) }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { if (webView.canGoBack()) webView.goBack() }) { Text(t("browser.back")) }
            TextButton(onClick = { webView.reload() }) { Text(t("browser.reload")) }
            Spacer(Modifier.weight(1f))
            Button(enabled = !sending && connected, onClick = {
                sending = true
                reply = t("browser.sending")
                val url = webView.url ?: address
                val title = webView.title ?: pageTitle
                scope.launch {
                    reply = withContext(Dispatchers.IO) {
                        try {
                            val r = ControlClient.sendLink(url, title)
                            val st = r.optInt("status", 0)
                            val ttl = r.optString("title")
                            val er = r.optString("err")
                            if (er.isNotBlank()) t("browser.fail", er) else t("browser.sent", st, ttl.take(80))
                        } catch (e: Exception) {
                            t("browser.fail", e.message ?: e.javaClass.simpleName)
                        }
                    }
                    sending = false
                }
            }) { Text(t("browser.send")) }
        }
        if (progress in 1..99) {
            Box(Modifier.fillMaxWidth().height(3.dp).background(Color(0xFFE0E0E0))) {
                Box(Modifier.fillMaxWidth(progress / 100f).height(3.dp).background(Amber))
            }
        }
        if (!connected) {
            Text(t("browser.offline"), Modifier.fillMaxWidth().background(Color(0xFFFFF3E0)).padding(8.dp),
                fontSize = 12.sp, color = Color(0xFFE65100))
        }
        if (reply.isNotBlank()) {
            Text(reply, Modifier.fillMaxWidth().background(Color(0xFFE8F5E9)).padding(8.dp), fontSize = 12.sp)
        }
        AndroidView(factory = { webView }, modifier = Modifier.fillMaxWidth().weight(1f))
    }
}

// ------------------------------------------------------------------ compartilhar o app

/** Copia o APK para o cache e abre o compartilhamento do Android (Quick Share, Bluetooth…). */
private suspend fun shareApkFile(ctx: Context) {
    val uri = withContext(Dispatchers.IO) {
        val dir = File(ctx.cacheDir, "share").apply { mkdirs() }
        val dst = File(dir, AppShare.FILE_NAME)
        File(ctx.applicationInfo.sourceDir).copyTo(dst, overwrite = true)
        FileProvider.getUriForFile(ctx, ctx.packageName + ".files", dst)
    }
    val i = Intent(Intent.ACTION_SEND)
        .setType("application/vnd.android.package-archive")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(i, t("share.title")))
}

@Composable
fun ShareAppSection() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val running by AppShare.running.collectAsState()
    val urls by AppShare.urls.collectAsState()
    val downloads by AppShare.downloads.collectAsState()
    LaunchedEffect(running) {
        while (running) { AppShare.refresh(); delay(3000) }
    }
    val first = urls.firstOrNull()
    val qr: Bitmap? = remember(first) { first?.let { QrUtils.make(it) } }

    Section(t("share.title"), icon = Icons.Filled.Share, step = 1) {
        Text(t("share.desc"), fontSize = 13.sp)
        Spacer(Modifier.height(4.dp))
        Text(t("share.vpn.warn"), fontSize = 12.sp, color = Color(0xFFB26A00))
        Spacer(Modifier.height(6.dp))
        if (!running) {
            Button(onClick = {
                AppShareService.start(ctx)
                scope.launch { delay(700); if (!AppShare.running.value) toast(ctx, t("share.fail")) }
            }, modifier = Modifier.fillMaxWidth()) { Text(t("share.start")) }
        } else {
            if (qr != null) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Image(qr.asImageBitmap(), contentDescription = "QR", modifier = Modifier.size(220.dp))
                }
                urls.forEach { Text(it, fontFamily = FontFamily.Monospace, fontSize = 14.sp, fontWeight = FontWeight.Bold) }
                Spacer(Modifier.height(6.dp))
                Text(t("share.howto"), fontSize = 13.sp)
            } else {
                StatusPill(t("share.noNet"), Amber)
            }
            Text(t("share.downloads", downloads), fontSize = 12.sp, color = Color.Gray)
            Spacer(Modifier.height(6.dp))
            OutlinedButton(onClick = { AppShareService.stop(ctx) }, modifier = Modifier.fillMaxWidth()) { Text(t("share.stop")) }
        }
        Spacer(Modifier.height(6.dp))
        TextButton(onClick = {
            scope.launch {
                try { shareApkFile(ctx) } catch (e: Exception) { toast(ctx, t("share.fail")) }
            }
        }) { Text(t("share.send")) }
    }
}
