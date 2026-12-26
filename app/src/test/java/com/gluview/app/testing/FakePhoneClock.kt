package com.gluview.app.testing

import android.os.Looper
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/** A hora do celular nos testes, para passar onde o código recebe `clock: () -> Long`. */
internal class FakePhoneClock(start: Long = System.currentTimeMillis()) : () -> Long {
    var now = start
        private set

    override fun invoke(): Long = now

    /** O tempo passa: a hora anda e os prazos marcados na thread principal vencem. */
    fun pass(ms: Long) { now += ms; shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)) }

    /** Alguém muda a hora do celular: ela salta (para trás também) sem que tempo nenhum tenha passado. */
    fun jump(ms: Long) { now += ms }
}
