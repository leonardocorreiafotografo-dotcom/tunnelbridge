package com.tunnelbridge

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Debug
import java.security.MessageDigest

/**
 * Checagens simples de integridade: o APK foi assinado com a chave oficial e não está
 * sendo depurado. Isto não impede engenharia reversa (nada no Android impede de verdade),
 * mas detecta a cópia repassada (recompilada/reassinada por outra pessoa) e, nessa cópia,
 * desliga as funções de rede — então uma cópia alterada simplesmente não funciona como Base.
 */
object IntegrityGuard {
    // SHA-256 do certificado de assinatura oficial (app/tunnelbridge.jks, alias "tunnelbridge").
    private const val OFFICIAL_CERT_SHA256 = "B3C06066FCA7271BBF772C6D19A302E57A1D41EE7BF62A3A71A43911CAED8959"

    @Volatile var genuine: Boolean = true
        private set
    @Volatile var reason: String = ""
        private set

    fun check(ctx: Context): Boolean {
        val ok = signatureOk(ctx) && !debuggerAttached()
        genuine = ok
        if (!ok) AppState.log("integridade: " + reason)
        return ok
    }

    @Suppress("DEPRECATION")
    private fun signatureOk(ctx: Context): Boolean = try {
        val pm = ctx.packageManager
        val sigs = if (Build.VERSION.SDK_INT >= 28) {
            val info = pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            val h = info.signingInfo
            if (h == null) emptyArray() else if (h.hasMultipleSigners()) h.apkContentsSigners else h.signingCertificateHistory
        } else {
            pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNATURES).signatures ?: emptyArray()
        }
        if (sigs.isEmpty()) { reason = "sem assinatura"; false }
        else {
            val digest = MessageDigest.getInstance("SHA-256")
            val match = sigs.any { digest.digest(it.toByteArray()).joinToString("") { b -> "%02X".format(b) } == OFFICIAL_CERT_SHA256 }
            if (!match) reason = "assinatura diferente (cópia reempacotada)"
            match
        }
    } catch (e: Exception) {
        reason = "erro ao checar assinatura (${e.message})"
        false
    }

    private fun debuggerAttached(): Boolean = try { Debug.isDebuggerConnected() || Debug.waitingForDebugger() } catch (_: Exception) { false }
}
