package com.tunnelnet

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Cofre do aparelho: cifra o que o app guarda (históricos, chave da conversa privada) com uma
 * chave AES-256 que fica no Android Keystore e não sai do aparelho. Se o Keystore falhar
 * (alguns aparelhos antigos), usa uma chave aleatória guardada nas preferências privadas do app.
 */
object Vault {
    private const val ALIAS = "tn_vault_v1"
    @Volatile private var key: SecretKey? = null
    private var appCtx: Context? = null

    @Synchronized
    fun init(ctx: Context) {
        if (key != null) return
        appCtx = ctx.applicationContext
        key = try { keystoreKey() } catch (e: Exception) {
            AppState.log("cofre: keystore indisponível (${e.message}), usando chave local")
            fallbackKey(ctx)
        }
    }

    private fun keystoreKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return g.generateKey()
    }

    private fun fallbackKey(ctx: Context): SecretKey {
        val p = ctx.getSharedPreferences("tb_vault", Context.MODE_PRIVATE)
        val hex = p.getString("k", null) ?: ByteArray(32).also { SecureRandom().nextBytes(it) }
            .joinToString("") { "%02x".format(it) }.also { p.edit().putString("k", it).apply() }
        return SecretKeySpec(ByteArray(32) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }, "AES")
    }

    fun seal(plain: ByteArray): ByteArray {
        val k = key ?: throw IllegalStateException("cofre fechado")
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, k)
        return c.iv + c.doFinal(plain)
    }

    fun open(data: ByteArray): ByteArray? = try {
        val k = key ?: throw IllegalStateException("cofre fechado")
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, data.copyOfRange(0, 12)))
        c.doFinal(data, 12, data.size - 12)
    } catch (_: Exception) { null }

    fun writeFile(f: File, plain: ByteArray) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeBytes(seal(plain))
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    fun readFile(f: File): ByteArray? = if (!f.exists()) null else try { open(f.readBytes()) } catch (_: Exception) { null }
}
