package com.gluview.wear.contract

import java.security.MessageDigest

/**
 * De quem são os dados que estão no relógio. Leitura, credencial e resumo do dia levam esta marca; quando ela
 * muda (outra conta entrou, a conta saiu, o cuidador passou a acompanhar outra pessoa), o relógio apaga o que
 * era de antes. Sem isso ele seguia buscando na nuvem a glicemia da conta anterior até a credencial vencer.
 *
 * É só um resumo irreversível: o e-mail e o identificador do paciente não vão para o relógio.
 */
object WearOwner {
    /** Chave no DataMap de [WearPaths.ACCOUNT], da leitura, do resumo do dia e do token. */
    const val KEY = "owner"

    /** Ninguém entrou na conta. */
    const val NOBODY = "none"

    /** Conta do modo só-local (sem e-mail). */
    const val LOCAL = "local"

    private const val MAX = 64

    /** [followedId] = a pessoa acompanhada, no modo seguidor. */
    fun tag(account: String, followedId: String? = null): String {
        val who = account.trim().lowercase(java.util.Locale.ROOT).ifEmpty { return NOBODY }
        val bytes = MessageDigest.getInstance("SHA-256").digest("gluview\n$who\n${followedId.orEmpty()}".toByteArray(Charsets.UTF_8))
        return bytes.take(12).joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }
    }

    /** Sem marca de um dos lados (celular ou relógio com versão antiga), nada muda. */
    fun accepts(current: String?, incoming: String?): Boolean =
        current == null || incoming == null || current == incoming

    fun parse(value: Any?): String? = (value as? String)?.takeIf { it.isNotBlank() && it.length <= MAX }
}
