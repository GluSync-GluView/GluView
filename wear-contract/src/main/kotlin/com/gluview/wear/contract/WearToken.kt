package com.gluview.wear.contract

/**
 * Credencial que o celular entrega ao relógio em [WearPaths.TOKEN] (por MessageClient, direto
 * entre os dois — nunca por DataItem, que é sincronizado e guardado), para o relógio buscar a
 * glicemia no GluSync sozinho quando o celular some (Fase 7, plano B).
 *
 * Normalmente é a credencial própria do relógio: uma API Key do GluSync só de leitura (prefixo
 * `glsk_`, 30 dias, renovada pelo celular). Com GluSync antigo, é o token de acesso do app do celular
 * (curto, 1 h). O celular reenvia a cada leitura; com o celular desligado o plano B dura até
 * [expiresAtMs]. Em modo só-local, sem login ou acompanhando outra pessoa (a credencial busca a glicemia da
 * própria conta), o celular manda [CLEARED] e o relógio apaga o que tinha.
 */
data class WearToken(
    val accessToken: String,
    val baseUrl: String,
    val expiresAtMs: Long,
    /** De quem é a glicemia que ela busca ([WearOwner]); null = celular antigo. */
    val owner: String? = null,
) {
    fun isUsable(nowMs: Long): Boolean =
        accessToken.isNotBlank() && baseUrl.isNotBlank() && expiresAtMs - nowMs > MIN_REMAINING_MS

    fun toMap(): Map<String, Any> = buildMap {
        put(K_VERSION, VERSION)
        put(K_TOKEN, accessToken)
        put(K_BASE_URL, baseUrl)
        put(K_EXPIRES, expiresAtMs)
        owner?.let { put(WearOwner.KEY, it) }
    }

    companion object {
        const val VERSION = 1
        /** Abaixo de 1 min restante não vale a pena usar (a chamada pode chegar já vencida). */
        private const val MIN_REMAINING_MS = 60_000L

        const val K_VERSION = "v"
        const val K_TOKEN = "token"
        const val K_BASE_URL = "baseUrl"
        const val K_EXPIRES = "expiresAt"

        /** Mensagem de "apague o token" (logout, modo só-local, nuvem não liberada). */
        val CLEARED = WearToken("", "", 0)

        fun fromMap(map: Map<String, Any?>): WearToken? {
            val v = map[K_VERSION] as? Int ?: return null
            if (v > VERSION) return null
            val token = map[K_TOKEN] as? String ?: return null
            val baseUrl = (map[K_BASE_URL] as? String)?.trimEnd('/') ?: return null
            val expires = (map[K_EXPIRES] as? Number)?.toLong() ?: return null
            if (token.isNotEmpty() && !(baseUrl.startsWith("https://") || baseUrl.startsWith("http://"))) return null
            return WearToken(token, baseUrl, expires, WearOwner.parse(map[WearOwner.KEY]))
        }

        /**
         * Formato binário da mensagem (MessageClient só leva bytes): linhas `chave=valor`, sem
         * dependência de JSON nos dois lados. Valores não contêm quebra de linha (JWT, URL, número).
         */
        fun encode(t: WearToken): ByteArray =
            t.toMap().entries.joinToString("\n") { "${it.key}=${it.value}" }.toByteArray(Charsets.UTF_8)

        fun decode(bytes: ByteArray): WearToken? {
            val pairs = bytes.toString(Charsets.UTF_8).lines()
                .mapNotNull { line -> line.indexOf('=').takeIf { it > 0 }?.let { line.substring(0, it) to line.substring(it + 1) } }
                .toMap()
            return fromMap(mapOf(
                K_VERSION to pairs[K_VERSION]?.toIntOrNull(),
                K_TOKEN to pairs[K_TOKEN],
                K_BASE_URL to pairs[K_BASE_URL],
                K_EXPIRES to pairs[K_EXPIRES]?.toLongOrNull(),
                WearOwner.KEY to pairs[WearOwner.KEY],
            ))
        }
    }
}

/**
 * O servidor não aceitou a credencial do relógio (revogada, conta mexida). Sem este aviso o celular seguia mandando
 * a mesma até ela vencer, e o relógio ficava dias sem a nuvem. Vai só o resumo irreversível da chave, nunca ela.
 */
data class WearTokenRefusal(val fingerprint: String, val atMs: Long) {
    fun toMap(): Map<String, Any> = mapOf(WearToken.K_VERSION to WearToken.VERSION, K_FINGERPRINT to fingerprint, K_AT to atMs)

    companion object {
        const val K_FINGERPRINT = "fingerprint"
        const val K_AT = "at"
        /** Uma credencial nova que também é recusada: só pede outra depois disto (senão criaria chaves sem fim). */
        const val AGAIN_MS = 6L * 60 * 60 * 1000

        fun of(accessToken: String, nowMs: Long) = WearTokenRefusal(fingerprint(accessToken), nowMs)

        fun fromMap(map: Map<String, Any?>): WearTokenRefusal? {
            val print = (map[K_FINGERPRINT] as? String)?.takeIf { it.length in 1..64 } ?: return null
            return WearTokenRefusal(print, (map[K_AT] as? Number)?.toLong() ?: return null)
        }

        fun fingerprint(accessToken: String): String =
            java.security.MessageDigest.getInstance("SHA-256").digest("gluview-key\n$accessToken".toByteArray(Charsets.UTF_8))
                .take(12).joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }
    }
}
