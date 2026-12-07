package com.tunnelnet

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.tunnelnet.client.ClientVpnService
import com.tunnelnet.host.HostService
import com.tunnelnet.mesh.MeshService
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Atualização interna: ao abrir, o app consulta a versão publicada; se houver uma nova, baixa o APK
 * e abre o instalador do Android. Fora da Play Store o Android exige um toque em "Instalar"
 * (não existe instalação silenciosa). Tudo o que o app guarda (grupo, conversas, licença) continua,
 * porque a nova versão tem a mesma assinatura; antes de abrir o instalador conferimos isso.
 */
object Updater {
    private const val BASE = "https://github.com/leonardocorreiafotografo-dotcom/tunnelbridge/releases/download/latest/"
    private const val VERSION_URL = BASE + "version.json"
    private const val APK_URL = BASE + "TunnelNet-release.apk"
    private const val CHECK_EVERY_MS = 3 * 3600_000L

    sealed class State {
        object Idle : State()
        object Checking : State()
        object UpToDate : State()
        data class Available(val code: Int, val name: String) : State()
        data class Downloading(val pct: Int) : State()
        data class Ready(val file: File, val name: String) : State()
        data class Failed(val msg: String) : State()
    }

    val state = MutableStateFlow<State>(State.Idle)

    fun localCode(ctx: Context): Long = try {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()
    } catch (_: Exception) { 0L }

    fun localName(ctx: Context): String = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "" } catch (_: Exception) { "" }

    private fun get(url: String, max: Int): ByteArray {
        var u = url
        repeat(5) {
            val c = URL(u).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 8000; c.readTimeout = 20000
            c.setRequestProperty("User-Agent", "TunnelNet-Updater")
            val code = c.responseCode
            if (code in 300..399) { u = c.getHeaderField("Location") ?: throw IllegalStateException("redir"); c.disconnect(); return@repeat }
            if (code != 200) { c.disconnect(); throw IllegalStateException("HTTP $code") }
            return c.inputStream.use { it.readNBytesCompat(max) }.also { c.disconnect() }
        }
        throw IllegalStateException("redir")
    }

    private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (out.size() < max) {
            val n = read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** Consulta (no máximo a cada 3 h, a não ser que [force]). Chamar fora da thread principal. */
    fun check(ctx: Context, force: Boolean = false) {
        val p = ctx.getSharedPreferences("tb", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!force && now - p.getLong("updCheck", 0L) < CHECK_EVERY_MS) return
        if (state.value is State.Downloading) return
        state.value = State.Checking
        try {
            val v = VersionCheck.parse(String(get(VERSION_URL, 4096), Charsets.UTF_8))
                ?: throw IllegalStateException("version.json")
            p.edit().putLong("updCheck", now).apply()
            state.value = if (VersionCheck.isNewer(v.first, localCode(ctx))) State.Available(v.first, v.second) else State.UpToDate
        } catch (e: Exception) {
            state.value = State.Failed(e.message ?: "erro")
        }
    }

    /** Checagem em segundo plano (malha ligada): se houver versão nova, avisa com uma notificação, uma vez por versão. */
    fun backgroundCheck(ctx: Context) {
        try {
            val p = ctx.getSharedPreferences("tb", Context.MODE_PRIVATE)
            val v = VersionCheck.parse(String(get(VERSION_URL, 4096), Charsets.UTF_8)) ?: return
            if (!VersionCheck.isNewer(v.first, localCode(ctx))) return
            if (p.getInt("updNotified", 0) == v.first) return
            p.edit().putInt("updNotified", v.first).putLong("updCheck", 0L).apply()
            Notif.alert(ctx, t("upd.notif.title"), t("upd.notif.body", v.second))
        } catch (_: Exception) { }
    }

    /** Baixa o APK novo e confere se é nosso (mesma assinatura). Chamar fora da thread principal. */
    fun download(ctx: Context) {
        val av = state.value as? State.Available ?: return
        try {
            state.value = State.Downloading(0)
            val dir = File(ctx.cacheDir, "update").apply { mkdirs() }
            val f = File(dir, "TunnelNet.apk")
            var u = APK_URL
            var conn: HttpURLConnection? = null
            for (i in 0 until 5) {
                val c = URL(u).openConnection() as HttpURLConnection
                c.instanceFollowRedirects = false
                c.connectTimeout = 10000; c.readTimeout = 30000
                val code = c.responseCode
                if (code in 300..399) { u = c.getHeaderField("Location") ?: break; c.disconnect(); continue }
                if (code != 200) { c.disconnect(); throw IllegalStateException("HTTP $code") }
                conn = c; break
            }
            val c = conn ?: throw IllegalStateException("redir")
            val total = c.contentLengthLong.takeIf { it > 0 } ?: 6_000_000L
            c.inputStream.use { ins ->
                f.outputStream().use { out ->
                    val buf = ByteArray(32 * 1024)
                    var got = 0L
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        got += n
                        if (got > 60_000_000L) throw IllegalStateException("grande demais")
                        state.value = State.Downloading(((got * 100) / total).toInt().coerceIn(0, 99))
                    }
                }
            }
            c.disconnect()
            if (!sameSigner(ctx, f)) { f.delete(); throw IllegalStateException(t("upd.badSign")) }
            state.value = State.Ready(f, av.name)
        } catch (e: Exception) {
            state.value = State.Failed(e.message ?: "erro")
        }
    }

    @Suppress("DEPRECATION")
    private fun certs(ctx: Context, pkgFile: File?): Set<String> {
        val pm = ctx.packageManager
        val sigs = if (Build.VERSION.SDK_INT >= 28) {
            val pi = if (pkgFile == null) pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            else pm.getPackageArchiveInfo(pkgFile.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
            pi?.signingInfo?.let { si -> if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory }
        } else {
            val pi = if (pkgFile == null) pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNATURES)
            else pm.getPackageArchiveInfo(pkgFile.absolutePath, PackageManager.GET_SIGNATURES)
            pi?.signatures
        } ?: return emptySet()
        return sigs.map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) } }.toSet()
    }

    private fun sameSigner(ctx: Context, f: File): Boolean = try {
        val mine = certs(ctx, null)
        val theirs = certs(ctx, f)
        mine.isNotEmpty() && theirs.isNotEmpty() && mine.intersect(theirs).isNotEmpty() &&
            ctx.packageManager.getPackageArchiveInfo(f.absolutePath, 0)?.packageName == ctx.packageName
    } catch (_: Exception) { false }

    fun canInstall(ctx: Context): Boolean = ctx.packageManager.canRequestPackageInstalls()

    fun openInstallPermission(ctx: Context) {
        try {
            ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) { }
    }

    fun install(ctx: Context) {
        val r = state.value as? State.Ready ?: return
        ChatStore.flush()
        Group.save()
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", r.file)
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
    }
}

/**
 * Depois de atualizar o app (ou religar o celular), volta sozinho o que estava ligado:
 * malha, Base e conexão com a Base. Assim a atualização não derruba o grupo.
 */
class RestartReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val a = intent.action ?: return
        if (a != Intent.ACTION_MY_PACKAGE_REPLACED && a != Intent.ACTION_BOOT_COMPLETED && a != Intent.ACTION_LOCKED_BOOT_COMPLETED) return
        try {
            AppInit.ensure(ctx)
            restore(ctx)
        } catch (e: Exception) {
            AppState.log("reinício: ${e.message}")
        }
    }

    companion object {
        fun restore(ctx: Context) {
            val p = ctx.getSharedPreferences("tb", Context.MODE_PRIVATE)
            if (!p.getBoolean("onboarded", false)) return
            if (com.tunnelnet.mesh.MeshManager.wantedOn() && MeshPerms.btMissing(ctx).isEmpty() && !com.tunnelnet.mesh.MeshManager.isActive()) {
                MeshService.start(ctx, "client")
            }
            if (p.getBoolean("hostWanted", false) && !AppState.hostRunning.value) HostService.start(ctx)
            if (p.getBoolean("clientWanted", false) && !AppState.clientRunning.value && VpnService.prepare(ctx) == null) {
                Session.parse(p.getString("session", null))?.let { ClientVpnService.start(ctx, it, false) }
            }
        }
    }
}
