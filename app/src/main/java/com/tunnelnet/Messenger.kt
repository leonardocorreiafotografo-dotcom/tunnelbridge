package com.tunnelnet

import com.tunnelnet.client.ControlClient
import com.tunnelnet.mesh.MeshManager
import com.tunnelnet.mesh.MeshPhoto
import org.json.JSONObject

/**
 * Um único caminho para as conversas do grupo, venha a mensagem de onde vier:
 * malha Bluetooth do grupo, Wi-Fi da Base (para quem está conectado nela) ou a própria Base.
 * Envia pelos caminhos disponíveis ao mesmo tempo; quem recebe junta tudo sem repetir (mesmo id).
 *
 * Privado: o texto vai cifrado de ponta a ponta ([E2E]); a Base e a malha só repassam o envelope.
 */
object Messenger {
    private fun me() = AppState.deviceId
    private fun myName() = AppState.deviceName.ifBlank { android.os.Build.MODEL }

    fun canSend(): Boolean = AppState.hostRunning.value || AppState.clientConnected.value || MeshManager.isActive()

    // ------------------------------------------------------------ envio (fora da thread principal)

    fun sendGroup(text: String, kind: String = "text", photo: ByteArray? = null) {
        if (!canSend()) throw IllegalStateException(t("chat.offline"))
        val uid = AppState.newUid()
        val name = myName()
        val pid = photo?.let { "p$uid" }
        if (photo != null) { ChatStore.putPhoto(pid!!, photo); AppState.photos[pid] = photo }
        ChatStore.addGroup(ChatMsg(0, name, text, System.currentTimeMillis(), pid, kind, uid, "", me()))
        if (AppState.hostRunning.value) {
            // Sou a Base: entra na conversa servida pelo Wi-Fi e o espelho manda pela malha.
            AppState.addChat(name, text, pid, kind, uid, to = "", fromId = me())
            return
        }
        var ok = false
        var err: Exception? = null
        if (AppState.clientConnected.value) {
            try {
                when {
                    photo != null -> ControlClient.sendPhoto(android.util.Base64.encodeToString(photo, android.util.Base64.NO_WRAP), text, uid)
                    kind == "buzz" -> ControlClient.sendBuzz(text, uid)
                    else -> ControlClient.sendChat(text, uid)
                }
                ok = true
            } catch (e: Exception) { err = e }
        }
        if (MeshManager.isActive()) {
            val thumb = photo?.let { MeshPhoto.thumb(it) }
            if (photo == null || thumb != null) { MeshManager.sendChat(uid, name, text, kind, thumb, me()); ok = true }
        }
        if (!ok) throw err ?: IllegalStateException(t("chat.offline"))
    }

    fun sendPrivate(peerId: String, text: String, kind: String = "text") {
        if (!canSend()) throw IllegalStateException(t("chat.offline"))
        val key = Identity.keyFor(peerId) ?: throw IllegalStateException(t("chat.private.noKey"))
        val uid = AppState.newUid()
        val name = myName()
        val env = E2E.seal(key, me(), peerId, JSONObject().put("x", text).put("k", kind).put("n", name))
        ChatStore.addPrivate(peerId, ChatMsg(0, name, text, System.currentTimeMillis(), null, kind, uid, peerId, me()))
        if (AppState.hostRunning.value) {
            AppState.addChat(name, env, null, "e2e", uid, to = peerId, fromId = me())
            return
        }
        var ok = false
        var err: Exception? = null
        if (AppState.clientConnected.value) {
            try { ControlClient.sendEnvelope(env, uid, peerId); ok = true } catch (e: Exception) { err = e }
        }
        if (MeshManager.isActive()) { MeshManager.sendPrivate(uid, me(), name, peerId, env); ok = true }
        if (!ok) throw err ?: IllegalStateException(t("chat.offline"))
    }

    // ------------------------------------------------------------ recebimento (de qualquer caminho)

    fun onGroup(from: String, fromId: String, text: String, kind: String, uid: String, time: Long, photoId: String?, fresh: Boolean) {
        if (fromId.isNotEmpty() && fromId == me()) return
        val m = ChatMsg(0, from, text, time, photoId, kind, uid, "", fromId)
        if (!ChatStore.addGroup(m)) return
        if (fromId.isNotEmpty()) Group.touch(fromId, from)
        if (fresh) {
            if (kind == "buzz") Alerts.buzzOnce(uid)
            Notif.incoming(AppState.notifCtx, uid, Group.name().ifBlank { from } + " · " + from, text,
                if (photoId != null && kind == "text") "photo" else kind)
        }
    }

    /** Envelope privado: só abre se for pra mim e se eu já tiver a chave de quem mandou. */
    fun onEnvelope(fromId: String, to: String, env: String, uid: String, time: Long, fresh: Boolean) {
        if (to != me() || fromId.isBlank() || fromId == me()) return
        val key = Identity.keyFor(fromId)
        if (key == null) {
            Identity.later(fromId) { onEnvelope(fromId, to, env, uid, time, fresh) }
            return
        }
        val body = E2E.open(key, fromId, to, env) ?: return
        val name = body.optString("n").ifBlank { Group.members.value[fromId]?.name ?: "?" }
        val kind = body.optString("k", "text")
        val text = body.optString("x")
        if (!ChatStore.addPrivate(fromId, ChatMsg(0, name, text, time, null, kind, uid, to, fromId))) return
        if (fresh) {
            if (kind == "buzz") Alerts.buzzOnce(uid)
            Notif.incoming(AppState.notifCtx, uid, "🔒 $name", text, kind)
        }
    }

    /** Mensagem vinda do Wi-Fi da Base (lista do /ping). */
    fun onFromBase(m: ChatMsg) {
        val fresh = System.currentTimeMillis() - m.time < 90_000
        when {
            m.kind == "e2e" -> onEnvelope(m.fromId, m.to, m.text, m.uid, m.time, fresh)
            m.to.isEmpty() -> onGroup(m.from, m.fromId, m.text, m.kind, m.uid, m.time, m.photoId, fresh)
        }
    }
}
