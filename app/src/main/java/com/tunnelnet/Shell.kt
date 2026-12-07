package com.tunnelnet

import android.content.Context
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.MobileAds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Google AdMob. Os IDs abaixo são os de TESTE do Google: trocar pelos da conta do app (e em strings.xml). */
object Ads {
    const val BANNER_ID = "ca-app-pub-3940256099942544/9214589741"
    @Volatile private var started = false

    fun init(ctx: Context) {
        if (started) return
        started = true
        try { MobileAds.initialize(ctx.applicationContext) { } } catch (e: Exception) { AppState.log("anúncio: ${e.message}") }
    }
}

/** Faixa de anúncio fixa acima da barra de abas: não cobre botões nem o campo de escrever. */
@Composable
fun AdBanner() {
    val ctx = LocalContext.current
    val width = LocalConfiguration.current.screenWidthDp
    val view = remember(width) {
        AdView(ctx).apply {
            setAdSize(AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(ctx, width))
            adUnitId = Ads.BANNER_ID
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            try { loadAd(AdRequest.Builder().build()) } catch (_: Exception) { }
        }
    }
    DisposableEffect(view) { onDispose { try { view.destroy() } catch (_: Exception) { } } }
    AndroidView(factory = { view }, modifier = Modifier.fillMaxWidth())
}

enum class Tab { CHAT, RADAR, NET, SETTINGS }

@Composable
fun AppRoot() {
    val ctx = LocalContext.current
    val prefs = ctx.getSharedPreferences("tb", Context.MODE_PRIVATE)
    var onboarded by remember { mutableStateOf(prefs.getBoolean("onboarded", false)) }
    var solo by remember { mutableStateOf(prefs.getBoolean("solo", false)) }
    val g by Group.current.collectAsState()
    // A malha é essencial para conversa e radar e NÃO depende da Base nem de grupo (membro avulso também
    // usa a Malha de Rede pública). Com o app aberto, garante que ela esteja rodando e volta se cair.
    LaunchedEffect(onboarded) {
        while (onboarded) {
            if (com.tunnelnet.mesh.MeshManager.wantedOn() &&
                MeshPerms.btMissing(ctx).isEmpty() && !com.tunnelnet.mesh.MeshManager.isActive()
            ) {
                com.tunnelnet.mesh.MeshService.start(ctx, "client")
            }
            kotlinx.coroutines.delay(3_000)
        }
    }
    // Ao abrir ou voltar ao app: refaz a conexão Bluetooth na hora se não estiver no ar, e procura atualização.
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val owner = ctx as? androidx.lifecycle.LifecycleOwner
    DisposableEffect(owner, onboarded) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME && onboarded) {
                com.tunnelnet.mesh.MeshManager.ensureNow(ctx)
                scope.launch(Dispatchers.IO) { Updater.check(ctx) }
            }
        }
        owner?.lifecycle?.addObserver(obs)
        onDispose { owner?.lifecycle?.removeObserver(obs) }
    }
    when {
        !onboarded -> Onboarding { onboarded = true }
        g == null && !solo -> GroupWelcome(onSolo = {
            prefs.edit().putBoolean("solo", true).apply(); solo = true
            Essentials.applyDefaults(ctx)
        })
        else -> MainShell()
    }
    UpdatePrompt()
}

@Composable
private fun MainShell() {
    val g by Group.current.collectAsState()
    val unread by ChatStore.unread.collectAsState()
    var tab by remember { mutableStateOf(Tab.CHAT) }
    var openChat by remember { mutableStateOf<String?>(null) }
    var browser by remember { mutableStateOf(false) }
    var invite by remember { mutableStateOf(false) }

    val oc = openChat
    if (oc != null) { ConversationScreen(oc) { openChat = null }; return }
    if (browser) { BrowserScreen { browser = false }; return }
    BackHandler(enabled = tab != Tab.CHAT) { tab = Tab.CHAT }

    Column(Modifier.fillMaxSize()) {
        val title = when (tab) { Tab.CHAT -> t("nav.chat"); Tab.RADAR -> t("nav.radar"); Tab.NET -> t("nav.internet"); Tab.SETTINGS -> t("nav.settings") }
        BrandBar(title, g?.name ?: t("solo.sub")) {
            OnlinePill()
            if (g != null) androidx.compose.material3.TextButton(onClick = { invite = true }) {
                Icon(Icons.Filled.PersonAdd, null, tint = Color.White, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(t("nav.addMembers"), color = Color.White, fontSize = 13.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
            }
        }
        Box(Modifier.weight(1f)) {
            when (tab) {
                Tab.CHAT -> ChatTab { openChat = it }
                Tab.RADAR -> RadarTab { openChat = it }
                Tab.NET -> InternetTab { browser = true }
                Tab.SETTINGS -> SettingsTab()
            }
        }
        AdBanner()
        NavigationBar(containerColor = Color.White, tonalElevation = 0.dp) {
            val colors = NavigationBarItemDefaults.colors(
                selectedIconColor = Brand.Blue, selectedTextColor = Brand.Blue, indicatorColor = Color(0xFFE3ECFF),
                unselectedIconColor = Brand.Grey, unselectedTextColor = Brand.Grey,
            )
            val total = unread.values.sum()
            NavigationBarItem(tab == Tab.CHAT, { tab = Tab.CHAT }, icon = {
                BadgedBox(badge = { if (total > 0) Badge { Text(if (total > 99) "99" else "$total") } }) {
                    Icon(Icons.AutoMirrored.Filled.Chat, null)
                }
            }, label = { Text(t("nav.chat")) }, colors = colors)
            NavigationBarItem(tab == Tab.RADAR, { tab = Tab.RADAR }, icon = { Icon(Icons.Filled.Radar, null) }, label = { Text(t("nav.radar")) }, colors = colors)
            NavigationBarItem(tab == Tab.NET, { tab = Tab.NET }, icon = { Icon(Icons.Filled.WifiTethering, null) }, label = { Text(t("nav.internet")) }, colors = colors)
            NavigationBarItem(tab == Tab.SETTINGS, { tab = Tab.SETTINGS }, icon = { Icon(Icons.Filled.Settings, null) }, label = { Text(t("nav.settings")) }, colors = colors)
        }
    }
    if (invite) InviteDialog { invite = false }
}

/** Status real da rede Bluetooth no topo: verde só quando a malha está de fato no ar; vermelho caso contrário. */
@Composable
fun OnlinePill() {
    val on by AppState.meshOnline.collectAsState()
    val near by AppState.meshNeighbors.collectAsState()
    val col = if (on) Color(0xFF22C55E) else Color(0xFFEF4444)
    androidx.compose.foundation.layout.Row(
        Modifier.padding(end = 4.dp).background(Color(0x33FFFFFF), androidx.compose.foundation.shape.RoundedCornerShape(50))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        Box(Modifier.size(9.dp).background(col, androidx.compose.foundation.shape.CircleShape))
        Spacer(Modifier.width(5.dp))
        Text(
            if (on) (if (near > 0) t("net.online.n", near) else t("net.online")) else t("net.offline"),
            color = Color.White, fontSize = 12.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, maxLines = 1,
        )
    }
}

/** Atualização interna: ao abrir, baixa a versão nova sozinho e pede o toque em "Instalar". */
@Composable
fun UpdatePrompt() {
    val ctx = LocalContext.current
    val st by Updater.state.collectAsState()
    var dismissed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { Updater.check(ctx) } }
    LaunchedEffect(st) {
        if (st is Updater.State.Available) withContext(Dispatchers.IO) { Updater.download(ctx) }
    }
    if (dismissed) return
    when (val s = st) {
        is Updater.State.Downloading -> AlertDialog(
            onDismissRequest = { dismissed = true },
            title = { Text(t("upd.title")) },
            text = {
                Column {
                    Text(t("upd.downloading", s.pct))
                    Spacer(Modifier.height(10.dp))
                    LinearProgressIndicator(progress = { s.pct / 100f }, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = { TextButton(onClick = { dismissed = true }) { Text(t("upd.background")) } },
        )
        is Updater.State.Ready -> AlertDialog(
            onDismissRequest = { dismissed = true },
            title = { Text(t("upd.title")) },
            text = { Text(if (Updater.canInstall(ctx)) t("upd.ready.body", s.name) else t("upd.perm.body")) },
            confirmButton = {
                TextButton(onClick = {
                    if (Updater.canInstall(ctx)) Updater.install(ctx) else Updater.openInstallPermission(ctx)
                }) { Text(if (Updater.canInstall(ctx)) t("upd.install") else t("upd.perm.btn")) }
            },
            dismissButton = { TextButton(onClick = { dismissed = true }) { Text(t("upd.later")) } },
        )
        else -> {}
    }
}
