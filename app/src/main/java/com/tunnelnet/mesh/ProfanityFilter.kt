package com.tunnelnet.mesh

/**
 * Censura automaticamente xingamentos/palavrões bem comuns (PT-BR, com um pouco de EN/ES) nas
 * mensagens do mural social da malha (aberto a qualquer um por perto), trocando as palavras por
 * asteriscos antes de enviar. Não é perfeito — não pega tudo, pode deixar passar variações — é
 * moderação de primeira camada pra manter o tom educado, não uma garantia de conteúdo 100% limpo.
 */
object ProfanityFilter {
    private val words = listOf(
        // PT-BR
        "porra", "caralho", "merda", "puta", "putaria", "fodase", "foder", "viado", "viadinho",
        "bicha", "cuzao", "arrombado", "arrombada", "desgraca", "corno", "cornudo",
        "babaca", "idiota", "imbecil", "retardado", "retardada", "burro", "burra", "vagabundo", "vagabunda",
        "vadia", "piranha", "safada", "safado", "cacete", "pqp", "vsf", "fdp",
        "otario", "otaria", "escroto", "escrota", "cretino", "cretina", "desgraçado", "desgraçada",
        // EN
        "fuck", "shit", "bitch", "asshole", "bastard", "dumbass", "motherfucker",
        // ES
        "mierda", "pendejo", "pendeja", "gilipollas", "cabron",
    )

    /** Troca cada palavra da lista (isolada, sem contar letras vizinhas) por asteriscos do mesmo tamanho. */
    fun censor(text: String): String {
        var out = text
        for (w in words) {
            val re = Regex("(?i)(?<![\\p{L}])" + Regex.escape(w) + "(?![\\p{L}])")
            out = re.replace(out) { m -> "*".repeat(m.value.length) }
        }
        return out
    }
}
