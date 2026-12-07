package com.tunnelnet

/**
 * Esconde strings sensíveis (como o endereço do servidor de licenças) do `strings`/Jadx:
 * elas ficam guardadas em XOR e só viram texto na hora de usar. A chave é montada de três
 * pedaços em tempo de execução, para não aparecer inteira em lugar nenhum. Isto não é
 * criptografia de verdade — só eleva o custo de quem abre o APK para ler as constantes.
 */
object Obf {
    private val ka = intArrayOf(0x5A, 0x3C, 0x71, 0x0E, 0x9B)
    private val kb = intArrayOf(0x24, 0xD7, 0x4F, 0x88)
    private val kc = intArrayOf(0x13, 0x6E, 0xA2)

    private val key: IntArray by lazy {
        val out = ArrayList<Int>(ka.size + kb.size + kc.size)
        val mx = maxOf(ka.size, kb.size, kc.size)
        for (i in 0 until mx) {
            if (i < ka.size) out.add(ka[i])
            if (i < kb.size) out.add(kb[i])
            if (i < kc.size) out.add(kc[i])
        }
        out.toIntArray()
    }

    fun dec(enc: ByteArray): String {
        val b = ByteArray(enc.size)
        for (i in enc.indices) b[i] = ((enc[i].toInt() and 0xFF) xor key[i % key.size]).toByte()
        return String(b, Charsets.UTF_8)
    }

    /** Endereço do servidor de licenças, guardado em XOR. */
    val LICENSE_BASE: String by lazy {
        dec(byteArrayOf(50, 80, 103, 76, -92, 84, 94, 96, -42, 124, -23, -11, 43, 81, 122, 80, -6, 10, 16, 61, -55, 108, -28, -18, 63, 9, 116, 82, -94, 67, 69, 119, -116, 102, -25, -24, 46, 77, 125, 91, -78, 28, 2, 38, -42, 107, -90, -8, 53, 73))
    }
}
