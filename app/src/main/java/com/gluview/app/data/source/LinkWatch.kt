package com.gluview.app.data.source

import android.os.SystemClock

/**
 * Prazo de silêncio de uma conexão de sensor: sem pacote por [limitMs] ela está morta, mesmo que o Android a mostre
 * aberta. Conta no relógio que anda com o celular dormindo; quem confere é o [GlucoseSource.checkLink].
 *
 * [firstMs]: prazo até o primeiro pacote depois de a glicemia ligar.
 */
class LinkWatch(
    private val limitMs: Long,
    private val firstMs: Long = limitMs,
    private val clock: () -> Long = SystemClock::elapsedRealtime
) {
    @Volatile private var dueMs = NONE

    /** A glicemia ligou nesta conexão. */
    fun opened() { dueMs = clock() + firstMs }
    fun packet() { dueMs = clock() + limitMs }
    fun closed() { dueMs = NONE }

    /** O prazo venceu? Responde true uma vez por silêncio: quem pergunta derruba a conexão. */
    fun expired(): Boolean = (clock() >= dueMs).also { if (it) dueMs = NONE }

    private companion object { const val NONE = Long.MAX_VALUE }
}
