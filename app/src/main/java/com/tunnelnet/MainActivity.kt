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

enum class Screen { HOME, HOST, CLIENT, BROWSER }

/** As 3 abas principais depois que a rede já está no ar (conversa, achar, rede). */
enum class MainTab { CONVERSA, ACHAR, REDE }

class MainActivity : ComponentActivity() {
    override fun onStart() { super.onStart(); AppState.appVisible = true }
    override fun onStop() { AppState.appVisible = false; super.onStop() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Alerts.init(this)
        I18n.init(this)
        Pairing.init(this)
        LicenseManager.init(this)
        ControlClient.initDeviceId(this)
        IntegrityGuard.check(this)
        MeshManager.init(this)
        val prefs = getSharedPreferences("tb", MODE_PRIVATE)
        if (MeshManager.wantedOn() && !MeshManager.isActive() && MeshPerms.btMissing(this).isEmpty()) {
            MeshService.start(this, MeshManager.wantedRole())
        }
        if (AppState.clientSession.value == null) {
            AppState.clientSession.value = Session.parse(prefs.getString("session", null))
        }
        val start = when (prefs.getString("mode", null)) {
            "host" -> Screen.HOST
            "client" -> Screen.CLIENT
            else -> Screen.HOME
        }
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Blue)) {
                Surface(Modifier.fillMaxSize()) {
                    val lang by I18n.lang.collectAsState()
                    var screen by remember { mutableStateOf(start) }
                    var splash by remember { mutableStateOf(savedInstanceState == null) }
                    LaunchedEffect(Unit) { delay(1600); splash = false }
                    Box(Modifier.fillMaxSize()) {
                        key(lang) { App(screen) { screen = it } }
                        if (splash) {
                            Image(
                                androidx.compose.ui.res.painterResource(R.drawable.splash), null,
                                Modifier.fillMaxSize().background(Color(0xFF0A3FCC)),
                                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun App(screen: Screen, setScreen: (Screen) -> Unit) {
    val ctx = LocalContext.current
    val prefs = ctx.getSharedPreferences("tb", Context.MODE_PRIVATE)
    fun go(s: Screen) {
        setScreen(s)
        when (s) {
            Screen.HOST -> prefs.edit().putString("mode", "host").apply()
            Screen.CLIENT -> prefs.edit().putString("mode", "client").apply()
            Screen.HOME -> prefs.edit().remove("mode").apply()
            else -> {}
        }
    }
    BackHandler(enabled = screen == Screen.BROWSER) { setScreen(Screen.CLIENT) }
    Box(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
        when (screen) {
            Screen.HOME -> HomeScreen(onHost = { go(Screen.HOST) }, onClient = { go(Screen.CLIENT) })
            Screen.HOST -> HostScreen(onBack = { go(Screen.HOME) })
            Screen.CLIENT -> ClientScreen(onBack = { go(Screen.HOME) }, onBrowser = { setScreen(Screen.BROWSER) })
            Screen.BROWSER -> BrowserScreen(onBack = { setScreen(Screen.CLIENT) })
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
fun BottomNavBar(tab: MainTab, onTab: (MainTab) -> Unit, onSettings: () -> Unit) {
    NavigationBar(containerColor = Color.White) {
        NavigationBarItem(
            selected = tab == MainTab.CONVERSA,
            onClick = { onTab(MainTab.CONVERSA) },
            icon = { Icon(Icons.Filled.Chat, contentDescription = null) },
            label = { Text(t("nav.chat")) },
            colors = NavigationBarItemDefaults.colors(selectedTextColor = Blue, unselectedTextColor = Grey, selectedIconColor = Blue, unselectedIconColor = Grey, indicatorColor = Color(0xFFE3F2FD)),
        )
        NavigationBarItem(
            selected = tab == MainTab.ACHAR,
            onClick = { onTab(MainTab.ACHAR) },
            icon = { Icon(Icons.Filled.LocationOn, contentDescription = null) },
            label = { Text(t("nav.find")) },
            colors = NavigationBarItemDefaults.colors(selectedTextColor = Blue, unselectedTextColor = Grey, selectedIconColor = Blue, unselectedIconColor = Grey, indicatorColor = Color(0xFFE3F2FD)),
        )
        NavigationBarItem(
            selected = tab == MainTab.REDE,
            onClick = { onTab(MainTab.REDE) },
            icon = { Icon(Icons.Filled.WifiTethering, contentDescription = null) },
            label = { Text(t("nav.network")) },
            colors = NavigationBarItemDefaults.colors(selectedTextColor = Blue, unselectedTextColor = Grey, selectedIconColor = Blue, unselectedIconColor = Grey, indicatorColor = Color(0xFFE3F2FD)),
        )
        NavigationBarItem(
            selected = false,
            onClick = onSettings,
            icon = { Icon(Icons.Filled.Settings, contentDescription = null) },
            label = { Text(t("nav.settings")) },
            colors = NavigationBarItemDefaults.colors(selectedTextColor = Blue, unselectedTextColor = Grey, selectedIconColor = Blue, unselectedIconColor = Grey, indicatorColor = Color(0xFFE3F2FD)),
        )
    }
}

/** Mostrado nas abas Conversa/Achar enquanto a rede ainda não está ligada — explica o
 * que falta e manda direto pra aba Rede, que é onde se liga. */
@Composable
fun NotRunningPlaceholder(networkTabLabel: String, onGoNetwork: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(40.dp))
        Text(t("tab.notRunning"), fontSize = 14.sp, color = Color.Gray)
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick = onGoNetwork) { Text(t("tab.goNetwork", networkTabLabel)) }
    }
}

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
private fun startActivityVpn(ctx: Context) {
    try { ctx.startActivity(Intent(Settings.ACTION_VPN_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    catch (_: Exception) { try { ctx.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { } }
}

private fun toast(ctx: Context, msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()

private fun shareText(ctx: Context, text: String, title: String) {
    val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    ctx.startActivity(Intent.createChooser(i, title))
}

/** Abre a tela de hotspot/compartilhamento do Android (com alternativas se o atalho não existir). */
private fun openTether(ctx: Context) {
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

private fun kindLabel(k: NetUtils.Kind) = when (k) {
    NetUtils.Kind.HOTSPOT -> t("kind.hotspot")
    NetUtils.Kind.BLUETOOTH -> t("kind.bt")
    NetUtils.Kind.USB -> t("kind.usb")
    NetUtils.Kind.LAN -> t("kind.lan")
}

private fun upstreamLabel(u: String?) = when (u) {
    "wifi" -> t("up.wifi")
    "mobile" -> t("up.mobile")
    "ethernet" -> t("up.ethernet")
    else -> t("up.other")
}

private fun fmtRemaining(ms: Long): String {
    val m = ms.coerceAtLeast(0L) / 60_000L
    val d = m / 1440
    val h = (m % 1440) / 60
    val mm = m % 60
    return if (d > 0) t("time.dhm", d, h, mm) else t("time.hm", h, mm)
}

// ------------------------------------------------------------------ início

@Composable
fun HomeScreen(onHost: () -> Unit, onClient: () -> Unit) {
    val ctx = LocalContext.current
    val choice by I18n.choice.collectAsState()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header("TunnelNet", t("home.subtitle"))
        Section(t("home.base.title")) {
            Text(t("home.base.desc"), fontSize = 14.sp)
            Spacer(Modifier.height(10.dp))
            Button(onClick = onHost, modifier = Modifier.fillMaxWidth()) { Text(t("home.base.btn")) }
        }
        Section(t("home.client.title")) {
            Text(t("home.client.desc"), fontSize = 14.sp)
            Spacer(Modifier.height(10.dp))
            Button(onClick = onClient, modifier = Modifier.fillMaxWidth()) { Text(t("home.client.btn")) }
        }
        ShareAppSection()
        Section(t("home.how.title")) { Text(t("home.how.text"), fontSize = 14.sp) }
        Section(t("home.lang")) {
            val opts = listOf("system" to t("lang.system"), "pt" to "Português", "en" to "English", "es" to "Español")
            opts.chunked(2).forEach { row ->
                Row {
                    row.forEach { (code, label) ->
                        TextButton(onClick = { I18n.set(ctx, code) }) {
                            Text(
                                label,
                                fontWeight = if (choice == code) FontWeight.Bold else FontWeight.Normal,
                                color = if (choice == code) Blue else Color.Gray,
                            )
                        }
                    }
                }
            }
            Text(t("home.lang.more"), fontSize = 12.sp, color = Color.Gray)
        }
        Spacer(Modifier.height(24.dp))
    }
}

// ------------------------------------------------------------------ Base (A)

@Composable
fun HostScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = ctx.getSharedPreferences("tb", Context.MODE_PRIVATE)
    var creator by remember { mutableStateOf(LicenseManager.isCreator(ctx)) }
    var askCreator by remember { mutableStateOf(false) }
    var tick by remember { mutableStateOf(0) }
    val running by AppState.hostRunning.collectAsState()
    val lic by LicenseManager.active.collectAsState()
    val trialStart by LicenseManager.trialStart.collectAsState()
    val trialEnded by LicenseManager.trialEnded.collectAsState()
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { LicenseManager.syncTime() }
        while (true) { delay(2000); tick++ }
    }
    val now = remember(tick, lic, trialStart, trialEnded, creator) { LicenseManager.now() }
    val mode = remember(now, running) { LicenseManager.mode(ctx) }
    when {
        askCreator -> CreatorLock(onBack = { askCreator = false }) {
            prefs.edit().putBoolean("creator_ok", true).apply(); creator = true; askCreator = false
        }
        running || mode != LicenseManager.Mode.NONE -> HostPanel(onBack, mode, now)
        else -> LicenseScreen(onBack, onCreator = { prefs.edit().putBoolean("creator_ok", true).apply(); creator = true })
    }
}

@Composable
fun CreatorLock(onBack: () -> Unit, onOk: () -> Unit) {
    var pw by remember { mutableStateOf("") }
    var err by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header(t("creator.title"), t("creator.subtitle"), onBack)
        Section(t("creator.pw")) {
            Text(t("creator.desc"), fontSize = 14.sp)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                pw, { pw = it; err = false }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(t("creator.pw")) }, visualTransformation = PasswordVisualTransformation(), isError = err,
            )
            if (err) Text(t("creator.wrong"), color = Red, fontSize = 13.sp)
            Spacer(Modifier.height(8.dp))
            Button(onClick = { if (Creator.check(pw)) onOk() else err = true }, modifier = Modifier.fillMaxWidth()) {
                Text(t("btn.enter"))
            }
        }
    }
}

@Composable
fun HostPanel(onBack: () -> Unit, mode: LicenseManager.Mode, now: Long) {
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    val prefs = ctx.getSharedPreferences("tb", Context.MODE_PRIVATE)
    val running by AppState.hostRunning.collectAsState()
    val info by AppState.hostInfo.collectAsState()
    val paired by Pairing.devices.collectAsState()
    val views by AppState.devices.collectAsState()
    val stats by AppState.hostStats.collectAsState()
    val chat by AppState.chat.collectAsState()
    val alert by AppState.dataAlert.collectAsState()
    val dailyUsed by AppState.dailyUsedBytes.collectAsState()
    val notice by AppState.hostNotice.collectAsState()
    val lic by LicenseManager.active.collectAsState()
    val trialStart by LicenseManager.trialStart.collectAsState()
    val trialBytes by LicenseManager.trialBytes.collectAsState()
    val askNotif = rememberNotifPermission()
    val meshOn by AppState.meshOn.collectAsState()
    var risk by remember { mutableStateOf<(() -> Unit)?>(null) }
    var confirm by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    var alertMb by remember { mutableStateOf(prefs.getInt("alertMb", 1024)) }
    var dailyCapMb by remember { mutableStateOf(prefs.getInt("dailyCapMb", 2048)) }
    var family by remember { mutableStateOf(prefs.getBoolean("family", false)) }
    var tab by remember { mutableStateOf(MainTab.CONVERSA) }
    var showSettings by remember { mutableStateOf(false) }
    var showMeshRadar by remember { mutableStateOf(false) }
    val ifaces = remember(now) { NetUtils.localIfaces() }
    val internet = remember(now) { NetUtils.hasInternet(ctx) }
    val upstream = remember(now) { NetUtils.upstream(ctx) }
    val conc = remember { NetUtils.staApConcurrency(ctx) }
    val limit = Pairing.limit()
    val qrText = info?.takeIf { it.session.ips.isNotEmpty() }?.qrText
    val qr: Bitmap? = remember(qrText) { qrText?.let { QrUtils.make(it) } }
    val hsName = remember {
        prefs.getString("hsName", null)
            ?: NetUtils.suggestHotspotName().also { prefs.edit().putString("hsName", it).apply() }
    }
    val hsPass = remember {
        prefs.getString("hsPass", null) ?: NetUtils.randomDigits(8).also { prefs.edit().putString("hsPass", it).apply() }
    }
    // O Android não deixa o app ler o nome/senha reais do hotspot do sistema (nem ligá-lo sozinho) —
    // por isso só mostramos o QR depois que a pessoa confirma que configurou o hotspot com ESSE
    // nome/senha (copiando-os pra tela de hotspot do Android) e já ligou. Sem essa confirmação, o
    // QR seria uma aposta, não a rede de verdade.
    var hsConfirmed by remember { mutableStateOf(prefs.getBoolean("hsConfirmed", false)) }
    // QR que já abre a tela de Wi‑Fi do Android pronta pra conectar (nome + senha preenchidos).
    val wifiQr: Bitmap = remember(hsName, hsPass) { QrUtils.make("WIFI:T:WPA;S:$hsName;P:$hsPass;;") }

    Column(Modifier.fillMaxSize()) {
        Header(t("host.title"), t("host.subtitle"), onBack)

        notice?.let {
            if (!running) Text(it, Modifier.fillMaxWidth().background(Color(0xFFFFEBEE)).padding(12.dp), color = Red, fontSize = 13.sp)
        }

        if (showSettings) {
            Box(Modifier.weight(1f)) {
                HostSettingsScreen(
                    onBack = { showSettings = false },
                    mode = mode,
                    alertMb = alertMb, onAlertMb = { alertMb = it; prefs.edit().putInt("alertMb", it).apply() },
                    alert = alert, statsUsed = stats.bytesUp + stats.bytesDown,
                    dailyCapMb = dailyCapMb, onDailyCapMb = { dailyCapMb = it; prefs.edit().putInt("dailyCapMb", it).apply() },
                    dailyUsed = dailyUsed,
                )
            }
        } else {
            Box(Modifier.weight(1f)) {
                when (tab) {
                    MainTab.CONVERSA -> if (running) Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        ChatSection(
                            AppState.visibleTo(chat, "base"), true, t("chat.base"),
                            onSend = { txt, to -> AppState.addChat(t("chat.base"), txt, to = to, fromId = "base") },
                            onBuzz = { to -> AppState.addChat(t("chat.base"), t("chat.buzz.text"), kind = "buzz", to = to, fromId = "base") },
                            onPhoto = { b, cap, to ->
                                val pid = "p" + System.nanoTime().toString(36)
                                AppState.photos[pid] = b
                                AppState.addChat(t("chat.base"), cap, pid, to = to, fromId = "base")
                            },
                            loadPhoto = { AppState.photos[it] },
                            peers = paired.map { p -> Peer(p.deviceId, views[p.deviceId]?.name ?: p.name, null, true) },
                            myId = "base",
                        )
                        SocialSection()
                    } else NotRunningPlaceholder(t("nav.network")) { tab = MainTab.REDE }

                    MainTab.ACHAR -> if (running) Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        val rssiMap by AppState.rssi.collectAsState()
                        val hostPeers = paired.map { p ->
                            val v = views[p.deviceId]
                            Peer(p.deviceId, v?.name ?: p.name, rssiMap[p.deviceId], v != null && now - v.lastSeen < 15_000)
                        }
                        RadarSection(hostPeers, onRing = { p ->
                            AppState.ringQueue[p.id] = true
                            toast(ctx, t("radar.sent", p.name))
                        })
                        Spacer(Modifier.height(4.dp))
                        OutlinedButton(onClick = { showMeshRadar = true }, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                            Icon(Icons.Filled.Groups, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(t("achar.meshRadar"))
                        }
                    } else NotRunningPlaceholder(t("nav.network")) { tab = MainTab.REDE }

                    MainTab.REDE -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        Section(t("plan.title"), icon = Icons.Filled.Security) {
                            when (mode) {
                                LicenseManager.Mode.CREATOR -> StatusPill(t("plan.creator", limit), Green)
                                LicenseManager.Mode.LICENSE -> lic?.let { l ->
                                    if (l.start == 0L) {
                                        StatusPill(t("plan.pending", l.nights, l.maxClients), Amber)
                                        Text(t("plan.pending.hint"), fontSize = 13.sp, color = Color.Gray)
                                    } else {
                                        val elapsedDays = ((now - l.start) / LicenseManager.HOUR / 24).toInt().coerceIn(0, l.nights)
                                        StatusPill(t("plan.active", LicenseManager.dayTime(l.end)), Green)
                                        Text(t("plan.start", LicenseManager.dayTime(l.start)), fontSize = 13.sp)
                                        Text(t("plan.elapsed", elapsedDays, l.nights), fontSize = 13.sp)
                                        Text(t("plan.remaining", fmtRemaining(l.end - now)), fontSize = 13.sp)
                                        Text(t("plan.devices", l.maxClients), fontSize = 13.sp, color = Color.Gray)
                                    }
                                }
                                LicenseManager.Mode.TRIAL -> {
                                    StatusPill(t("plan.trial", fmtRemaining(trialStart + LicenseManager.TRIAL_MS - now)), Amber)
                                    Text(t("plan.trial.data", NetUtils.human(trialBytes), NetUtils.human(LicenseManager.TRIAL_BYTES)), fontSize = 13.sp)
                                    Text(t("plan.trial.limits"), fontSize = 12.sp, color = Color.Gray)
                                }
                                LicenseManager.Mode.NONE -> StatusPill(t("plan.none"), Red)
                            }
                        }

                        Section(t("host.status"), icon = Icons.Filled.PlayArrow) {
                            StatusPill(if (running) t("host.running") else t("host.stopped"), if (running) Green else Red)
                            Spacer(Modifier.height(10.dp))
                            if (!running) {
                                Button(
                                    onClick = { risk = { askNotif(); HostService.start(ctx) } },
                                    enabled = mode != LicenseManager.Mode.NONE,
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text(t("btn.start")) }
                                Spacer(Modifier.height(6.dp))
                                Text(t("host.start.hint"), fontSize = 13.sp, color = Color.Gray)
                            } else {
                                Button(
                                    onClick = { HostService.stop(ctx) },
                                    colors = ButtonDefaults.buttonColors(containerColor = Red),
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text(t("btn.stop")) }
                            }
                        }

                        if (running) {
                            Section(t("qr.title"), icon = Icons.Filled.QrCode, step = 3) {
                                if (qr != null) {
                                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                        Image(qr.asImageBitmap(), contentDescription = "QR", modifier = Modifier.size(260.dp))
                                    }
                                    Text(t("qr.hint"), fontSize = 13.sp, color = Color.Gray)
                                    Spacer(Modifier.height(6.dp))
                                    Text(t("qr.baseIp"), fontWeight = FontWeight.SemiBold)
                                    ifaces.forEach { Text("${kindLabel(it.kind)}: ${it.ip}", fontSize = 13.sp) }
                                } else {
                                    StatusPill(t("qr.waiting"), Amber)
                                }
                                Spacer(Modifier.height(6.dp))
                                Text(t("qr.slots", paired.size, limit), fontWeight = FontWeight.SemiBold)
                                OutlinedButton(onClick = {
                                    confirm = t("qr.new.confirm") to {
                                        risk = { Pairing.resetQr(); AppState.log(t("log.newQr")) }
                                    }
                                }) { Text(t("btn.newQr")) }
                            }

                            Section(t("dev.title", paired.size, limit), icon = Icons.Filled.Groups) {
                                if (paired.isEmpty()) Text(t("dev.none"), color = Color.Gray)
                                paired.forEachIndexed { i, p ->
                                    val v = views[p.deviceId]
                                    val name = v?.name ?: p.name
                                    val online = v != null && now - v.lastSeen < 15_000
                                    if (i > 0) HorizontalDivider(Modifier.padding(vertical = 6.dp))
                                    Text(name, fontWeight = FontWeight.Bold)
                                    StatusPill(if (online) t("dev.online") else t("dev.offline"), if (online) Green else Grey)
                                    if (online && Pairing.netLimit() < limit) {
                                        val netOn = Pairing.netAllowed(p.deviceId)
                                        Text(if (netOn) t("dev.netOn") else t("dev.netOff"), fontSize = 12.sp, color = if (netOn) Green else Amber)
                                    }
                                    if (v != null && v.ip.isNotBlank()) Text(t("dev.ip", v.ip), fontSize = 13.sp)
                                    if (v != null && v.since > 0L) Text(t("dev.since", AppState.hhmm(v.since)), fontSize = 13.sp)
                                    Text(t("dev.traffic", NetUtils.human(v?.up ?: 0L), NetUtils.human(v?.down ?: 0L)), fontSize = 13.sp)
                                    if (i >= limit) Text(t("dev.overLimit"), color = Red, fontSize = 12.sp)
                                    TextButton(onClick = {
                                        confirm = t("dev.disconnect.confirm", name) to {
                                            Pairing.remove(p.deviceId)
                                            AppState.log(t("log.removed", name))
                                        }
                                    }) { Text(t("btn.disconnect"), color = Red) }
                                }
                                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                                Text(t("dev.total", NetUtils.human(stats.bytesUp), NetUtils.human(stats.bytesDown)), fontSize = 13.sp)
                                Text(t("dev.conns", stats.activeTcp, stats.activeUdp), fontSize = 12.sp, color = Color.Gray)
                            }
                        } else {
                            val hs = ifaces.filter { it.kind == NetUtils.Kind.HOTSPOT }
                            val bt = ifaces.filter { it.kind == NetUtils.Kind.BLUETOOTH }
                            val usb = ifaces.filter { it.kind == NetUtils.Kind.USB }
                            val batOk = remember(now) {
                                try { (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(ctx.packageName) } catch (_: Exception) { false }
                            }
                            val ok = StepState.DONE
                            val steps = listOf(
                                Step(if (mode != LicenseManager.Mode.NONE) t("step.plan.ok") else t("step.plan.no"),
                                    if (mode != LicenseManager.Mode.NONE) ok else StepState.REQUIRED, t("step.plan.hint")),
                                Step(if (internet) t("check.internet.ok", upstreamLabel(upstream)) else t("check.internet.no"),
                                    if (internet) ok else StepState.REQUIRED, t("step.internet.hint")),
                                Step(if (hs.isNotEmpty()) t("check.hotspot.ok", hs.joinToString { it.ip }) else t("check.hotspot.no"),
                                    if (hs.isNotEmpty()) ok else StepState.REQUIRED, t("step.hotspot.hint")),
                                Step(when { bt.isNotEmpty() -> t("check.bt.ok", bt.joinToString { it.ip }); usb.isNotEmpty() -> t("check.usb.ok", usb.joinToString { it.ip }); else -> t("step.btusb.no") },
                                    if (bt.isNotEmpty() || usb.isNotEmpty()) ok else StepState.OPTIONAL, t("step.btusb.hint")),
                                Step(when (conc) { true -> t("check.conc.yes"); false -> t("check.conc.no"); null -> t("check.conc.unknown") },
                                    if (conc == true) ok else StepState.OPTIONAL, t("step.conc.hint")),
                                Step(if (batOk) t("step.battery.ok") else t("step.battery.no"),
                                    if (batOk) ok else StepState.OPTIONAL, t("battery.desc")),
                                Step(t("step.start.no"), StepState.REQUIRED, t("host.start.hint")),
                            )
                            StepsSection(t("step.title"), steps)

                            Section(t("vpnhelp.title"), icon = Icons.Filled.Language) {
                                Text(t("vpnhelp.intro"), fontSize = 13.sp)
                                Spacer(Modifier.height(8.dp))
                                listOf("vpnhelp.s1", "vpnhelp.s2", "vpnhelp.s3", "vpnhelp.s4", "vpnhelp.s5").forEachIndexed { i, k ->
                                    Row(Modifier.padding(vertical = 3.dp)) {
                                        Text("${i + 1}.", fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.width(22.dp))
                                        Text(t(k), fontSize = 13.sp)
                                    }
                                }
                                Spacer(Modifier.height(6.dp))
                                Text(t("vpnhelp.limits"), fontSize = 12.sp, color = Color.Gray)
                                OutlinedButton(onClick = { startActivityVpn(ctx) }, modifier = Modifier.fillMaxWidth()) { Text(t("vpnhelp.open")) }
                            }

                            FaqSection()

                            Section(t("family.title"), icon = Icons.Filled.FamilyRestroom) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Switch(checked = family, onCheckedChange = { family = it; prefs.edit().putBoolean("family", it).apply() })
                                    Spacer(Modifier.width(10.dp))
                                    Text(t("family.switch"), Modifier.weight(1f), fontSize = 14.sp)
                                }
                                Text(t("family.desc"), fontSize = 12.sp, color = Color.Gray)
                            }
                        }

                        ShareAppSection()

                        Section(t("tether.title"), icon = Icons.Filled.WifiTethering, step = 2) {
                            Text(t("tether.howto"), fontSize = 13.sp, color = Color.Gray)
                            Spacer(Modifier.height(8.dp))
                            Text(t("check.suggest"), fontSize = 12.sp, color = Color.Gray)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(t("check.suggest.name", hsName), fontSize = 13.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                                TextButton(onClick = { clip.setText(AnnotatedString(hsName)); toast(ctx, t("toast.copied")) }) { Text(t("btn.copy")) }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(t("check.suggest.pass", hsPass), fontSize = 13.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                                TextButton(onClick = { clip.setText(AnnotatedString(hsPass)); toast(ctx, t("toast.copied")) }) { Text(t("btn.copy")) }
                            }
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(onClick = { openTether(ctx) }, modifier = Modifier.fillMaxWidth()) { Text(t("btn.openTether")) }
                            Spacer(Modifier.height(10.dp))
                            HorizontalDivider()
                            Spacer(Modifier.height(10.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Switch(checked = hsConfirmed, onCheckedChange = { hsConfirmed = it; prefs.edit().putBoolean("hsConfirmed", it).apply() })
                                Spacer(Modifier.width(10.dp))
                                Text(t("tether.confirm"), Modifier.weight(1f), fontSize = 13.sp)
                            }
                            if (hsConfirmed) {
                                Spacer(Modifier.height(10.dp))
                                Text(t("tether.qr.hint"), fontSize = 13.sp, color = Color.Gray)
                                Spacer(Modifier.height(6.dp))
                                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                    Image(wifiQr.asImageBitmap(), contentDescription = "QR Wi-Fi", modifier = Modifier.size(200.dp))
                                }
                            } else {
                                Spacer(Modifier.height(6.dp))
                                Text(t("tether.qr.needsConfirm"), fontSize = 12.sp, color = Color.Gray)
                            }
                        }
                        Spacer(Modifier.height(24.dp))
                    }
                }
            }
        }
        BottomNavBar(tab, onTab = { tab = it; showSettings = false }, onSettings = { showSettings = true })
    }

    risk?.let { a -> RiskDialog(onAccept = { risk = null; a() }, onCancel = { risk = null }) }
    confirm?.let { (msg, a) -> ConfirmDialog(msg, onOk = { confirm = null; a() }, onCancel = { confirm = null }) }
    if (showMeshRadar) MeshRadarDialog(onClose = { showMeshRadar = false })
}

/** Tela de Configurações da Base: tudo que não é uso do dia a dia (malha, enviar o app,
 * alerta de consumo, gerador de licença, bateria, logs). */
@Composable
fun HostSettingsScreen(
    onBack: () -> Unit,
    mode: LicenseManager.Mode,
    alertMb: Int, onAlertMb: (Int) -> Unit,
    alert: Boolean, statsUsed: Long,
    dailyCapMb: Int, onDailyCapMb: (Int) -> Unit,
    dailyUsed: Long,
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header(t("settings.title"), t("settings.subtitle"), onBack)
        NicknameSection()
        MeshSection("base", true)
        Section(t("daily.title")) {
            Text(t("daily.desc"), fontSize = 13.sp)
            Spacer(Modifier.height(6.dp))
            Row {
                listOf(512, 1024, 2048, 4096, 0).forEach { mb ->
                    TextButton(onClick = { onDailyCapMb(mb) }) {
                        Text(
                            when { mb == 0 -> t("daily.off"); mb < 1024 -> "$mb MB"; else -> "${mb / 1024} GB" },
                            fontWeight = if (dailyCapMb == mb) FontWeight.Bold else FontWeight.Normal,
                            color = if (dailyCapMb == mb) Blue else Color.Gray,
                        )
                    }
                }
            }
            Text(
                t("daily.used", NetUtils.human(dailyUsed), if (dailyCapMb == 0) t("daily.off") else NetUtils.human(dailyCapMb * 1024L * 1024L)),
                fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            )
        }
        Section(t("alert.title")) {
            Text(t("alert.desc"), fontSize = 13.sp)
            Row {
                listOf(500, 1024, 2048, 5120).forEach { mb ->
                    TextButton(onClick = { onAlertMb(mb) }) {
                        Text(
                            if (mb < 1024) "$mb MB" else "${mb / 1024} GB",
                            fontWeight = if (alertMb == mb) FontWeight.Bold else FontWeight.Normal,
                            color = if (alertMb == mb) Blue else Color.Gray,
                        )
                    }
                }
            }
            Text(t("alert.used", NetUtils.human(dailyUsed)), fontSize = 13.sp)
            if (alert) Text(t("alert.reached"), Modifier.fillMaxWidth().background(Color(0xFFFFEBEE)).padding(8.dp), color = Red, fontSize = 13.sp)
        }
        if (mode == LicenseManager.Mode.CREATOR) GeneratorSection()
        BatterySection()
        LogsSection()
        Spacer(Modifier.height(24.dp))
    }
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
    var maxClients by remember { mutableStateOf(4) }
    var chatLimit by remember { mutableStateOf(4) }
    var deadline by remember { mutableStateOf(30) }
    var genErr by remember { mutableStateOf<String?>(null) }
    var created by remember { mutableStateOf<IssuedLicense?>(null) }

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
            OutlinedButton(onClick = { if (maxClients < 10) { maxClients++; if (chatLimit < maxClients) chatLimit = maxClients } } ) { Text("+") }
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

// ------------------------------------------------------------------ Cliente

@Composable
fun ClientScreen(onBack: () -> Unit, onBrowser: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val running by AppState.clientRunning.collectAsState()
    val connected by AppState.clientConnected.collectAsState()
    val status by AppState.clientStatus.collectAsState()
    val session by AppState.clientSession.collectAsState()
    val hostIp by AppState.clientHostIp.collectAsState()
    val since by AppState.clientSince.collectAsState()
    val stats by AppState.clientStats.collectAsState()
    val wifiChat by AppState.clientChat.collectAsState()
    val meshChat by AppState.meshChat.collectAsState()
    val meshOn by AppState.meshOn.collectAsState()
    val meshCtl = rememberMeshController("client")
    val chat = remember(wifiChat, meshChat) {
        val seen = HashSet<String>()
        (wifiChat + meshChat).filter { it.uid.isEmpty() || seen.add(it.uid) }.sortedBy { it.time }
    }
    val peers by AppState.clientPeers.collectAsState()
    val askNotif = rememberNotifPermission()
    val prefs = ctx.getSharedPreferences("tb", Context.MODE_PRIVATE)
    var pendingFresh by remember { mutableStateOf(false) }
    var risk by remember { mutableStateOf<(() -> Unit)?>(null) }
    var choice by remember { mutableStateOf<Session?>(null) }
    var nickPrompt by remember { mutableStateOf<Session?>(null) }
    var trafficMode by remember { mutableStateOf(prefs.getString("trafficMode", "essential") ?: "essential") }
    var trafficRisk by remember { mutableStateOf(false) }
    var tab by remember { mutableStateOf(AppState.pendingClientTab ?: MainTab.CONVERSA) }
    var showSettings by remember { mutableStateOf(false) }
    var showMeshRadar by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { AppState.pendingClientTab = null }
    var meshWanted by remember { mutableStateOf(prefs.getBoolean("meshWanted", false)) }

    val vpnLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val s = AppState.clientSession.value
        if (r.resultCode == android.app.Activity.RESULT_OK && s != null) {
            ClientVpnService.start(ctx, s, pendingFresh)
        } else {
            AppState.log(t("client.vpnDenied"))
            toast(ctx, t("client.vpnDenied"))
        }
    }

    fun connect(s: Session, fresh: Boolean) {
        askNotif()
        pendingFresh = fresh
        val i = VpnService.prepare(ctx)
        if (i != null) vpnLauncher.launch(i) else ClientVpnService.start(ctx, s, fresh)
    }

    fun proceed(s: Session, fresh: Boolean) {
        val acc = HashSet(prefs.getStringSet("famAcc", emptySet()) ?: emptySet())
        if (s.family && s.baseId in acc) connect(s, fresh)
        else risk = {
            if (s.family) prefs.edit().putStringSet("famAcc", acc + s.baseId).apply()
            connect(s, fresh)
        }
    }

    val scanLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        val txt = result.contents ?: return@rememberLauncherForActivityResult
        val s = Session.parse(txt)
        if (s == null) {
            toast(ctx, t("client.qr.invalid"))
            return@rememberLauncherForActivityResult
        }
        prefs.edit().putString("session", s.toJson()).apply()
        AppState.clientSession.value = s
        AppState.log(t("log.qr", s.hostName))
        if (AppState.clientRunning.value) ClientVpnService.stop(ctx)
        nickPrompt = s
    }

    fun scan() {
        scanLauncher.launch(
            ScanOptions()
                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setPrompt(t("scan.prompt"))
                .setBeepEnabled(false)
                .setOrientationLocked(false)
        )
    }

    val onWifi = remember(status, connected, running) {
        try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true }
        } catch (_: Exception) { false }
    }
    val batOkC = remember(status, connected) {
        try { (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(ctx.packageName) } catch (_: Exception) { false }
    }
    fun bg(block: () -> Unit) {
        scope.launch {
            val e = withContext(Dispatchers.IO) { try { block(); null } catch (ex: Exception) { ex.message ?: "erro" } }
            if (e != null) toast(ctx, t("chat.fail", e))
        }
    }

    val active = running || meshOn

    Column(Modifier.fillMaxSize()) {
        Header(t("client.title"), t("client.subtitle"), onBack)

        if (showSettings) {
            Box(Modifier.weight(1f)) {
                ClientSettingsScreen(
                    onBack = { showSettings = false },
                    trafficMode = trafficMode,
                    onEssential = { trafficMode = "essential"; prefs.edit().putString("trafficMode", "essential").apply() },
                    onRequestAll = { trafficRisk = true },
                    running = running, meshWanted = meshWanted,
                )
            }
        } else {
            Box(Modifier.weight(1f)) {
                when (tab) {
                    MainTab.CONVERSA -> if (active) Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        ChatSection(
                            chat, connected || meshOn, ControlClient.deviceName,
                            onSend = { txt, to -> bg { MeshManager.clientSend(txt, to = to) } },
                            onBuzz = { to -> bg { MeshManager.clientSend(t("chat.buzz.text"), "buzz", to) } },
                            onPhoto = { b, cap, to -> bg { MeshManager.clientSendPhoto(b, cap, to) } },
                            loadPhoto = { AppState.meshPhotos[it] ?: ControlClient.fetchPhoto(it) },
                            peers = peers, basePeerId = "base", baseLabel = t("radar.base"),
                            myId = AppState.deviceId,
                        )
                        SocialSection()
                    } else NotRunningPlaceholder(t("nav.network")) { tab = MainTab.REDE }

                    MainTab.ACHAR -> if (connected) Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        RadarSection(
                            peers,
                            onRing = { p -> bg { ControlClient.sendRing(p.id) }; toast(ctx, t("radar.sent", p.name)) },
                            onRingBase = { bg { ControlClient.sendRing("base") }; toast(ctx, t("radar.sent", t("radar.base"))) },
                        )
                        Spacer(Modifier.height(4.dp))
                        OutlinedButton(onClick = { showMeshRadar = true }, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                            Icon(Icons.Filled.Groups, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(t("achar.meshRadar"))
                        }
                    } else NotRunningPlaceholder(t("nav.network")) { tab = MainTab.REDE }

                    MainTab.REDE -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        if (!active) {
                            StepsSection(t("step.title"), listOf(
                                Step(if (onWifi || connected) t("cstep.wifi.ok") else t("cstep.wifi.no"),
                                    if (onWifi || connected) StepState.DONE else StepState.REQUIRED, t("cstep.wifi.hint")),
                                Step(if (session != null) t("cstep.qr.ok") else t("cstep.qr.no"),
                                    if (session != null) StepState.DONE else StepState.REQUIRED, t("cstep.qr.hint")),
                                Step(t("cstep.conn.no"), StepState.REQUIRED, t("cstep.conn.hint")),
                                Step(if (batOkC) t("step.battery.ok") else t("step.battery.no"),
                                    if (batOkC) StepState.DONE else StepState.OPTIONAL, t("battery.desc")),
                            ))
                        }

                        Section(t("host.status"), icon = Icons.Filled.PlayArrow) {
                            StatusPill(status.ifBlank { t("client.idle") }, when { connected -> Green; running -> Amber; else -> Red })
                            hostIp?.let { Text(t("client.base", it), fontSize = 13.sp) }
                            since?.let { if (connected) Text(t("dev.since", AppState.hhmm(it)), fontSize = 13.sp) }
                            Spacer(Modifier.height(10.dp))
                            if (!running) {
                                Button(onClick = { scan() }, modifier = Modifier.fillMaxWidth()) { Text(t("client.scan")) }
                                session?.let { s ->
                                    Spacer(Modifier.height(6.dp))
                                    OutlinedButton(
                                        onClick = { proceed(s, prefs.getBoolean("fresh", false)) },
                                        modifier = Modifier.fillMaxWidth(),
                                    ) { Text(t("client.reconnect", s.hostName)) }
                                }
                                Spacer(Modifier.height(6.dp))
                                Text(t("client.before"), fontSize = 13.sp, color = Color.Gray)
                            } else {
                                Button(
                                    onClick = { ClientVpnService.stop(ctx) },
                                    colors = ButtonDefaults.buttonColors(containerColor = Red),
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text(t("client.disconnect")) }
                                Spacer(Modifier.height(6.dp))
                                OutlinedButton(onClick = { scan() }, modifier = Modifier.fillMaxWidth()) { Text(t("client.scanOther")) }
                            }
                        }

                        if (running) {
                            Section(t("client.traffic")) {
                                Text(t("client.allApps"), fontSize = 13.sp)
                                Text(t("client.sent", NetUtils.human(stats.txBytes)), fontSize = 13.sp)
                                Text(t("client.recv", NetUtils.human(stats.rxBytes)), fontSize = 13.sp)
                            }
                        }

                        Section(t("browser.title"), icon = Icons.Filled.Language) {
                            Text(t("browser.desc"), fontSize = 13.sp)
                            Spacer(Modifier.height(6.dp))
                            Button(onClick = onBrowser, modifier = Modifier.fillMaxWidth()) { Text(t("browser.open")) }
                        }

                        FaqSection()
                        Spacer(Modifier.height(24.dp))
                    }
                }
            }
        }
        BottomNavBar(tab, onTab = { tab = it; showSettings = false }, onSettings = { showSettings = true })
    }

    risk?.let { a -> RiskDialog(onAccept = { risk = null; a() }, onCancel = { risk = null }) }
    nickPrompt?.let { s ->
        var name by remember(s) { mutableStateOf(ControlClient.nickname) }
        AlertDialog(
            onDismissRequest = { },
            title = { Text(t("nick.title")) },
            text = {
                Column {
                    Text(t("nick.desc"), fontSize = 13.sp, color = Color.Gray)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        name, { name = it.take(40) }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text(t("nick.label")) },
                        placeholder = { Text(android.os.Build.MODEL) },
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    ControlClient.nickname = name
                    nickPrompt = null
                    choice = s
                }) { Text(t("btn.continue")) }
            },
        )
    }
    choice?.let { s ->
        AlertDialog(
            onDismissRequest = { choice = null },
            title = { Text(t("mesh.choice.title")) },
            text = {
                Column {
                    Text(t("mesh.choice.desc"), fontSize = 14.sp)
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = { choice = null; meshWanted = true; prefs.edit().putBoolean("meshWanted", true).apply(); proceed(s, true); meshCtl.enable() },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(t("mesh.choice.mesh")) }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { choice = null; meshWanted = false; prefs.edit().putBoolean("meshWanted", false).apply(); proceed(s, true) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(t("mesh.choice.normal")) }
                    Spacer(Modifier.height(6.dp))
                    Text(t("mesh.choice.note"), fontSize = 12.sp, color = Color.Gray)
                }
            },
            confirmButton = { TextButton(onClick = { choice = null }) { Text(t("btn.back")) } },
        )
    }
    if (trafficRisk) {
        AlertDialog(
            onDismissRequest = { trafficRisk = false },
            title = { Text(t("traffic.risk.title")) },
            text = { Text(t("traffic.risk.text"), fontSize = 14.sp) },
            confirmButton = {
                TextButton(onClick = {
                    trafficRisk = false; trafficMode = "all"; prefs.edit().putString("trafficMode", "all").apply()
                }) { Text(t("traffic.risk.accept"), color = Red) }
            },
            dismissButton = { TextButton(onClick = { trafficRisk = false }) { Text(t("btn.cancel")) } },
        )
    }
    if (showMeshRadar) MeshRadarDialog(onClose = { showMeshRadar = false })
}

/** Tela de Configurações do Cliente: malha, apps permitidos, bateria, logs. */
@Composable
fun ClientSettingsScreen(
    onBack: () -> Unit,
    trafficMode: String, onEssential: () -> Unit, onRequestAll: () -> Unit,
    running: Boolean, meshWanted: Boolean,
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header(t("settings.title"), t("settings.subtitle"), onBack)
        NicknameSection()
        MeshSection("client", true)
        Section(t("traffic.title")) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (trafficMode == "essential") Button(onClick = {}, Modifier.weight(1f)) { Text(t("traffic.essential.name"), fontSize = 13.sp) }
                else OutlinedButton(onClick = onEssential, Modifier.weight(1f)) { Text(t("traffic.essential.name"), fontSize = 13.sp) }
                Spacer(Modifier.width(8.dp))
                if (trafficMode == "all") Button(onClick = {}, Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = Red)) { Text(t("traffic.all.name"), fontSize = 13.sp) }
                else OutlinedButton(onClick = onRequestAll, Modifier.weight(1f)) { Text(t("traffic.all.name"), fontSize = 13.sp) }
            }
            Spacer(Modifier.height(8.dp))
            Text(if (trafficMode == "essential") t("traffic.essential.desc") else t("traffic.all.desc"), fontSize = 12.sp, color = Color.Gray)
            if (running) Text(t("traffic.reconnect"), fontSize = 12.sp, color = Amber)
            Spacer(Modifier.height(8.dp))
            Text(if (meshWanted) t("mesh.status.on") else t("mesh.status.off"), fontSize = 13.sp)
        }
        BatterySection()
        LogsSection()
        Spacer(Modifier.height(24.dp))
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
        BottomNavBar(
            tab = MainTab.REDE,
            onTab = { AppState.pendingClientTab = it; onBack() },
            onSettings = { AppState.pendingClientTab = MainTab.REDE; onBack() },
        )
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
