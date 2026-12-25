package com.gluview.app.data.remote

import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.repository.GlucoseRepository
import com.gluview.app.data.sibionics.EcoGlucoseEngine
import com.gluview.app.data.sibionics.GlucoseDisplayMode
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.util.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Backfill único do histórico local ao logar numa conta nova — migração de banco (troca de provedor,
 * 2026-07-23): a nuvem nasce vazia, mas o Room local ainda tem o histórico do sensor (retenção
 * local de até 100 dias). Sobe tudo de uma vez, em lotes, via
 * [GlucoseRepository.sendReadingsToCloud] — mesmo caminho REST (`/glucose/entries`, upsert
 * idempotente) já usado e testado pelo [com.gluview.app.service.GapBackfillWorker]. Diferente
 * dele (que só cobre 15 dias — vida útil do sensor — rodando à noite por diff contra a nuvem),
 * este cobre TODO o histórico local retido, uma única vez por conta: no login ou, se a nuvem ainda
 * não estava liberada, quando ela for ([com.gluview.app.data.repository.CloudAccessRepository]).
 *
 * Só sobe o que chegou por uma fonte deste celular. O que o modo nuvem guardou é cópia do GluSync, em versões
 * antigas com a hora da consulta no lugar da hora da medição.
 */
@Singleton
class HistoryBackfillService @Inject constructor(
    private val preferences: AppPreferences,
    private val glucoseRepository: GlucoseRepository,
    private val appLogger: AppLogger
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    /** Fire-and-forget: nunca bloqueia nem derruba quem chama (ex.: o fluxo de login). */
    fun backfillIfNeeded(email: String) {
        scope.launch {
            runCatching { mutex.withLock { doBackfill(email) } }
                .onFailure { e ->
                    appLogger.error(TAG, "Erro inesperado no backfill", mapOf("erro" to (e.message ?: "desconhecido")))
                }
        }
    }

    private suspend fun doBackfill(email: String) {
        if (preferences.localOnlyMode.first() || preferences.isFollowerOnly.first()) return
        if (email.isBlank() || preferences.userEmail.first() != email) return
        // Ainda não liberada: não é falha nem está feito. Volta quando a liberação chegar.
        if (!preferences.cloudUploadAllowed.first()) return
        // No modo nuvem não há o que mandar, e também não está feito: quem passar a usar um sensor ainda envia.
        if (!DataSourceType.fromId(preferences.dataSource.first()).isLocalSensor) return
        if (email in preferences.historyBackfillDoneEmails.first()) return

        val onlyConfirmed = GlucoseDisplayMode.fromId(preferences.glucoseDisplayMode.first()) == GlucoseDisplayMode.CONFIRMED_ONLY
        val readings = glucoseRepository.getRecentReadings(0L)
            .filter { !EcoGlucoseEngine.cameFromCloud(it.sensorMac) && !it.isStale && it.sgvMgDl > 0 && !(onlyConfirmed && it.confirmed == false) }
            .sortedBy { it.dateMs }
        if (readings.isEmpty()) {
            preferences.markHistoryBackfillDone(email)
            return
        }

        for (chunk in readings.chunked(BATCH_SIZE)) {
            if (preferences.userEmail.first() != email) return // trocou de conta no meio
            val ok = glucoseRepository.sendReadingsToCloud(chunk)
            if (!ok) {
                appLogger.error(TAG, "Falha ao enviar lote — tentando de novo na próxima consulta da liberação", mapOf("qtd" to chunk.size))
                return
            }
        }
        preferences.markHistoryBackfillDone(email)
        appLogger.usage(TAG, "Histórico local enviado ao GluSync", mapOf("qtd" to readings.size))
    }

    private companion object {
        const val TAG = "BACKFILL"
        const val BATCH_SIZE = 4000 // margem sob o cap de 5000/requisição do servidor (MaxBatchSize)
    }
}
