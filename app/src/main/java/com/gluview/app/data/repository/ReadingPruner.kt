package com.gluview.app.data.repository

import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.local.dao.GlucoseDao
import com.gluview.app.data.local.entity.GlucoseEntity
import com.gluview.app.data.local.entity.unreliable
import com.gluview.app.data.remote.GluSyncApi
import com.gluview.app.data.remote.ServerClock
import com.gluview.app.data.sibionics.EcoGlucoseEngine
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.util.TreeMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Libera espaço no aparelho sem perder histórico: uma leitura só sai daqui depois que o GluSync responde que
 * tem a mesma, com a mesma hora. A que faltar lá é enviada e fica para uma próxima rodada. Sem a nuvem
 * liberada, este aparelho é a única cópia e nada sai.
 */
internal class ReadingPruner(
    private val dao: GlucoseDao,
    private val api: GluSyncApi,
    private val preferences: AppPreferences,
    private val send: suspend (List<GlucoseEntity>) -> Boolean
) {
    enum class Status { NO_CLOUD, NOTHING_OLD, NO_ANSWER, CLOCK_OFF, DONE }

    /** [removed] apagadas aqui (já estavam no GluSync); [sent] enviadas agora; [kept] antigas que continuam aqui. */
    data class Outcome(val status: Status, val removed: Int = 0, val sent: Int = 0, val kept: Int = 0)

    private class CloudCopy(val readings: TreeMap<Long, Double>, val coveredToMs: Long)

    suspend fun prune(cutoffMs: Long, nowMs: Long): Outcome {
        if (!cloudOn()) return Outcome(Status.NO_CLOUD)
        val owner = preferences.userEmail.first()
        val old = dao.getOldest(owner, cutoffMs, MAX_ROWS)
        if (old.isEmpty()) return Outcome(Status.NOTHING_OLD)

        val cloud = when (val answer = fetch(old.first().dateMs - NEAR_MS, old.last().dateMs + NEAR_MS, nowMs)) {
            is Answer.Copy -> answer.copy
            Answer.ClockOff -> return Outcome(Status.CLOCK_OFF, kept = old.size)
            Answer.None -> return Outcome(Status.NO_ANSWER, kept = old.size)
        }
        // Trocou de conta (ou perdeu a liberação) durante a consulta: a resposta não vale para estas linhas.
        if (!cloudOn() || preferences.userEmail.first() != owner) return Outcome(Status.NO_CLOUD, kept = old.size)

        val seen = old.filter { it.dateMs <= cloud.coveredToMs }
        val (safe, missing) = seen.partition { cloud.readings.isNotEmpty() && isSafeThere(it, cloud.readings) }
        safe.map { it.dateMs }.chunked(DELETE_CHUNK).forEach { dao.deleteReadings(owner, it) }

        var sent = 0
        for (lot in missing.filter(::isOwnMeasurement).chunked(SEND_CHUNK)) {
            if (!send(lot)) break
            sent += lot.size
        }
        return Outcome(Status.DONE, removed = safe.size, sent = sent, kept = old.size - safe.size)
    }

    private suspend fun cloudOn(): Boolean =
        preferences.hasAccount.first() && !preferences.localOnlyMode.first() && preferences.cloudUploadAllowed.first() &&
            preferences.userEmail.first().isNotBlank()

    private fun isSafeThere(row: GlucoseEntity, cloud: TreeMap<Long, Double>): Boolean {
        if (cloud.containsKey(row.dateMs)) return true
        val near = cloud.subMap(row.dateMs - NEAR_MS, true, row.dateMs + NEAR_MS, true)
        return when {
            near.isEmpty() -> false
            // Repetição da leitura anterior (Sibionics), aviso de leitura velha e valor não confiável não sobem.
            row.confirmed == false || row.isStale || row.sgvMgDl <= 0 || row.unreliable -> true
            // Cópia do que veio de lá, gravada com a hora aproximada da consulta.
            EcoGlucoseEngine.cameFromCloud(row.sensorMac) -> near.values.any { abs(it - row.sgvMgDl) < 0.5 }
            else -> false
        }
    }

    /** Medida por um sensor neste celular; o resto pode ser cópia da nuvem, e reenviar cópia inventaria medição. */
    private fun isOwnMeasurement(row: GlucoseEntity): Boolean =
        !EcoGlucoseEngine.cameFromCloud(row.sensorMac) && row.confirmed != false && !row.isStale && row.sgvMgDl > 0 && !row.unreliable

    private sealed interface Answer {
        class Copy(val copy: CloudCopy) : Answer
        data object None : Answer
        data object ClockOff : Answer
    }

    /** O que o GluSync tem no período. [Answer.None]: falhou ou veio sem conteúdo, que não quer dizer "não tem". */
    private suspend fun fetch(fromMs: Long, toMs: Long, nowMs: Long): Answer {
        val have = TreeMap<Long, Double>()
        var page = 1
        while (true) {
            val resp = runCatching {
                api.getRangeResponse(from = iso(fromMs), to = iso(toMs + 999), page = page, pageSize = PAGE_SIZE)
            }.getOrNull() ?: return Answer.None
            if (!resp.isSuccessful) return Answer.None
            if (!ServerClock.agrees(resp.headers(), nowMs)) return Answer.ClockOff
            val body = resp.body() ?: return Answer.None
            @Suppress("USELESS_ELVIS") // o Gson põe null aqui se o servidor mandar "data": null
            val data = body.data ?: return Answer.None
            data.forEach { have[it.date] = it.sgv }
            if (data.isEmpty() || page >= body.totalPages) return Answer.Copy(CloudCopy(have, Long.MAX_VALUE))
            // Só vale até onde a lista chegou; o resto fica para a próxima rodada.
            if (page == MAX_PAGES) return Answer.Copy(CloudCopy(have, have.lastKey() - NEAR_MS))
            page++
        }
    }

    private fun iso(ms: Long): String = Instant.ofEpochSecond(ms / 1000).toString()

    companion object {
        /** Uns 7 dias de leituras de 1 em 1 minuto por rodada diária. */
        const val MAX_ROWS = 10_000
        private const val PAGE_SIZE = 2000
        private const val MAX_PAGES = 20
        private const val DELETE_CHUNK = 500
        private const val SEND_CHUNK = 500
        private val NEAR_MS = TimeUnit.MINUTES.toMillis(15)
    }
}
