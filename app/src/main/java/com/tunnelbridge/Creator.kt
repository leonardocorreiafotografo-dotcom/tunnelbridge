package com.tunnelbridge

import java.security.MessageDigest

/** Trava do modo Aparelho A: só o criador (com a senha mestra) pode usar. */
object Creator {
    private const val MASTER_HASH = "0d5902fef3181948b1c74f6c5dd38f7f4c9c4886aad8983343fb0cb0b0b3826f"

    fun check(password: String): Boolean {
        val d = MessageDigest.getInstance("SHA-256").digest(password.trim().uppercase().toByteArray())
        return d.joinToString("") { "%02x".format(it) } == MASTER_HASH
    }
}
