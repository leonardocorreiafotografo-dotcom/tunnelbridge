package com.tunnelnet.license

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

/**
 * Fala com o servidor de licenças (Pix no Brasil via PixGo, cartão/cripto no exterior via
 * Onramp Pay + MoonPay). O servidor devolve a cobrança; este app só consulta de tempos em
 * tempos até a licença chegar pronta — a emissão em si acontece no servidor, na hora que o
 * pagamento é confirmado.
 */
object PurchaseApi {
    /** Endereço do servidor de licenças (guardado em XOR, montado em runtime — ver com.tunnelnet.Obf). */
    var baseUrl: String = com.tunnelnet.Obf.LICENSE_BASE

    class ApiException(message: String) : Exception(message)

    data class OrderResult(
        val orderId: String,
        val pixCopyPaste: String?,
        val pixReceiverName: String?,
        val checkoutUrl: String?,
        val testMode: Boolean = false,
    )

    data class StatusResult(val status: String, val licenseCode: String?)

    data class Plan(
        val id: String,
        val name: String,
        val nights: Int,
        val maxClients: Int,
        val maxChat: Int,
        val priceBRL: String,
        val priceUSD: String,
    )

    private fun post(path: String, body: JSONObject): JSONObject {
        val c = URL(baseUrl + path).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.connectTimeout = 15_000
            c.readTimeout = 15_000
            OutputStreamWriter(c.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
            return readJson(c)
        } finally { c.disconnect() }
    }

    private fun get(path: String): JSONObject {
        val c = URL(baseUrl + path).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "GET"
            c.connectTimeout = 15_000
            c.readTimeout = 15_000
            return readJson(c)
        } finally { c.disconnect() }
    }

    private fun getArray(path: String): JSONArray {
        val c = URL(baseUrl + path).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "GET"
            c.connectTimeout = 15_000
            c.readTimeout = 15_000
            val ok = c.responseCode in 200..299
            val stream = if (ok) c.inputStream else c.errorStream
            val text = stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() } ?: ""
            if (!ok) throw ApiException("erro do servidor (${c.responseCode})")
            return try { JSONArray(text) } catch (_: Exception) { JSONArray() }
        } finally { c.disconnect() }
    }

    /** Lista os planos disponíveis pro cliente escolher antes de comprar. */
    fun fetchPlans(): List<Plan> {
        val arr = getArray("/plans")
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Plan(
                id = o.getString("id"),
                name = o.optString("name", "Plano"),
                nights = o.optInt("nights", 0),
                maxClients = o.optInt("maxClients", 0),
                maxChat = o.optInt("maxChat", o.optInt("maxClients", 0)),
                priceBRL = o.optString("priceBRL", "0"),
                priceUSD = o.optString("priceUSD", "0"),
            )
        }
    }

    private fun readJson(c: HttpURLConnection): JSONObject {
        val ok = c.responseCode in 200..299
        val stream = if (ok) c.inputStream else c.errorStream
        val text = stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() } ?: ""
        val json = try { JSONObject(text) } catch (_: Exception) { JSONObject() }
        if (!ok) throw ApiException(json.optString("error", "erro do servidor (${c.responseCode})"))
        return json
    }

    /** Cria o pedido. [region] = "br" (Pix, exige [cpfCnpj] de quem paga) ou "intl" (cartão, exige [email]). */
    fun createOrder(deviceId: String, region: String, planId: String, email: String? = null, cpfCnpj: String? = null): OrderResult {
        val body = JSONObject().put("deviceId", deviceId).put("region", region).put("planId", planId)
        if (email != null) body.put("email", email)
        if (cpfCnpj != null) body.put("cpfCnpj", cpfCnpj)
        val r = post("/orders", body)
        val pix = r.optJSONObject("pix")
        return OrderResult(
            orderId = r.getString("orderId"),
            pixCopyPaste = pix?.optString("copyPaste")?.takeIf { it.isNotBlank() },
            pixReceiverName = pix?.optString("receiverName")?.takeIf { it.isNotBlank() },
            checkoutUrl = r.optString("checkoutUrl").takeIf { it.isNotBlank() },
            testMode = r.optBoolean("testMode", false),
        )
    }

    /** Consulta se o pedido já foi pago. Chamar de tempos em tempos (ex.: a cada 3s). */
    fun pollStatus(orderId: String): StatusResult {
        val r = get("/orders/$orderId")
        return StatusResult(r.optString("status", "pending"), r.optString("licenseCode").takeIf { it.isNotBlank() })
    }

    /** Só existe enquanto o servidor estiver em modo teste (TEST_MODE=true): simula o pagamento. */
    fun testPay(orderId: String) {
        post("/test/pay", JSONObject().put("orderId", orderId))
    }
}
