package com.tunnelnet

import org.json.JSONArray
import org.json.JSONObject

/**
 * Conteúdo do QR Code da Base. A chave (k) é fixa até a Base gerar um "Novo QR";
 * por isso o pareamento sobrevive a desligar/religar Wi‑Fi, internet ou hotspot.
 */
data class Session(
    val baseId: String,
    val key: String,
    val ips: List<String>,
    val socksPort: Int,
    val ctlPort: Int,
    val hostName: String,
    /** Modo família: o dono da Base dispensa o aviso de risco a cada conexão (o aparelho aceita uma vez por Base). */
    val family: Boolean = false,
) {
    fun toJson(): String = JSONObject()
        .put("app", "TunnelBox")
        .put("v", 3)
        .put("b", baseId)
        .put("k", key)
        .put("ips", JSONArray(ips))
        .put("s", socksPort)
        .put("c", ctlPort)
        .put("n", hostName)
        .apply { if (family) put("f", true) }
        .toString()

    companion object {
        fun parse(text: String?): Session? = try {
            val o = JSONObject(text ?: "")
            if ((o.optString("app") != "TunnelBox" && o.optString("app") != "TunnelNet") || o.optInt("v") < 3) null else {
                val arr = o.getJSONArray("ips")
                Session(
                    baseId = o.getString("b"),
                    key = o.getString("k"),
                    ips = (0 until arr.length()).map { arr.getString(it) },
                    socksPort = o.getInt("s"),
                    ctlPort = o.getInt("c"),
                    hostName = o.optString("n", "Base"),
                    family = o.optBoolean("f", false),
                )
            }
        } catch (e: Exception) {
            null
        }
    }
}
