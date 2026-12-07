package com.tunnelnet

import android.content.Context
import java.security.MessageDigest

/** Trava do modo criador: só quem sabe a senha mestra entra. A senha pode ser trocada dentro do
 *  app (fica guardada só como hash nas preferências; o valor abaixo é o padrão de fábrica). */
object Creator {
    private const val MASTER_HASH = "0b17c3c74b295c7e845d226f6245ce5b65842dcfdf01ee9bbc8ebdfca7c54033"
    @Volatile private var app: Context? = null

    fun init(ctx: Context) { app = ctx.applicationContext }

    private fun hex(password: String): String =
        MessageDigest.getInstance("SHA-256").digest(password.trim().uppercase().toByteArray())
            .joinToString("") { "%02x".format(it) }

    /** Hash da senha atual (o trocado nas preferências, ou o de fábrica). */
    private fun currentHash(): String =
        app?.getSharedPreferences("tb", Context.MODE_PRIVATE)?.getString("creatorHash", null) ?: MASTER_HASH

    fun check(password: String): Boolean = password.isNotBlank() && hex(password) == currentHash()

    /** Guarda o hash da nova senha (chamado ao trocar a senha dentro do app). */
    fun setPasswordHash(password: String) {
        app?.getSharedPreferences("tb", Context.MODE_PRIVATE)?.edit()?.putString("creatorHash", hex(password))?.apply()
    }
}
