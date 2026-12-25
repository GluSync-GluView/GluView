package com.gluview.app.service

import com.gluview.app.domain.model.GlucoseReading
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * Os três destinos de cada leitura do sensor: alarme, tela e nuvem. Um não espera o outro: antes era uma
 * fila só, e um envio lento à nuvem (até minutos, com a rede ruim) segurava o alarme da leitura seguinte.
 * Falha em um destino não para os outros nem as próximas leituras.
 */
internal fun CoroutineScope.launchReadingRoutes(
    readings: Flow<GlucoseReading>,
    alarm: suspend (GlucoseReading) -> Unit,
    show: suspend (GlucoseReading) -> Unit,
    upload: suspend (GlucoseReading) -> Unit,
    onError: (route: String, error: Exception) -> Unit
): Job = launch {
    fun route(name: String, block: suspend (GlucoseReading) -> Unit) = launch {
        readings.collect { reading ->
            try { block(reading) } catch (e: CancellationException) { throw e } catch (e: Exception) { onError(name, e) }
        }
    }
    route("alarme", alarm)
    route("tela", show)
    route("nuvem", upload)
}
