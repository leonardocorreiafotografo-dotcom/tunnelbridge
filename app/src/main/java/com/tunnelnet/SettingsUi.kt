package com.tunnelnet

import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tunnelnet.license.LicenseManager
import com.tunnelnet.mesh.MeshManager
import com.tunnelnet.mesh.MeshService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
private fun SwitchRow(title: String, desc: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Text(desc, fontSize = 12.sp, color = Brand.Text2)
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
fun SettingsTab() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val g by Group.current.collectAsState()
    val meshOn by AppState.meshOn.collectAsState()
    val upd by Updater.state.collectAsState()
    var loc by remember { mutableIntStateOf(MeshManager.locMode()) }
    var relayMode by remember { mutableIntStateOf(MeshManager.mode()) }
    var relayMb by remember { mutableIntStateOf(MeshManager.limitMb()) }
    var warnOff by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    var invite by remember { mutableStateOf(false) }
    var leave by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var joinInv by remember { mutableStateOf<GroupInvite?>(null) }
    val scan = rememberQrScanner { txt ->
        val gi = GroupQr.parse(txt)
        if (gi == null) Toast.makeText(ctx, t("group.qr.invalid"), Toast.LENGTH_LONG).show() else joinInv = gi
    }
    val choice by I18n.choice.collectAsState()

    Column(Modifier.fillMaxSize().background(Brand.Bg).verticalScroll(rememberScrollState())) {
        NicknameSection()

        UCard {
            CardTitle(t("set.group"), Icons.Filled.Groups)
            Text(g?.name ?: "", fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Spacer(Modifier.height(8.dp))
            BigButton(t("invite.addMembers"), { invite = true }, icon = Icons.Filled.PersonAdd, color = Brand.Green)
            Spacer(Modifier.height(6.dp))
            Row {
                TextButton(onClick = { rename = true }) { Text(t("set.group.rename")) }
                TextButton(onClick = scan) { Text(t("set.group.other")) }
                TextButton(onClick = { leave = true }) { Text(t("set.group.leave"), color = Brand.Red) }
            }
        }

        UCard {
            CardTitle(t("set.essential"), Icons.Filled.Hub)
            Hint(t("set.essential.desc"))
            SwitchRow(t("set.mesh"), t("set.mesh.d"), meshOn) { on ->
                if (on) { Essentials.applyDefaults(ctx); MeshService.start(ctx, "client") }
                else warnOff = t("set.mesh.warn") to { MeshManager.setWanted(false, "client"); MeshService.stop(ctx) }
            }
            SwitchRow(t("set.loc"), t("set.loc.d"), loc == 2) { on ->
                if (on) { loc = 2; MeshManager.setLocMode(2) }
                else warnOff = t("set.loc.warn") to { loc = 0; MeshManager.setLocMode(0) }
            }
            Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                OutlinedButton(onClick = { try { ctx.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) } catch (_: Exception) { } }, Modifier.weight(1f)) {
                    Text("Bluetooth", fontSize = 13.sp)
                }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = { try { ctx.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) } catch (_: Exception) { } }, Modifier.weight(1f)) {
                    Text("GPS", fontSize = 13.sp)
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = androidx.compose.ui.graphics.Color(0xFFEDF0F5))
            Text(t("set.relay"), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            Hint(t("set.relay.d"))
            Row {
                listOf(0 to t("mesh.relay.always"), 1 to t("mesh.relay.charging")).forEach { (m, label) ->
                    TextButton(onClick = { relayMode = m; MeshManager.setMode(m) }) {
                        Text(label, fontWeight = if (relayMode == m) FontWeight.Bold else FontWeight.Normal, color = if (relayMode == m) Brand.Blue else Brand.Grey, fontSize = 13.sp)
                    }
                }
            }
            Row {
                listOf(5, 20, 50, 100).forEach { mb ->
                    TextButton(onClick = { relayMb = mb; MeshManager.setLimitMb(mb) }) {
                        Text("$mb MB", fontWeight = if (relayMb == mb) FontWeight.Bold else FontWeight.Normal, color = if (relayMb == mb) Brand.Blue else Brand.Grey, fontSize = 13.sp)
                    }
                }
            }
        }

        UCard {
            CardTitle(t("set.update"), Icons.Filled.SystemUpdate)
            Text(t("set.version", Updater.localName(ctx)), fontSize = 14.sp)
            Spacer(Modifier.height(4.dp))
            Text(
                when (val s = upd) {
                    is Updater.State.Checking -> t("upd.checking")
                    is Updater.State.UpToDate -> t("upd.uptodate")
                    is Updater.State.Available -> t("upd.available", s.name)
                    is Updater.State.Downloading -> t("upd.downloading", s.pct)
                    is Updater.State.Ready -> t("upd.ready", s.name)
                    is Updater.State.Failed -> t("upd.failed", s.msg)
                    else -> t("upd.auto")
                }, fontSize = 13.sp, color = Brand.Text2,
            )
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = {
                scope.launch { withContext(Dispatchers.IO) { Updater.check(ctx, force = true) } }
            }, modifier = Modifier.fillMaxWidth()) { Text(t("upd.check")) }
        }

        UCard {
            CardTitle(t("home.lang"), Icons.Filled.Language)
            val opts = listOf("system" to t("lang.system"), "pt" to "Português", "en" to "English", "es" to "Español")
            opts.chunked(2).forEach { row ->
                Row {
                    row.forEach { (code, label) ->
                        TextButton(onClick = { I18n.set(ctx, code) }) {
                            Text(label, fontWeight = if (choice == code) FontWeight.Bold else FontWeight.Normal, color = if (choice == code) Brand.Blue else Brand.Grey)
                        }
                    }
                }
            }
        }

        BatterySection()
        if (LicenseManager.mode(ctx) == LicenseManager.Mode.CREATOR) GeneratorSection()
        UCard {
            CardTitle(t("set.about"), Icons.Filled.Info)
            Hint(t("set.about.d"))
        }
        LogsSection()
        Spacer(Modifier.height(24.dp))
    }

    warnOff?.let { (msg, act) ->
        AlertDialog(
            onDismissRequest = { warnOff = null },
            title = { Text(t("set.off.title")) },
            text = { Text(msg) },
            confirmButton = { TextButton(onClick = { warnOff = null; act() }) { Text(t("set.off.ok"), color = Brand.Red) } },
            dismissButton = { TextButton(onClick = { warnOff = null }) { Text(t("set.off.keep")) } },
        )
    }
    if (invite) InviteDialog { invite = false }
    JoinGroupConfirm(joinInv) { joinInv = null }
    if (rename) {
        var n by remember { mutableStateOf(Group.name()) }
        AlertDialog(
            onDismissRequest = { rename = false },
            title = { Text(t("set.group.rename")) },
            text = {
                Column {
                    OutlinedTextField(n, { n = it.take(40) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(6.dp))
                    Hint(t("set.group.rename.d"))
                }
            },
            confirmButton = { TextButton(onClick = { Group.rename(n); rename = false }) { Text(t("btn.confirm")) } },
            dismissButton = { TextButton(onClick = { rename = false }) { Text(t("btn.cancel")) } },
        )
    }
    if (leave) {
        AlertDialog(
            onDismissRequest = { leave = false },
            title = { Text(t("set.group.leave")) },
            text = { Text(t("set.group.leave.d")) },
            confirmButton = {
                TextButton(onClick = {
                    leave = false
                    if (AppState.hostRunning.value) com.tunnelnet.host.HostService.stop(ctx)
                    if (AppState.clientRunning.value) com.tunnelnet.client.ClientVpnService.stop(ctx)
                    Group.leave()
                }) { Text(t("set.group.leave"), color = Brand.Red) }
            },
            dismissButton = { TextButton(onClick = { leave = false }) { Text(t("btn.cancel")) } },
        )
    }
}

