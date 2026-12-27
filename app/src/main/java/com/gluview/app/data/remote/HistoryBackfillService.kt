package com.gluview.app.data.remote

import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.repository.CloudUpload
import com.gluview.app.data.repository.GlucoseRepository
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
 * Backfill do histórico local ao logar numa conta nova — migração de banco (troca de provedor,
 * 2026-07-23): a nuvem nasce vazia, mas o Room local ainda tem o histórico do sensor (retenção
 * local de até 100 dias). Sobe tudo, um pedaço de cada vez, via
 * [GlucoseRepository.sendReadingsToCloud] — mesmo caminho REST (`/glucose/entries`, upsert
 * idempotente) já usado e testado pelo [com.gluview.app.service.GapBackfillWorker]. Diferente
 * dele (que só cobre 15 dias — vida útil do sensor — rodando à noite por diff contra a nuvem),
 * este cobre TODO o histórico local retido, uma vez por conta: no login ou, se a nuvem ainda
 * não estava liberada, quando ela for ([com.gluview.app.data.repository.CloudAccessRepository]). Se
 * a liberação for suspensa e voltar, sobe o que foi medido nesse meio tempo.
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
        val stoppedAt = preferences.cloudStoppedAtMs.first()
        val (whose, until) = preferences.historyBackfillProgress.first()
        var from = when {
            whose == email -> until // parou no meio
            email !in preferences.historyBackfillDoneEmails.first() -> 0L
            stoppedAt > 0L -> stoppedAt - MARGIN_MS
            else -> return
        }

        var sent = 0
        while (true) {
            if (preferences.userEmail.first() != email) return // trocou de conta no meio
            val page = glucoseRepository.getReadingsPage(from, CloudUpload.BATCH)
            if (page.isEmpty()) break
            val readings = glucoseRepository.uploadable(page)
            if (!glucoseRepository.sendReadingsToCloud(readings)) {
                appLogger.error(TAG, "Falha ao enviar o histórico — continua daqui na próxima consulta da liberação",
                    mapOf("desde" to from, "qtd" to readings.size))
                return
            }
            sent += readings.size
            from = page.last().dateMs + 1
            preferences.saveHistoryBackfillProgress(email, from)
        }
        preferences.markHistoryBackfillDone(email)
        appLogger.usage(TAG, "Histórico local enviado ao GluSync", mapOf("qtd" to sent))
    }

    private companion object {
        const val TAG = "BACKFILL"
        /** A fila ao vivo cobre as últimas 24 h, mas só a partir de onde parou. */
        const val MARGIN_MS = 24 * 3_600_000L
    }
}
