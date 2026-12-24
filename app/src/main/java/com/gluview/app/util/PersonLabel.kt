package com.gluview.app.util

import com.gluview.app.domain.model.GlucoseReading

/**
 * De quem é esta glicemia, no tamanho que cabe na superfície; null quando é a do próprio usuário. Quem
 * mostra a leitura fora do app (notificação, widget, pulseira) põe isto junto do número: um cuidador pode
 * acompanhar mais de uma pessoa.
 */
fun GlucoseReading.personLabel(max: Int = 20): String? = patientName?.trim()?.ifEmpty { null }?.let {
    if (it.length <= max) it else it.take(max - 1).trimEnd() + "…"
}
