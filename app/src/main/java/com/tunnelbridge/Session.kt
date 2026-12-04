package com.tunnelbridge

import org.json.JSONArray
import org.json.JSONObject

/** Dados transmitidos no QR Code do Aparelho A. */
data class Session(
    val ips: List<String>,
    val socksPort: Int,
    val ctlPort: Int,
    val token: String,
    val hostName: String,
) {
    val socksUser: String get() = "tb"

    fun toJson(): String = JSONObject()
        .put("app", "TunnelBridge")
        .put("v", 1)
        .put("ips", JSONArray(ips))
        .put("s", socksPort)
        .put("c", ctlPort)
        .put("t", token)
        .put("n", hostName)
        .toString()

    companion object {
        fun parse(text: String?): Session? = try {
            val o = JSONObject(text ?: "")
            if (o.optString("app") != "TunnelBridge") null else {
                val arr = o.getJSONArray("ips")
                Session(
                    ips = (0 until arr.length()).map { arr.getString(it) },
                    socksPort = o.getInt("s"),
                    ctlPort = o.getInt("c"),
                    token = o.getString("t"),
                    hostName = o.optString("n", "Aparelho A"),
                )
            }
        } catch (e: Exception) {
            null
        }
    }
}
