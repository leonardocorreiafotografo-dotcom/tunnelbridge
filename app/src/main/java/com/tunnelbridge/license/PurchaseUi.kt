package com.tunnelbridge.license

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import android.content.Context
import android.widget.Toast
import com.tunnelbridge.Section
import com.tunnelbridge.StatusPill
import com.tunnelbridge.t
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val PGreen = Color(0xFF2E7D32)
private val PRed = Color(0xFFC62828)
private fun toast(ctx: Context, msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()

/** Compra do plano (30 dias / Base+3): Pix no Brasil, cartão (cripto por trás) no exterior. */
@Composable
fun PurchaseSection() {
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var order by remember { mutableStateOf<PurchaseApi.OrderResult?>(null) }
    var done by remember { mutableStateOf(false) }
    var askEmail by remember { mutableStateOf(false) }
    var email by remember { mutableStateOf("") }

    fun startPolling(orderId: String) {
        scope.launch {
            while (true) {
                delay(3000)
                val st = try {
                    withContext(Dispatchers.IO) { PurchaseApi.pollStatus(orderId) }
                } catch (_: Exception) { continue }
                if (st.status == "paid" && st.licenseCode != null) {
                    val err = LicenseManager.activate(st.licenseCode)
                    if (err == null) LicenseManager.prepareHostStart(ctx) // após pagar, a contagem já começa
                    done = true
                    toast(ctx, t("buy.done"))
                    break
                }
                if (st.status == "error") { error = t("buy.err.payment"); break }
            }
        }
    }

    fun buy(region: String, emailArg: String?) {
        busy = true; error = null
        val myId = LicenseCore.prettyDeviceId(LicenseManager.deviceId)
        scope.launch {
            try {
                val r = withContext(Dispatchers.IO) { PurchaseApi.createOrder(myId, region, emailArg) }
                order = r
                busy = false
                if (r.checkoutUrl != null) ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(r.checkoutUrl)))
                startPolling(r.orderId)
            } catch (e: Exception) {
                busy = false
                error = e.message ?: t("buy.err.generic")
            }
        }
    }

    Section(t("buy.title")) {
        Text(t("buy.desc"))
        Spacer(Modifier.height(6.dp))
        when {
            done -> StatusPill(t("buy.done"), PGreen)
            order != null -> {
                val o = order!!
                if (o.pixCopyPaste != null) {
                    Text(t("buy.pix.hint"))
                    Spacer(Modifier.height(6.dp))
                    o.pixQrBase64?.let { b64 ->
                        try {
                            val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                            if (bmp != null) {
                                Image(bmp.asImageBitmap(), null, Modifier.size(220.dp))
                                Spacer(Modifier.height(6.dp))
                            }
                        } catch (_: Exception) { }
                    }
                    OutlinedButton(onClick = {
                        clip.setText(AnnotatedString(o.pixCopyPaste))
                        toast(ctx, t("toast.copied"))
                    }) { Text(t("btn.copy")) }
                } else if (o.checkoutUrl != null) {
                    Text(t("buy.intl.hint"))
                    Spacer(Modifier.height(6.dp))
                    Button(onClick = { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(o.checkoutUrl))) }) {
                        Text(t("buy.btn.openCheckout"))
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(16.dp))
                    Spacer(Modifier.height(0.dp))
                    Text("  " + t("buy.waiting"))
                }
            }
            else -> {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { buy("br", null) }, enabled = !busy) { Text(t("buy.btn.pix")) }
                    OutlinedButton(onClick = { askEmail = true }, enabled = !busy) { Text(t("buy.btn.card")) }
                }
                if (busy) {
                    Spacer(Modifier.height(8.dp))
                    CircularProgressIndicator(Modifier.size(16.dp))
                }
            }
        }
        error?.let { Spacer(Modifier.height(6.dp)); Text(it, color = PRed) }
    }

    if (askEmail) {
        AlertDialog(
            onDismissRequest = { askEmail = false },
            title = { Text(t("buy.email.title")) },
            text = {
                OutlinedTextField(email, { email = it }, Modifier.fillMaxWidth(), label = { Text(t("buy.email.hint")) })
            },
            confirmButton = {
                Button(onClick = { if (email.contains("@")) { askEmail = false; buy("intl", email) } }) {
                    Text(t("btn.continue"))
                }
            },
            dismissButton = { OutlinedButton(onClick = { askEmail = false }) { Text(t("btn.back")) } },
        )
    }
}
