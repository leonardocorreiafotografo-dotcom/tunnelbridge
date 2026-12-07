package com.tunnelnet

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Debug
import java.io.File
import java.security.MessageDigest

/**
 * Checagens de integridade distribuídas: o APK foi assinado com a chave oficial, não está sendo
 * depurado nem instrumentado (Frida/Xposed) e não está marcado como depurável. Nada no Android
 * impede engenharia reversa de verdade; isto detecta a cópia repassada (recompilada/reassinada)
 * ou sob análise dinâmica e, nesse caso, degrada em silêncio — as funções de rede simplesmente
 * param de funcionar, sem mensagem óbvia de "adulteração detectada".
 */
object IntegrityGuard {
    // SHA-256 dos certificados aceitos: a chave de desenvolvimento (comitada) e a de release anônima.
    // Quando você assinar o release com a keystore nova, a verificação já reconhece as duas.
    private val OFFICIAL = setOf(
        "B3C06066FCA7271BBF772C6D19A302E57A1D41EE7BF62A3A71A43911CAED8959",
        "533A8AD8C38F0CB093D829BBD4E50400B9E845A26203ED0D08467E82B999CB43",
    )

    @Volatile var genuine: Boolean = true
        private set
    @Volatile var reason: String = ""
        private set
    @Volatile private var checked = false

    /** Resultado desta checagem (não guarda estado "falso" de uma checagem transitória de debug). */
    fun check(ctx: Context): Boolean {
        val sig = signatureOk(ctx)
        val dbg = debuggable(ctx)
        val dynamic = underAnalysis()
        val ok = sig && !dbg && !dynamic
        // Só "trava" por assinatura/depurável, que são permanentes; a instrumentação é avaliada a cada chamada.
        if (!checked) { checked = true; genuine = sig && !dbg }
        if (!ok && reason.isEmpty()) reason = when { !sig -> "assinatura"; dbg -> "depuravel"; else -> "analise" }
        return ok
    }

    /** Usado espalhado pelo fluxo de rede: combina a checagem persistente com uma leve de runtime. */
    fun trustworthy(ctx: Context): Boolean = genuine && !underAnalysis()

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
        val md = MessageDigest.getInstance("SHA-256")
        sigs.isNotEmpty() && sigs.any { md.digest(it.toByteArray()).joinToString("") { b -> "%02X".format(b) } in OFFICIAL }
    } catch (_: Exception) { false }

    /** FLAG_DEBUGGABLE ligado = build de depuração ou reempacotado para depurar. */
    private fun debuggable(ctx: Context): Boolean = try {
        (ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    } catch (_: Exception) { false }

    private fun underAnalysis(): Boolean = debuggerAttached() || fridaOrXposed()

    private fun debuggerAttached(): Boolean = try {
        Debug.isDebuggerConnected() || Debug.waitingForDebugger()
    } catch (_: Exception) { false }

    /** Procura vestígios comuns de Frida/Xposed/substrate sem travar por falso positivo bobo. */
    private fun fridaOrXposed(): Boolean {
        // 1) classes do Xposed carregadas no processo
        for (c in arrayOf("de.robv.android.xposed.XposedBridge", "de.robv.android.xposed.XC_MethodHook")) {
            try { Class.forName(c); return true } catch (_: Throwable) { }
        }
        // 2) bibliotecas de instrumentação mapeadas na memória do processo
        try {
            val maps = File("/proc/self/maps")
            if (maps.canRead()) {
                val txt = maps.readText()
                if (txt.contains("frida") || txt.contains("gum-js-loop") || txt.contains("libsubstrate") || txt.contains("XposedBridge")) return true
            }
        } catch (_: Throwable) { }
        return false
    }
}
