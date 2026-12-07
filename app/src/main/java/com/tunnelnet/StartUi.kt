package com.tunnelnet

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.animation.core.animateFloat
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.tunnelnet.client.ControlClient
import com.tunnelnet.mesh.MeshManager
import com.tunnelnet.mesh.MeshService
import kotlinx.coroutines.delay

// ------------------------------------------------------------------ requisitos (Bluetooth, GPS, notificações, malha)

object Essentials {
    fun neededPerms(): Array<String> {
        val l = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 31) {
            l += Manifest.permission.BLUETOOTH_SCAN; l += Manifest.permission.BLUETOOTH_ADVERTISE; l += Manifest.permission.BLUETOOTH_CONNECT
        }
        l += Manifest.permission.ACCESS_FINE_LOCATION; l += Manifest.permission.ACCESS_COARSE_LOCATION
        if (Build.VERSION.SDK_INT >= 33) l += Manifest.permission.POST_NOTIFICATIONS
        return l.toTypedArray()
    }

    private fun ok(ctx: Context, p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

    fun btPerms(ctx: Context) = MeshPerms.btMissing(ctx).isEmpty()
    fun locPerm(ctx: Context) = ok(ctx, Manifest.permission.ACCESS_FINE_LOCATION)
    fun notifPerm(ctx: Context) = Build.VERSION.SDK_INT < 33 || ok(ctx, Manifest.permission.POST_NOTIFICATIONS)

    fun btOn(ctx: Context): Boolean = try {
        (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter?.isEnabled == true
    } catch (_: Exception) { false }

    fun gpsOn(ctx: Context): Boolean = try {
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        lm.isProviderEnabled(LocationManager.GPS_PROVIDER) || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    } catch (_: Exception) { false }

    /** Liga as funções essenciais do app (malha + posição para o grupo). */
    fun applyDefaults(ctx: Context) {
        MeshManager.init(ctx)
        MeshManager.setConsented()
        if (MeshManager.locMode() == 0) MeshManager.setLocMode(2)
        MeshManager.setWanted(true, "client")
        if (btPerms(ctx)) MeshService.start(ctx, "client")
    }
}

/** Primeira tela de todas: escolher o idioma do app. */
@Composable
private fun LanguagePick(onDone: () -> Unit) {
    val ctx = LocalContext.current
    Column(
        Modifier.fillMaxSize().background(Brand.Header).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        androidx.compose.foundation.Image(
            androidx.compose.ui.res.painterResource(R.drawable.logo), null,
            Modifier.size(96.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(22.dp)),
        )
        Spacer(Modifier.height(16.dp))
        Text("TunnelBox", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold)
        Spacer(Modifier.height(4.dp))
        Text(t("ob.lang.desc"), color = Color(0xFFD6E4FF), fontSize = 14.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(24.dp))
        listOf("pt" to "Português", "en" to "English", "es" to "Español", "system" to t("lang.system")).forEach { (code, label) ->
            Button(
                onClick = { I18n.set(ctx, code); onDone() },
                modifier = Modifier.fillMaxWidth().height(54.dp).padding(vertical = 4.dp),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = Color.White),
            ) { Text(label, color = Brand.Blue, fontSize = 17.sp, fontWeight = FontWeight.SemiBold) }
        }
    }
}

@Composable
private fun ReqRow(icon: ImageVector, title: String, desc: String, done: Boolean) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(42.dp).background(Brand.Blue.copy(alpha = 0.1f), CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Brand.Blue)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Text(desc, fontSize = 12.sp, color = Brand.Text2)
        }
        Icon(if (done) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked, null, tint = if (done) Brand.Green else Brand.Grey)
    }
}

/** Primeira abertura: boas-vindas, pré-requisitos (Bluetooth, GPS, notificações, malha) e apelido. */
@Composable
fun Onboarding(onDone: () -> Unit) {
    val ctx = LocalContext.current
    var langPicked by remember { mutableStateOf(ctx.getSharedPreferences("tb", Context.MODE_PRIVATE).getString("lang", null) != null) }
    if (!langPicked) { LanguagePick { langPicked = true }; return }
    var step by remember { mutableIntStateOf(0) }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(step) { while (step == 1) { delay(1200); tick++ } }
    val perms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++ }
    val btEnable = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { tick++ }

    Column(Modifier.fillMaxSize().background(Brand.Bg).verticalScroll(rememberScrollState())) {
        Box(Modifier.fillMaxWidth().background(Brand.Header).padding(vertical = 28.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Image(painterResource(R.drawable.logo), null, Modifier.size(84.dp).clip(RoundedCornerShape(20.dp)))
                Spacer(Modifier.height(10.dp))
                Text("TunnelBox", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold)
                Text(t("ob.tagline"), color = Color(0xFFD6E4FF), fontSize = 13.sp, textAlign = TextAlign.Center)
            }
        }
        when (step) {
            0 -> {
                UCard {
                    CardTitle(t("ob.what.title"))
                    listOf("ob.what.1", "ob.what.2", "ob.what.3", "ob.what.4").forEach {
                        Row(Modifier.padding(vertical = 4.dp)) {
                            Text("•", color = Brand.Blue, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.width(8.dp))
                            Text(t(it), fontSize = 14.sp)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Box(Modifier.padding(horizontal = 12.dp)) { BigButton(t("ob.start"), { step = 1 }) }
            }
            1 -> {
                val bt = remember(tick) { Essentials.btPerms(ctx) && Essentials.btOn(ctx) }
                val loc = remember(tick) { Essentials.locPerm(ctx) && Essentials.gpsOn(ctx) }
                val nt = remember(tick) { Essentials.notifPerm(ctx) }
                UCard {
                    CardTitle(t("ob.req.title"))
                    Hint(t("ob.req.desc"))
                    Spacer(Modifier.height(6.dp))
                    ReqRow(Icons.Filled.Bluetooth, t("ob.req.bt"), t("ob.req.bt.d"), bt)
                    ReqRow(Icons.Filled.LocationOn, t("ob.req.gps"), t("ob.req.gps.d"), loc)
                    ReqRow(Icons.Filled.Notifications, t("ob.req.notif"), t("ob.req.notif.d"), nt)
                    ReqRow(Icons.Filled.Hub, t("ob.req.mesh"), t("ob.req.mesh.d"), bt)
                }
                Spacer(Modifier.height(8.dp))
                val all = bt && loc && nt
                Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (all) {
                        // Tudo ligado: o avançar vira o botão principal, verde e em destaque.
                        val pulse by androidx.compose.animation.core.rememberInfiniteTransition(label = "p").animateFloat(
                            1f, 1.04f,
                            androidx.compose.animation.core.infiniteRepeatable(
                                androidx.compose.animation.core.tween(700), androidx.compose.animation.core.RepeatMode.Reverse,
                            ), label = "s",
                        )
                        Text(t("ob.req.allOk"), color = Brand.Green, fontWeight = FontWeight.Bold, fontSize = 14.sp,
                            modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                        BigButton(t("ob.req.next"), { step = 2 },
                            Modifier.graphicsLayer(scaleX = pulse, scaleY = pulse),
                            icon = Icons.AutoMirrored.Filled.ArrowForward, color = Brand.Green)
                    } else BigButton(t("ob.req.allow"), {
                        val missing = Essentials.neededPerms().filter { ContextCompat.checkSelfPermission(ctx, it) != PackageManager.PERMISSION_GRANTED }
                        when {
                            missing.isNotEmpty() -> perms.launch(missing.toTypedArray())
                            !Essentials.btOn(ctx) -> try {
                                btEnable.launch(Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE))
                            } catch (_: Exception) { ctx.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
                            !Essentials.gpsOn(ctx) -> ctx.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                            else -> tick++
                        }
                    })
                    if (!all) TextButton(onClick = {
                        Toast.makeText(ctx, t("ob.req.skipWarn"), Toast.LENGTH_LONG).show()
                        step = 2
                    }, modifier = Modifier.fillMaxWidth()) {
                        Text(t("ob.req.later"), fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            else -> {
                var name by remember { mutableStateOf(ControlClient.nickname) }
                UCard {
                    CardTitle(t("ob.nick.title"))
                    Hint(t("ob.nick.desc"))
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        name, { name = it.take(40) }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text(t("nick.label")) }, placeholder = { Text(Build.MODEL) },
                    )
                }
                Spacer(Modifier.height(8.dp))
                Box(Modifier.padding(horizontal = 12.dp)) {
                    BigButton(t("ob.done"), {
                        ControlClient.nickname = name
                        ctx.getSharedPreferences("tb", Context.MODE_PRIVATE).edit().putBoolean("onboarded", true).apply()
                        Essentials.applyDefaults(ctx)
                        onDone()
                    })
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

// ------------------------------------------------------------------ criar / entrar num grupo

@Composable
fun rememberQrScanner(onText: (String) -> Unit): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ScanContract()) { r -> r.contents?.let(onText) }
    return {
        launcher.launch(
            ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt(t("scan.group"))
                .setBeepEnabled(false).setOrientationLocked(false),
        )
    }
}

/** Entra no grupo lido do QR (confirma antes de trocar de grupo). */
@Composable
fun JoinGroupConfirm(inv: GroupInvite?, onDone: () -> Unit) {
    val ctx = LocalContext.current
    if (inv == null) return
    val switching = Group.has() && Group.id() != inv.id
    if (!switching) {
        LaunchedEffect(inv) {
            Group.join(inv)
            Essentials.applyDefaults(ctx)
            Toast.makeText(ctx, t("group.joined", inv.name), Toast.LENGTH_LONG).show()
            onDone()
        }
        return
    }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(t("group.switch.title")) },
        text = { Text(t("group.switch.body", Group.name(), inv.name)) },
        confirmButton = {
            TextButton(onClick = {
                Group.join(inv); Essentials.applyDefaults(ctx)
                Toast.makeText(ctx, t("group.joined", inv.name), Toast.LENGTH_LONG).show()
                onDone()
            }) { Text(t("group.switch.ok")) }
        },
        dismissButton = { TextButton(onClick = onDone) { Text(t("btn.cancel")) } },
    )
}

@Composable
fun GroupWelcome(onSolo: () -> Unit) {
    Column(Modifier.fillMaxSize().background(Brand.Bg).verticalScroll(rememberScrollState())) {
        BrandBar("TunnelBox", t("group.welcome.sub"))
        GroupJoinCreate()
        UCard {
            CardTitle(t("solo.title"), Icons.Filled.Person, Brand.Grey)
            Hint(t("solo.desc"))
            Spacer(Modifier.height(10.dp))
            androidx.compose.material3.OutlinedButton(onClick = onSolo, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                Text(t("solo.btn"), fontWeight = FontWeight.SemiBold)
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** Entrar em um grupo pelo QR ou criar um: usado na tela inicial e, no modo avulso, dentro das abas. */
@Composable
fun GroupJoinCreate() {
    val ctx = LocalContext.current
    var name by remember { mutableStateOf("") }
    var inv by remember { mutableStateOf<GroupInvite?>(null) }
    val scan = rememberQrScanner { txt ->
        val g = GroupQr.parse(txt)
        if (g == null) Toast.makeText(ctx, t("group.qr.invalid"), Toast.LENGTH_LONG).show() else inv = g
    }
    Column {
        UCard {
            CardTitle(t("group.join.title"), Icons.Filled.QrCodeScanner)
            Hint(t("group.join.desc"))
            Spacer(Modifier.height(10.dp))
            BigButton(t("group.join.btn"), scan, icon = Icons.Filled.QrCodeScanner)
        }
        UCard {
            CardTitle(t("group.create.title"), Icons.Filled.GroupAdd, Brand.Green)
            Hint(t("group.create.desc"))
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(name, { name = it.take(40) }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(t("group.name")) }, placeholder = { Text(t("group.name.ph")) })
            Spacer(Modifier.height(10.dp))
            BigButton(t("group.create.btn"), {
                Group.create(name)
                Essentials.applyDefaults(ctx)
            }, icon = Icons.Filled.GroupAdd, color = Brand.Green)
        }
    }
    JoinGroupConfirm(inv) { inv = null }
}

/** QR de convite do grupo, para outra pessoa entrar lendo pelo app. */
@Composable
fun InviteDialog(onClose: () -> Unit) {
    val qr = remember { QrUtils.make(Group.qrText()) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(t("invite.title", Group.name())) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                Image(qr.asImageBitmap(), contentDescription = "QR", modifier = Modifier.size(240.dp))
                Spacer(Modifier.height(8.dp))
                Text(t("invite.desc"), fontSize = 13.sp, color = Brand.Text2, textAlign = TextAlign.Center)
                Spacer(Modifier.height(6.dp))
                Text(t("invite.warn"), fontSize = 12.sp, color = Brand.Amber, textAlign = TextAlign.Center)
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(t("btn.close")) } },
    )
}
