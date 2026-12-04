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
import com.tunnelbridge.host.HostService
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
            Text("Este celular tem internet e o Hotspot ligado. Ele gera o QR Code e encaminha o tráfego do Aparelho B.", fontSize = 14.sp)
            Spacer(Modifier.height(10.dp))
            Button(onClick = onHost, modifier = Modifier.fillMaxWidth()) { Text("Usar como Aparelho A") }
        }
        Section("Aparelho B — Cliente") {
            Text("Este celular está conectado ao Hotspot do A. Ele lê o QR Code e envia WhatsApp, Instagram, Chrome, Internet e o mini navegador pelo A.", fontSize = 14.sp)
            Spacer(Modifier.height(10.dp))
            Button(onClick = onClient, modifier = Modifier.fillMaxWidth()) { Text("Usar como Aparelho B") }
        }
    }
}

// ------------------------------------------------------------------ Aparelho A

@Composable
fun HostScreen(onBack: () -> Unit) {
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
        Header("Aparelho A — Gateway", "Compartilha a conexão com o Aparelho B", onBack)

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
                    Text("Token da sessão: ${s.token.take(6)}…", fontSize = 13.sp, color = Color.Gray)
                    Text("No Aparelho B: \"Ler QR Code\".", fontSize = 13.sp, color = Color.Gray)
                } else {
                    StatusPill("Ative o Hotspot — o QR aparece sozinho", Amber)
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(onClick = {
                        try { ctx.startActivity(Intent("android.settings.TETHER_SETTINGS")) }
                        catch (_: Exception) { ctx.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }
                    }) { Text("Abrir configurações do Hotspot") }
                }
            }

            Section("Aparelho B conectado") {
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

            Section("Mensagem para o Aparelho B") {
                OutlinedTextField(msg, { msg = it }, Modifier.fillMaxWidth(), label = { Text("Texto") })
                Spacer(Modifier.height(6.dp))
                Button(onClick = {
                    if (msg.isNotBlank()) {
                        AppState.outbox.add(msg.trim()); AppState.log("Mensagem enfileirada para o B")
                        msg = ""
                        Toast.makeText(ctx, "Será entregue no próximo contato do B (até 5 s)", Toast.LENGTH_SHORT).show()
                    }
                }) { Text("Enviar") }
            }

            Section("Recebido do Aparelho B") {
                if (inbox.isEmpty()) Text("Nada recebido ainda.", color = Color.Gray)
                inbox.forEach { Text(it, fontSize = 13.sp); Spacer(Modifier.height(4.dp)) }
            }
        }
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
    val askNotif = rememberNotifPermission()
    val prefs = ctx.getSharedPreferences("tb", Context.MODE_PRIVATE)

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
        Header("Aparelho B — Cliente", "WhatsApp, Instagram, Chrome, Internet e mini navegador pelo A", onBack)

        Section("Status") {
            StatusPill(status, when { connected -> Green; running -> Amber; else -> Red })
            if (hostIp != null) Text("Aparelho A: $hostIp", fontSize = 13.sp)
            Spacer(Modifier.height(10.dp))
            if (!running) {
                Button(onClick = { scan() }, modifier = Modifier.fillMaxWidth()) { Text("Ler QR Code do Aparelho A") }
                val s = session
                if (s != null) {
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(onClick = { connect(s) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Reconectar à última sessão (${s.hostName})")
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text("Antes: conecte este aparelho ao Wi‑Fi (Hotspot) do Aparelho A. Recomendado: dados móveis desligados.", fontSize = 13.sp, color = Color.Gray)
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
