package com.tunnelbridge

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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.tunnelbridge.client.ClientVpnService
import com.tunnelbridge.client.ControlClient
import com.tunnelbridge.host.Access
import com.tunnelbridge.host.AccessStore
import com.tunnelbridge.host.HostService
import com.tunnelbridge.license.IssuedLicense
import com.tunnelbridge.license.LicenseCore
import com.tunnelbridge.license.LicenseManager
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import kotlinx.coroutines.delay
import androidx.compose.material3.AlertDialog
import androidx.compose.ui.text.input.PasswordVisualTransformation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Blue = Color(0xFF0B3D91)
private val Green = Color(0xFF2E7D32)
private val Red = Color(0xFFC62828)
private val Amber = Color(0xFFF9A825)

enum class Screen { HOME, HOST, CLIENT, BROWSER }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("tb", MODE_PRIVATE)
        AccessStore.init(this)
        LicenseManager.init(this)
        ControlClient.initDeviceId(this)
        if (AppState.clientCode.value.isBlank()) AppState.clientCode.value = prefs.getString("code", "") ?: ""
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
                Surface(Modifier.fillMaxSize()) { App(start) }
            }
        }
    }
}

@Composable
fun App(start: Screen) {
    val ctx = LocalContext.current
    var screen by remember { mutableStateOf(start) }
    val prefs = ctx.getSharedPreferences("tb", Context.MODE_PRIVATE)
    fun go(s: Screen) {
        screen = s
        when (s) {
            Screen.HOST -> prefs.edit().putString("mode", "host").apply()
            Screen.CLIENT -> prefs.edit().putString("mode", "client").apply()
            Screen.HOME -> prefs.edit().remove("mode").apply()
            else -> {}
        }
    }
    BackHandler(enabled = screen == Screen.BROWSER) { screen = Screen.CLIENT }

    Box(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
        when (screen) {
            Screen.HOME -> HomeScreen(onHost = { go(Screen.HOST) }, onClient = { go(Screen.CLIENT) })
            Screen.HOST -> HostScreen(onBack = { go(Screen.HOME) })
            Screen.CLIENT -> ClientScreen(onBack = { go(Screen.HOME) }, onBrowser = { screen = Screen.BROWSER })
            Screen.BROWSER -> BrowserScreen(onBack = { screen = Screen.CLIENT })
        }
    }
}

// ------------------------------------------------------------------ comuns

@Composable
fun Header(title: String, subtitle: String, onBack: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().background(Blue).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) {
                TextButton(onClick = onBack) { Text("‹ Trocar modo", color = Color.White) }
                Spacer(Modifier.width(4.dp))
            }
        }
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
fun Section(title: String, content: @Composable () -> Unit) {
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFF4F6FB)),
        shape = RoundedCornerShape(12.dp),
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(title, fontWeight = FontWeight.Bold, color = Blue)
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
fun LogsSection() {
    val logs by AppState.logs.collectAsState()
    Section("Registro (logs)") {
        if (logs.isEmpty()) Text("Sem eventos ainda.", color = Color.Gray)
        logs.take(60).forEach {
            Text(it, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
        }
    }
}

@Composable
fun BatterySection() {
    val ctx = LocalContext.current
    val pm = ctx.getSystemService(PowerManager::class.java)
    var ignoring by remember { mutableStateOf(pm.isIgnoringBatteryOptimizations(ctx.packageName)) }
    if (!ignoring) {
        Section("Estabilidade") {
            Text("Para não ser encerrado com a tela bloqueada, libere o app da otimização de bateria.", fontSize = 13.sp)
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
            }) { Text("Liberar otimização de bateria") }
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

// ------------------------------------------------------------------ início

@Composable
fun HomeScreen(onHost: () -> Unit, onClient: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header("TunnelBridge", "Escolha a função deste aparelho")
        Section("Aparelho A — Gateway") {
            Text("Este celular tem internet e o Hotspot ligado, cria os códigos dos aparelhos clientes e encaminha o tráfego deles. Precisa de uma licença ativa.", fontSize = 14.sp)
            Spacer(Modifier.height(10.dp))
            Button(onClick = onHost, modifier = Modifier.fillMaxWidth()) { Text("Usar como Aparelho A") }
        }
        Section("Aparelho cliente (B, C, D, E, F…)") {
            Text("Conecte no Hotspot do Aparelho A, digite o seu código de acesso e leia o QR Code.", fontSize = 14.sp)
            Spacer(Modifier.height(10.dp))
            Button(onClick = onClient, modifier = Modifier.fillMaxWidth()) { Text("Usar como aparelho cliente") }
        }
    }
}

// ------------------------------------------------------------------ Aparelho A

@Composable
fun HostScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = ctx.getSharedPreferences("tb", Context.MODE_PRIVATE)
    var creator by remember { mutableStateOf(prefs.getBoolean("creator_ok", false)) }
    var askCreator by remember { mutableStateOf(false) }
    var tick by remember { mutableStateOf(0) }
    val lic by LicenseManager.active.collectAsState()
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { LicenseManager.syncTime() }
        while (true) { delay(5000); tick++ }
    }
    @Suppress("UNUSED_VARIABLE") val t = tick + (lic?.serial ?: 0)
    when {
        askCreator -> CreatorLock({ askCreator = false }) {
            prefs.edit().putBoolean("creator_ok", true).apply(); creator = true; askCreator = false
        }
        creator || LicenseManager.state() == LicenseManager.State.ACTIVE -> HostPanel(onBack, creator)
        else -> LicenseScreen(onBack, onCreator = { askCreator = true })
    }
}

@Composable
fun CreatorLock(onBack: () -> Unit, onOk: () -> Unit) {
    var pw by remember { mutableStateOf("") }
    var err by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header("Aparelho A — Criador", "Acesso restrito", onBack)
        Section("Senha do criador") {
            Text("O modo Aparelho A é exclusivo do criador. Digite a senha mestra (pedida só uma vez neste aparelho).", fontSize = 14.sp)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                pw, { pw = it; err = false }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Senha mestra") }, visualTransformation = PasswordVisualTransformation(),
                isError = err,
            )
            if (err) Text("Senha incorreta", color = Red, fontSize = 13.sp)
            Spacer(Modifier.height(8.dp))
            Button(onClick = { if (Creator.check(pw)) onOk() else err = true }, modifier = Modifier.fillMaxWidth()) {
                Text("Entrar")
            }
        }
    }
}

@Composable
fun HostPanel(onBack: () -> Unit, creator: Boolean) {
    val ctx = LocalContext.current
    val running by AppState.hostRunning.collectAsState()
    val info by AppState.hostInfo.collectAsState()
    val clients by AppState.hostClients.collectAsState()
    val inbox by AppState.hostInbox.collectAsState()
    val stats by AppState.hostStats.collectAsState()
    val askNotif = rememberNotifPermission()
    var msg by remember { mutableStateOf("") }

    val qr: Bitmap? = remember(info?.qrText, info?.session?.ips) {
        info?.takeIf { it.session.ips.isNotEmpty() }?.let { QrUtils.make(it.qrText) }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header(if (creator) "Aparelho A — Criador" else "Aparelho A", "Controla os acessos e compartilha a conexão", onBack)

        Section("Licença") {
            val lic by LicenseManager.active.collectAsState()
            if (creator) StatusPill("Modo criador — sem limite de prazo", Green)
            else lic?.let {
                StatusPill("Licença ativa até ${LicenseManager.dayTime(it.end)}", Green)
                Text("${it.nights} noites · até ${it.maxClients} aparelhos clientes · início ${LicenseManager.dayTime(it.start)}", fontSize = 13.sp, color = Color.Gray)
                Text("Ao vencer, o gateway desliga e é preciso um código novo.", fontSize = 13.sp, color = Color.Gray)
            }
        }

        Section("Status") {
            StatusPill(if (running) "Gateway ativo" else "Gateway parado", if (running) Green else Red)
            Spacer(Modifier.height(10.dp))
            if (!running) {
                Button(onClick = { askNotif(); HostService.start(ctx) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Iniciar gateway")
                }
                Spacer(Modifier.height(6.dp))
                Text("Antes: ligue a internet (Wi‑Fi ou dados) e o Hotspot deste aparelho.", fontSize = 13.sp, color = Color.Gray)
            } else {
                Button(
                    onClick = { HostService.stop(ctx) },
                    colors = ButtonDefaults.buttonColors(containerColor = Red),
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Parar gateway") }
            }
        }

        if (running) {
            Section("QR Code de pareamento") {
                if (qr != null) {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Image(qr.asImageBitmap(), contentDescription = "QR Code", modifier = Modifier.size(280.dp))
                    }
                    Spacer(Modifier.height(8.dp))
                    val s = info!!.session
                    Text("IP(s): ${s.ips.joinToString()}", fontSize = 13.sp)
                    Text("Portas: SOCKS5 ${s.socksPort} · controle ${s.ctlPort}", fontSize = 13.sp)
                    Text("Cada aparelho cliente precisa do próprio código de acesso (abaixo).", fontSize = 13.sp, color = Color.Gray)
                } else {
                    StatusPill("Ative o Hotspot — o QR aparece sozinho", Amber)
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(onClick = {
                        try { ctx.startActivity(Intent("android.settings.TETHER_SETTINGS")) }
                        catch (_: Exception) { ctx.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }
                    }) { Text("Abrir configurações do Hotspot") }
                }
            }

            Section("Aparelhos conectados") {
                val now = System.currentTimeMillis()
                if (clients.isEmpty()) Text("Nenhum ainda.", color = Color.Gray)
                clients.values.sortedByDescending { it.lastSeen }.forEach {
                    val age = (now - it.lastSeen) / 1000
                    val online = age < 20
                    StatusPill("${it.device} (${it.ip})", if (online) Green else Amber)
                    Text("Visto há ${age}s  ${it.info}", fontSize = 12.sp, color = Color.Gray)
                    Spacer(Modifier.height(4.dp))
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Text("Conexões TCP ativas: ${stats.activeTcp} · sessões UDP: ${stats.activeUdp}", fontSize = 13.sp)
                Text("Total de conexões: ${stats.totalConnections}", fontSize = 13.sp)
                Text("Enviado à internet: ${NetUtils.human(stats.bytesUp)} · Recebido: ${NetUtils.human(stats.bytesDown)}", fontSize = 13.sp)
            }

            Section("Mensagem para os aparelhos clientes") {
                OutlinedTextField(msg, { msg = it }, Modifier.fillMaxWidth(), label = { Text("Texto") })
                Spacer(Modifier.height(6.dp))
                Button(onClick = {
                    if (msg.isNotBlank()) {
                        AppState.outbox.add(msg.trim()); AppState.log("Mensagem enfileirada para o B")
                        msg = ""
                        Toast.makeText(ctx, "Será entregue ao próximo aparelho que conectar (até 5 s)", Toast.LENGTH_SHORT).show()
                    }
                }) { Text("Enviar") }
            }

            Section("Recebido dos aparelhos clientes") {
                if (inbox.isEmpty()) Text("Nada recebido ainda.", color = Color.Gray)
                inbox.forEach { Text(it, fontSize = 13.sp); Spacer(Modifier.height(4.dp)) }
            }
        }
        AccessSection()
        if (creator) GeneratorSection()
        BatterySection()
        LogsSection()
        Spacer(Modifier.height(24.dp))
    }
}

// ------------------------------------------------------------------ Aparelho B

@Composable
fun ClientScreen(onBack: () -> Unit, onBrowser: () -> Unit) {
    val ctx = LocalContext.current
    val running by AppState.clientRunning.collectAsState()
    val connected by AppState.clientConnected.collectAsState()
    val status by AppState.clientStatus.collectAsState()
    val session by AppState.clientSession.collectAsState()
    val hostIp by AppState.clientHostIp.collectAsState()
    val stats by AppState.clientStats.collectAsState()
    val apps by AppState.clientApps.collectAsState()
    val inbox by AppState.clientInbox.collectAsState()
    val access by AppState.clientAccess.collectAsState()
    val askNotif = rememberNotifPermission()
    val prefs = ctx.getSharedPreferences("tb", Context.MODE_PRIVATE)
    var codeText by remember { mutableStateOf(AccessStore.pretty(AppState.clientCode.value)) }

    val vpnLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val s = AppState.clientSession.value
        if (r.resultCode == android.app.Activity.RESULT_OK && s != null) {
            ClientVpnService.start(ctx, s)
        } else {
            AppState.log("Permissão de VPN não concedida")
            Toast.makeText(ctx, "É preciso aceitar a permissão de VPN", Toast.LENGTH_LONG).show()
        }
    }

    fun connect(s: Session) {
        if (AppState.clientCode.value.length != 8) {
            Toast.makeText(ctx, "Digite o seu código de acesso (8 caracteres)", Toast.LENGTH_LONG).show()
            return
        }
        askNotif()
        val i = VpnService.prepare(ctx)
        if (i != null) vpnLauncher.launch(i) else ClientVpnService.start(ctx, s)
    }

    val scanLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        val s = Session.parse(result.contents)
        if (result.contents == null) return@rememberLauncherForActivityResult
        if (s == null) {
            Toast.makeText(ctx, "QR Code inválido — use o QR do TunnelBridge (Aparelho A)", Toast.LENGTH_LONG).show()
            return@rememberLauncherForActivityResult
        }
        prefs.edit().putString("session", s.toJson()).apply()
        AppState.clientSession.value = s
        AppState.log("QR lido: ${s.hostName} ${s.ips.joinToString()}")
        if (running) ClientVpnService.stop(ctx)
        connect(s)
    }

    fun scan() {
        val o = ScanOptions()
            .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            .setPrompt("Aponte para o QR Code exibido no Aparelho A")
            .setBeepEnabled(false)
            .setOrientationLocked(false)
        scanLauncher.launch(o)
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header("Aparelho cliente", "WhatsApp, Instagram, Chrome, Internet e mini navegador pelo A", onBack)

        Section("Status") {
            StatusPill(status, when { connected -> Green; running -> Amber; else -> Red })
            if (hostIp != null) Text("Aparelho A: $hostIp", fontSize = 13.sp)
            if (access != null) Text(access!!, fontSize = 13.sp)
            Spacer(Modifier.height(10.dp))
            if (!running) {
                OutlinedTextField(
                    value = codeText,
                    onValueChange = {
                        val n = AccessStore.normalize(it).take(8)
                        codeText = AccessStore.pretty(n)
                        AppState.clientCode.value = n
                        prefs.edit().putString("code", n).apply()
                    },
                    label = { Text("Código de acesso (fornecido pelo criador)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Button(onClick = { scan() }, modifier = Modifier.fillMaxWidth()) { Text("Ler QR Code do Aparelho A") }
                val s = session
                if (s != null) {
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(onClick = { connect(s) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Reconectar à última sessão (${s.hostName})")
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text("Antes: conecte este aparelho ao Wi‑Fi (Hotspot) do Aparelho A. Recomendado: dados móveis desligados. O código funciona em um único aparelho e só no período liberado.", fontSize = 13.sp, color = Color.Gray)
            } else {
                Button(
                    onClick = { ClientVpnService.stop(ctx) },
                    colors = ButtonDefaults.buttonColors(containerColor = Red),
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Desconectar") }
                Spacer(Modifier.height(6.dp))
                OutlinedButton(onClick = { scan() }, modifier = Modifier.fillMaxWidth()) { Text("Ler outro QR Code") }
            }
        }

        Section("Mini Navegador") {
            Text("Navega pelo túnel e permite enviar links ao Aparelho A.", fontSize = 13.sp)
            Spacer(Modifier.height(6.dp))
            Button(onClick = onBrowser, modifier = Modifier.fillMaxWidth()) { Text("Abrir mini navegador") }
        }

        if (running) {
            Section("Tráfego no túnel") {
                Text("Apps no túnel: ${apps.joinToString().ifBlank { "—" }}", fontSize = 13.sp)
                Text("Enviado: ${NetUtils.human(stats.txBytes)} (${stats.txPackets} pacotes)", fontSize = 13.sp)
                Text("Recebido: ${NetUtils.human(stats.rxBytes)} (${stats.rxPackets} pacotes)", fontSize = 13.sp)
            }
        }

        Section("Mensagens do Aparelho A") {
            if (inbox.isEmpty()) Text("Nenhuma.", color = Color.Gray)
            inbox.forEach { Text(it, fontSize = 13.sp); Spacer(Modifier.height(4.dp)) }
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

    BackHandler {
        if (webView.canGoBack()) webView.goBack() else onBack()
    }

    fun open(raw: String) {
        val t = raw.trim()
        if (t.isEmpty()) return
        val url = when {
            t.startsWith("http://") || t.startsWith("https://") -> t
            t.contains(".") && !t.contains(" ") -> "https://$t"
            else -> "https://www.google.com/search?q=" + Uri.encode(t)
        }
        webView.loadUrl(url)
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().background(Blue).padding(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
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
            TextButton(onClick = { open(address) }) { Text("Ir", color = Color.White) }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { if (webView.canGoBack()) webView.goBack() }) { Text("Voltar") }
            TextButton(onClick = { webView.reload() }) { Text("Recarregar") }
            Spacer(Modifier.weight(1f))
            Button(
                enabled = !sending,
                onClick = {
                    sending = true
                    reply = "Enviando ao Aparelho A…"
                    val url = webView.url ?: address
                    val title = webView.title ?: pageTitle
                    scope.launch {
                        reply = withContext(Dispatchers.IO) {
                            try {
                                val r = ControlClient.send("link", url, title, "")
                                val st = r.optInt("status", 0)
                                val t = r.optString("tituloNoA")
                                val err = r.optString("erro")
                                AppState.clientInboxAdd("Resposta #${r.optInt("id")}: HTTP $st ${t.take(60)}")
                                buildString {
                                    append("✔ A recebeu (#${r.optInt("id")}) às ${r.optString("recebidoEm")}")
                                    if (st > 0) append(" · HTTP $st no A")
                                    if (t.isNotBlank()) append(" · \"${t.take(80)}\"")
                                    if (err.isNotBlank()) append(" · erro no A: $err")
                                }
                            } catch (e: Exception) {
                                "✖ Falha ao enviar: ${e.message ?: e.javaClass.simpleName}"
                            }
                        }
                        sending = false
                    }
                }
            ) { Text("Enviar ao A") }
        }
        if (progress in 1..99) {
            Box(Modifier.fillMaxWidth().height(3.dp).background(Color(0xFFE0E0E0))) {
                Box(Modifier.fillMaxWidth(progress / 100f).height(3.dp).background(Amber))
            }
        }
        if (!connected) {
            Text(
                "Túnel desconectado — as páginas não passarão pelo Aparelho A.",
                Modifier.fillMaxWidth().background(Color(0xFFFFF3E0)).padding(8.dp),
                fontSize = 12.sp, color = Color(0xFFE65100)
            )
        }
        if (reply.isNotBlank()) {
            Text(reply, Modifier.fillMaxWidth().background(Color(0xFFE8F5E9)).padding(8.dp), fontSize = 12.sp)
        }
        AndroidView(factory = { webView }, modifier = Modifier.fillMaxWidth().weight(1f))
    }
}

// ------------------------------------------------------------------ Acessos (Aparelho A)

private fun shareAccess(ctx: Context, a: Access) {
    val text = "TunnelBridge — seu código de acesso: ${a.pretty}\n" +
        "Válido de ${AccessStore.day(a.start)} até ${AccessStore.day(a.end)}.\n" +
        "Funciona em um único aparelho (o primeiro que usar)."
    val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    ctx.startActivity(Intent.createChooser(i, "Enviar código"))
}

private fun pickDate(ctx: Context, initial: Long, onPick: (Long) -> Unit) {
    val c = java.util.Calendar.getInstance().apply { timeInMillis = initial }
    android.app.DatePickerDialog(ctx, { _, y, m, d ->
        val r = java.util.Calendar.getInstance().apply { set(y, m, d, 12, 0, 0) }
        onPick(r.timeInMillis)
    }, c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH), c.get(java.util.Calendar.DAY_OF_MONTH)).show()
}

@Composable
fun AccessSection() {
    val ctx = LocalContext.current
    val accesses by AccessStore.list.collectAsState()
    val clients by AppState.hostClients.collectAsState()
    var showNew by remember { mutableStateOf(false) }
    var created by remember { mutableStateOf<Access?>(null) }
    var confirm by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }

    Section("Acessos — um código por aparelho") {
        Text("Crie um código para cada pessoa/aparelho, com o período liberado. O código se vincula ao primeiro aparelho que usar e para de funcionar no fim do período.", fontSize = 13.sp, color = Color.Gray)
        Spacer(Modifier.height(8.dp))
        val lim = AccessStore.limit()
        if (lim != Int.MAX_VALUE) Text("Aparelhos clientes: ${AccessStore.slotsUsed()} de $lim usados", fontWeight = FontWeight.SemiBold)
        Button(onClick = {
            if (AccessStore.canCreate()) showNew = true
            else Toast.makeText(ctx, "Limite de $lim aparelhos atingido. Cancele um código para liberar uma vaga.", Toast.LENGTH_LONG).show()
        }, modifier = Modifier.fillMaxWidth()) { Text("+ Novo acesso") }
        Spacer(Modifier.height(8.dp))
        if (accesses.isEmpty()) Text("Nenhum código criado.", color = Color.Gray)
        val now = System.currentTimeMillis()
        accesses.sortedByDescending { it.created }.forEach { a ->
            val st = AccessStore.status(a, now)
            val color = when (st) { "Ativo" -> Green; "Aguardando ativação", "Agendado" -> Amber; else -> Red }
            val online = clients[a.code]?.let { now - it.lastSeen < 20_000 } == true
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
            Text(a.label, fontWeight = FontWeight.Bold)
            Text(a.pretty, fontFamily = FontFamily.Monospace, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Blue)
            Text("${AccessStore.day(a.start)} até ${AccessStore.day(a.end)}", fontSize = 13.sp)
            StatusPill(st + if (online) " · online agora" else "", color)
            if (a.deviceName != null) {
                Text("Aparelho: ${a.deviceName}", fontSize = 12.sp, color = Color.Gray)
                a.activatedAt?.let { Text("Ativado em ${AccessStore.dayTime(it)}", fontSize = 12.sp, color = Color.Gray) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                if (!a.revoked && now <= a.end) TextButton(onClick = { shareAccess(ctx, a) }) { Text("Enviar") }
                if (a.deviceId != null && !a.revoked) TextButton(onClick = {
                    confirm = "Liberar o código ${a.pretty} para ser ativado em outro aparelho?" to { AccessStore.unbind(a.code) }
                }) { Text("Trocar aparelho") }
                if (!a.revoked && now <= a.end) TextButton(onClick = {
                    confirm = "Cancelar o acesso ${a.pretty} (${a.label})? O aparelho perde a conexão na hora." to {
                        AccessStore.revoke(a.code); AppState.log("Acesso cancelado: ${a.label}")
                    }
                }) { Text("Cancelar", color = Red) }
                else TextButton(onClick = {
                    confirm = "Excluir o código ${a.pretty} da lista?" to { AccessStore.delete(a.code) }
                }) { Text("Excluir", color = Red) }
            }
        }
    }

    if (showNew) NewAccessDialog(onDismiss = { showNew = false }) { label, start, end ->
        val a = AccessStore.create(label, start, end)
        AppState.log("Acesso criado: ${a.label} ${a.pretty} (${AccessStore.day(a.start)}–${AccessStore.day(a.end)})")
        showNew = false
        created = a
    }

    created?.let { a ->
        AlertDialog(
            onDismissRequest = { created = null },
            title = { Text("Código criado") },
            text = {
                Column {
                    Text(a.label)
                    Text(a.pretty, fontFamily = FontFamily.Monospace, fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Blue)
                    Text("${AccessStore.day(a.start)} até ${AccessStore.day(a.end)}")
                    Text("Vale para um único aparelho.", fontSize = 13.sp, color = Color.Gray)
                }
            },
            confirmButton = { TextButton(onClick = { shareAccess(ctx, a); created = null }) { Text("Enviar código") } },
            dismissButton = { TextButton(onClick = { created = null }) { Text("Fechar") } },
        )
    }

    confirm?.let { (msg, action) ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            text = { Text(msg) },
            confirmButton = { TextButton(onClick = { action(); confirm = null }) { Text("Confirmar") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Voltar") } },
        )
    }
}

@Composable
fun NewAccessDialog(onDismiss: () -> Unit, onCreate: (String, Long, Long) -> Unit) {
    val ctx = LocalContext.current
    var label by remember { mutableStateOf("") }
    var start by remember { mutableStateOf(System.currentTimeMillis()) }
    var end by remember { mutableStateOf(System.currentTimeMillis() + 6L * 86_400_000) }
    val day = 86_400_000L
    val valid = AccessStore.startOfDay(end) >= AccessStore.startOfDay(start)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Novo acesso") },
        text = {
            Column {
                OutlinedTextField(label, { label = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text("Nome (ex.: Aparelho B - Maria)") })
                Spacer(Modifier.height(10.dp))
                Text("Período liberado", fontWeight = FontWeight.SemiBold)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Início:", Modifier.width(56.dp))
                    OutlinedButton(onClick = { pickDate(ctx, start) { start = it } }) { Text(AccessStore.day(start)) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Fim:", Modifier.width(56.dp))
                    OutlinedButton(onClick = { pickDate(ctx, end) { end = it } }) { Text(AccessStore.day(end)) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    TextButton(onClick = { end = start }) { Text("1 dia") }
                    TextButton(onClick = { end = start + 6 * day }) { Text("7 dias") }
                    TextButton(onClick = { end = start + 29 * day }) { Text("30 dias") }
                }
                if (!valid) Text("O fim deve ser igual ou depois do início.", color = Red, fontSize = 12.sp)
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = {
                onCreate(label, AccessStore.startOfDay(start), AccessStore.endOfDay(end))
            }) { Text("Criar código") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

// ------------------------------------------------------------------ Licença (amigo no modo A)

private fun shareText(ctx: Context, text: String, title: String) {
    val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    ctx.startActivity(Intent.createChooser(i, title))
}

@Composable
fun LicenseScreen(onBack: () -> Unit, onCreator: () -> Unit) {
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    val lic by LicenseManager.active.collectAsState()
    var code by remember { mutableStateOf("") }
    var startDay by remember { mutableStateOf(System.currentTimeMillis()) }
    var confirm by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<String?>(null) }
    val st = LicenseManager.state()
    val (parsed, err) = remember(code) { if (code.isBlank()) null to null else LicenseManager.check(code) }
    val myId = LicenseCore.prettyDeviceId(LicenseManager.deviceId)

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header("Aparelho A", "Ativação da licença", onBack)

        when (st) {
            LicenseManager.State.EXPIRED -> Section("Licença vencida") {
                StatusPill("Venceu em ${LicenseManager.dayTime(lic!!.end)}", Red)
                Text("Peça um novo código ao criador e ative abaixo.", fontSize = 13.sp)
            }
            LicenseManager.State.SCHEDULED -> Section("Licença agendada") {
                StatusPill("Começa em ${LicenseManager.dayTime(lic!!.start)}", Amber)
                Text("Válida até ${LicenseManager.dayTime(lic!!.end)} (${lic!!.nights} noites).", fontSize = 13.sp)
            }
            else -> {}
        }

        Section("1. ID deste aparelho") {
            Text("Envie este ID ao criador. O código de licença é feito só para este aparelho.", fontSize = 13.sp)
            Spacer(Modifier.height(6.dp))
            Text(myId, fontFamily = FontFamily.Monospace, fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Blue)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onClick = { shareText(ctx, "Meu ID do TunnelBridge: $myId", "Enviar ID") }) { Text("Enviar ID") }
                OutlinedButton(onClick = {
                    clip.setText(AnnotatedString(myId)); Toast.makeText(ctx, "ID copiado", Toast.LENGTH_SHORT).show()
                }) { Text("Copiar") }
            }
        }

        if (st != LicenseManager.State.SCHEDULED) Section("2. Código de licença") {
            OutlinedTextField(
                code, { code = it; msg = null }, Modifier.fillMaxWidth(),
                label = { Text("Cole aqui o código recebido") }, minLines = 3, maxLines = 5,
            )
            Spacer(Modifier.height(6.dp))
            OutlinedButton(onClick = { clip.getText()?.text?.let { code = it; msg = null } }) { Text("Colar") }
            Spacer(Modifier.height(6.dp))
            if (err != null) Text(err, color = Red, fontSize = 13.sp)
            if (parsed != null) {
                val by = LicenseManager.activateBy(parsed)
                val (s, e) = LicenseManager.periodFor(parsed, startDay)
                StatusPill("Código válido: ${parsed.nights} noites, até ${parsed.maxClients} aparelhos clientes", Green)
                Text("Escolha a data de início (até ${LicenseManager.day(by)}).", fontSize = 13.sp)
                Spacer(Modifier.height(6.dp))
                OutlinedButton(onClick = {
                    pickDate(ctx, startDay) { d ->
                        val today = LicenseManager.startOfDay(LicenseManager.now())
                        startDay = when {
                            LicenseManager.startOfDay(d) < today -> today
                            d > by -> by
                            else -> d
                        }
                    }
                }) { Text("Início: ${LicenseManager.day(startDay)}") }
                Text("Período: ${LicenseManager.dayTime(s)} até ${LicenseManager.dayTime(e)}", fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Button(onClick = { confirm = true }, modifier = Modifier.fillMaxWidth()) { Text("Ativar licença") }
            }
            msg?.let { Text(it, color = Red, fontSize = 13.sp) }
        }

        Spacer(Modifier.height(12.dp))
        TextButton(onClick = onCreator, modifier = Modifier.padding(horizontal = 12.dp)) { Text("Sou o criador") }
        LogsSection()
        Spacer(Modifier.height(24.dp))
    }

    if (confirm && parsed != null) {
        val (s, e) = LicenseManager.periodFor(parsed, startDay)
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Confirmar ativação") },
            text = { Text("A ativação é única e não pode ser desfeita.\n\nPeríodo: ${LicenseManager.dayTime(s)} até ${LicenseManager.dayTime(e)} (${parsed.nights} noites, até ${parsed.maxClients} aparelhos clientes).") },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    val r = LicenseManager.activate(code, startDay)
                    if (r == null) { code = ""; Toast.makeText(ctx, "Licença ativada", Toast.LENGTH_LONG).show() }
                    else msg = r
                }) { Text("Ativar") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Voltar") } },
        )
    }
}

// ------------------------------------------------------------------ Gerador de licenças (criador)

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
    var nights by remember { mutableStateOf(7) }
    var maxClients by remember { mutableStateOf(4) }
    var deadline by remember { mutableStateOf(15) }
    var genErr by remember { mutableStateOf<String?>(null) }
    var created by remember { mutableStateOf<IssuedLicense?>(null) }

    fun licenseText(it: IssuedLicense) =
        "TunnelBridge — licença do Aparelho A para ${it.name}\n" +
            "${it.nights} noites, até ${it.maxClients} aparelhos clientes (B, C, D…). Ative até ${LicenseManager.day(it.created + it.deadlineDays * 86_400_000L)} e escolha a data de início.\n" +
            "Funciona só no aparelho ${LicenseCore.prettyDeviceId(it.deviceId)}.\n\nCódigo:\n${it.code}"

    Section("Gerar licença para um amigo (Aparelho A)") {
        if (!unlocked) {
            Text("Por segurança, o gerador pede a senha mestra a cada abertura do app.", fontSize = 13.sp)
            OutlinedTextField(pw, { pw = it; pwErr = false }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Senha mestra") }, visualTransformation = PasswordVisualTransformation(), isError = pwErr)
            if (pwErr) Text("Senha incorreta", color = Red, fontSize = 13.sp)
            Spacer(Modifier.height(6.dp))
            Button(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    val ok = withContext(Dispatchers.Default) { LicenseManager.unlockGenerator(pw) }
                    busy = false; pwErr = !ok; unlocked = ok; if (ok) pw = ""
                }
            }) { Text(if (busy) "Verificando…" else "Abrir gerador") }
            return@Section
        }
        Text("Peça ao amigo o \"ID deste aparelho\" que aparece na tela de ativação dele.", fontSize = 13.sp, color = Color.Gray)
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Nome do amigo") })
        OutlinedTextField(friendId, { friendId = it; genErr = null }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("ID do aparelho do amigo (ex.: SQQ7S-DJR2U)") })
        TextButton(onClick = { clip.getText()?.text?.let { friendId = LicenseCore.prettyDeviceId(LicenseManager.extractDeviceId(it)) } }) { Text("Colar ID") }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Noites: ", fontWeight = FontWeight.SemiBold)
            OutlinedButton(onClick = { if (nights > 1) nights-- }) { Text("−") }
            Text("  $nights  ", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            OutlinedButton(onClick = { if (nights < 8) nights++ }) { Text("+") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Aparelhos clientes: ", fontWeight = FontWeight.SemiBold)
            OutlinedButton(onClick = { if (maxClients > 1) maxClients-- }) { Text("−") }
            Text("  $maxClients  ", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            OutlinedButton(onClick = { if (maxClients < 10) maxClients++ }) { Text("+") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Prazo p/ ativar: ", fontWeight = FontWeight.SemiBold)
            listOf(7, 15, 30).forEach { d ->
                TextButton(onClick = { deadline = d }) {
                    Text("$d dias", fontWeight = if (deadline == d) FontWeight.Bold else FontWeight.Normal,
                        color = if (deadline == d) Blue else Color.Gray)
                }
            }
        }
        genErr?.let { Text(it, color = Red, fontSize = 13.sp) }
        Button(onClick = {
            try {
                created = LicenseManager.generate(name, LicenseManager.extractDeviceId(friendId), nights, deadline, maxClients)
                name = ""; friendId = ""
            } catch (e: Exception) { genErr = e.message ?: "Erro ao gerar" }
        }, modifier = Modifier.fillMaxWidth()) { Text("Gerar código de licença") }

        if (issued.isNotEmpty()) {
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Text("Licenças geradas", fontWeight = FontWeight.SemiBold)
            issued.forEach { it ->
                Spacer(Modifier.height(6.dp))
                Text("${it.name} · ${it.nights} noites", fontWeight = FontWeight.Bold)
                Text("Aparelho ${LicenseCore.prettyDeviceId(it.deviceId)} · gerada ${LicenseManager.dayTime(it.created)}", fontSize = 12.sp, color = Color.Gray)
                Row {
                    TextButton(onClick = { shareText(ctx, licenseText(it), "Enviar licença") }) { Text("Enviar") }
                    TextButton(onClick = { LicenseManager.deleteIssued(it.serial) }) { Text("Remover da lista", color = Red) }
                }
            }
        }
    }

    created?.let { c ->
        AlertDialog(
            onDismissRequest = { created = null },
            title = { Text("Licença gerada") },
            text = {
                Column {
                    Text("${c.name} · ${c.nights} noites · até ${c.maxClients} aparelhos · ativar em até ${c.deadlineDays} dias")
                    Spacer(Modifier.height(6.dp))
                    Text(c.code, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                }
            },
            confirmButton = { TextButton(onClick = { shareText(ctx, licenseText(c), "Enviar licença"); created = null }) { Text("Enviar") } },
            dismissButton = { TextButton(onClick = { clip.setText(AnnotatedString(c.code)); created = null }) { Text("Copiar") } },
        )
    }
}
