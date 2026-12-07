package com.tunnelnet.license

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.content.Context
import android.widget.Toast
import com.tunnelnet.Section
import com.tunnelnet.StatusPill
import com.tunnelnet.t
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val PGreen = Color(0xFF2E7D32)
private val PRed = Color(0xFFC62828)
private fun toast(ctx: Context, msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()

private fun pixQrBitmap(copyPaste: String): android.graphics.Bitmap? = try {
    com.tunnelnet.QrUtils.make(copyPaste)
} catch (_: Exception) { null }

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
    var askDoc by remember { mutableStateOf(false) }
    var cpfCnpj by remember { mutableStateOf("") }

    var plans by remember { mutableStateOf<List<PurchaseApi.Plan>>(emptyList()) }
    var plansError by remember { mutableStateOf<String?>(null) }
    var selectedPlanId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        try {
            val list = withContext(Dispatchers.IO) { PurchaseApi.fetchPlans() }
            plans = list
            if (selectedPlanId == null) selectedPlanId = list.firstOrNull()?.id
        } catch (e: Exception) {
            plansError = e.message ?: t("buy.err.generic")
        }
    }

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

    fun buy(region: String, emailArg: String?, cpfCnpjArg: String? = null) {
        val planId = selectedPlanId ?: return
        busy = true; error = null
        val myId = LicenseCore.prettyDeviceId(LicenseManager.deviceId)
        scope.launch {
            try {
                val r = withContext(Dispatchers.IO) { PurchaseApi.createOrder(myId, region, planId, emailArg, cpfCnpjArg) }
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
                    if (o.pixReceiverName != null) {
                        Spacer(Modifier.height(4.dp))
                        Text(t("buy.pix.receiver", o.pixReceiverName), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.height(6.dp))
                    val qrBitmap = pixQrBitmap(o.pixCopyPaste)
                    if (qrBitmap != null) {
                        Image(qrBitmap.asImageBitmap(), null, Modifier.size(220.dp))
                        Spacer(Modifier.height(6.dp))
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
                } else if (o.testMode) {
                    StatusPill(t("buy.testMode"), Color(0xFFEF6C00))
                    Spacer(Modifier.height(6.dp))
                    Text(t("buy.testMode.desc"), fontSize = 13.sp)
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = {
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { PurchaseApi.testPay(o.orderId) }
                            } catch (e: Exception) {
                                error = e.message ?: t("buy.err.generic")
                            }
                        }
                    }) { Text(t("buy.testMode.btn")) }
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(16.dp))
                    Spacer(Modifier.height(0.dp))
                    Text("  " + t("buy.waiting"))
                }
            }
            else -> {
                when {
                    plansError != null -> Text(plansError!!, color = PRed)
                    plans.isEmpty() -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(16.dp))
                        Spacer(Modifier.height(0.dp))
                        Text("  " + t("buy.plans.loading"))
                    }
                    else -> {
                        Text(t("buy.plans.title"), fontSize = 13.sp, color = Color.Gray)
                        Spacer(Modifier.height(6.dp))
                        Column {
                            plans.forEach { p ->
                                val selected = p.id == selectedPlanId
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 2.dp)
                                        .border(1.dp, if (selected) PGreen else Color.Gray, RoundedCornerShape(8.dp))
                                        .clickable { selectedPlanId = p.id }
                                        .padding(10.dp),
                                ) {
                                    RadioButton(selected = selected, onClick = { selectedPlanId = p.id })
                                    Column {
                                        Text(t("buy.plan.line1", p.name, p.nights), fontSize = 14.sp)
                                        Text(
                                            t("buy.plan.line2", p.maxClients, p.priceBRL, p.priceUSD),
                                            fontSize = 12.sp, color = Color.Gray,
                                        )
                                        if (p.maxChat > p.maxClients) {
                                            Text(
                                                t("buy.plan.line3", p.maxChat),
                                                fontSize = 12.sp, color = PGreen,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { askDoc = true }, enabled = !busy && selectedPlanId != null) { Text(t("buy.btn.pix")) }
                            OutlinedButton(onClick = { askEmail = true }, enabled = !busy && selectedPlanId != null) { Text(t("buy.btn.card")) }
                        }
                    }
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

    if (askDoc) {
        val digits = cpfCnpj.filter { it.isDigit() }
        AlertDialog(
            onDismissRequest = { askDoc = false },
            title = { Text(t("buy.doc.title")) },
            text = {
                androidx.compose.foundation.layout.Column {
                    OutlinedTextField(cpfCnpj, { cpfCnpj = it }, Modifier.fillMaxWidth(), label = { Text(t("buy.doc.hint")) })
                    Spacer(Modifier.height(6.dp))
                    Text(t("buy.doc.desc"), color = Color.Gray)
                }
            },
            confirmButton = {
                Button(
                    onClick = { askDoc = false; buy("br", null, digits) },
                    enabled = digits.length == 11 || digits.length == 14,
                ) { Text(t("btn.continue")) }
            },
            dismissButton = { OutlinedButton(onClick = { askDoc = false }) { Text(t("btn.back")) } },
        )
    }
}
