package com.gluview.app.data.local.dao

import androidx.room.*
import com.gluview.app.data.local.entity.DayStats
import com.gluview.app.data.local.entity.GlucoseEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface GlucoseDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertReading(reading: GlucoseEntity)

    /** Insere sem sobrescrever — para backfill BLE onde o dado existente tem precedência. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfNotExists(reading: GlucoseEntity)

    // Isolamento por conta (ver GlucoseEntity.ownerEmail) — toda leitura filtra pela conta
    // logada no momento; a gravação (insertReading/insertIfNotExists) já vem com o ownerEmail
    // certo no próprio GlucoseEntity, não precisa de parâmetro extra aqui.
    @Query("SELECT * FROM glucose_readings WHERE ownerEmail = :owner ORDER BY dateMs DESC LIMIT 1")
    fun observeLatest(owner: String): Flow<GlucoseEntity?>

    @Query("SELECT * FROM glucose_readings WHERE ownerEmail = :owner ORDER BY dateMs DESC LIMIT 1")
    suspend fun getLatest(owner: String): GlucoseEntity?

    /**
     * A mais nova que o gráfico mostra no modo "Precisas a cada 5min" (CONFIRMED_ONLY): sem as
     * provisórias do Sibionics (confirmed = 0, que só repetem o valor anterior). Null = fonte
     * sem esse conceito, sempre aparece. Ver GraphReadingMapper.applyDisplayMode.
     */
    @Query("SELECT * FROM glucose_readings WHERE ownerEmail = :owner AND (confirmed IS NULL OR confirmed != 0) ORDER BY dateMs DESC LIMIT 1")
    fun observeLatestConfirmed(owner: String): Flow<GlucoseEntity?>

    @Query("SELECT * FROM glucose_readings WHERE ownerEmail = :owner AND (confirmed IS NULL OR confirmed != 0) ORDER BY dateMs DESC LIMIT 1")
    suspend fun getLatestConfirmed(owner: String): GlucoseEntity?

    /** A mais nova até [atOrBeforeMs] — ignora linha "no futuro" deixada por relógio adiantado. */
    @Query("SELECT * FROM glucose_readings WHERE ownerEmail = :owner AND dateMs <= :atOrBeforeMs ORDER BY dateMs DESC LIMIT 1")
    suspend fun getLatestAtOrBefore(owner: String, atOrBeforeMs: Long): GlucoseEntity?

    @Query("SELECT * FROM glucose_readings WHERE ownerEmail = :owner AND dateMs >= :fromMs ORDER BY dateMs ASC")
    suspend fun getFrom(owner: String, fromMs: Long): List<GlucoseEntity>

    @Query("SELECT * FROM glucose_readings WHERE ownerEmail = :owner AND dateMs >= :fromMs ORDER BY dateMs ASC")
    fun observeFrom(owner: String, fromMs: Long): Flow<List<GlucoseEntity>>

    @Query("SELECT * FROM glucose_readings WHERE ownerEmail = :owner AND dateMs >= :fromMs AND dateMs < :toMs ORDER BY dateMs ASC")
    suspend fun getBetween(owner: String, fromMs: Long, toMs: Long): List<GlucoseEntity>

    // Retenção local: apaga pela DATA DA MEDIÇÃO (dateMs), não pelo fetchedAt — assim
    // backfill de leituras antigas não estoura a janela local. Hard delete.
    // Global (não filtra por conta) — retenção é preferência de aparelho (AppPreferences.
    // dataRetentionDays), não de conta; não tem relação com o isolamento acima.
    /** Apaga as leituras da conta em [fromMs, toMs) (ferramenta de teste da versão de demonstração). */
    @Query("DELETE FROM glucose_readings WHERE ownerEmail = :owner AND dateMs >= :fromMs AND dateMs < :toMs")
    suspend fun deleteBetween(owner: String, fromMs: Long, toMs: Long)

    @Query("DELETE FROM glucose_readings WHERE dateMs < :cutoffMs")
    suspend fun deleteOlderThan(cutoffMs: Long)

    // Relógio do celular voltou para trás: leituras deste sensor gravadas com a hora adiantada
    // ficaram "no futuro" e prenderiam a leitura atual (observeLatest ordena por dateMs).
    @Query("UPDATE OR IGNORE glucose_readings SET dateMs = dateMs + :shiftMs WHERE sensorMac = :mac AND dateMs > :afterMs")
    suspend fun shiftSensorReadingsAfter(mac: String, afterMs: Long, shiftMs: Long): Int

    @Query("DELETE FROM glucose_readings WHERE sensorMac = :mac AND dateMs > :afterMs")
    suspend fun deleteSensorReadingsAfter(mac: String, afterMs: Long): Int

    // Sibionics: a hora de cada leitura é "início do sensor + minuto do sensor". Uma leitura cujo
    // início implícito fica DEPOIS do início verdadeiro foi datada errado (um sensor anterior no mesmo
    // endereço sempre começou antes). [exactStartMs] pega também as gravadas com o início anterior.
    @Query("SELECT * FROM glucose_readings WHERE sensorMac = :mac AND sensorAgeMin IS NOT NULL AND (dateMs - sensorAgeMin * 60000 > :latestStartMs OR dateMs - sensorAgeMin * 60000 = :exactStartMs)")
    suspend fun sensorReadingsStartedAfter(mac: String, latestStartMs: Long, exactStartMs: Long): List<GlucoseEntity>

    @Query("DELETE FROM glucose_readings WHERE sensorMac = :mac AND sensorAgeMin IS NOT NULL AND (dateMs - sensorAgeMin * 60000 > :latestStartMs OR dateMs - sensorAgeMin * 60000 = :exactStartMs)")
    suspend fun deleteSensorReadingsStartedAfter(mac: String, latestStartMs: Long, exactStartMs: Long): Int

    /** Leva as leituras mal datadas de [mac] para a hora certa; a que já existir na hora certa vence. */
    @Transaction
    suspend fun realignSensorReadings(mac: String, startMs: Long, toleranceMs: Long, exactStartMs: Long): Int {
        val rows = sensorReadingsStartedAfter(mac, startMs + toleranceMs, exactStartMs)
        if (rows.isEmpty()) return 0
        deleteSensorReadingsStartedAfter(mac, startMs + toleranceMs, exactStartMs)
        rows.forEach { insertIfNotExists(it.copy(dateMs = startMs + it.sensorAgeMin!! * 60_000L)) }
        return rows.size
    }

    @Query("SELECT sensorAgeMin FROM glucose_readings WHERE sensorMac = :mac AND sensorAgeMin IS NOT NULL AND dateMs BETWEEN :fromMs AND :toMs")
    suspend fun sensorMinutesBetween(mac: String, fromMs: Long, toMs: Long): List<Int>

    // S27 — estatísticas do dia (min, max, avg, contagem) desde :startMs
    @Query("SELECT MIN(sgvMgDl) AS min_sgv, MAX(sgvMgDl) AS max_sgv, AVG(sgvMgDl) AS avg_sgv, COUNT(*) AS count FROM glucose_readings WHERE ownerEmail = :owner AND dateMs >= :startMs")
    fun observeDayStats(owner: String, startMs: Long): Flow<DayStats>

    // Migration 12→13: linhas gravadas antes do isolamento por conta nascem com ownerEmail="".
    // A 1ª conta que logar depois da atualização reclama esse histórico legado — idempotente,
    // não sobra nenhuma linha "" pra reclamar de novo depois da 1ª vez.
    @Query("UPDATE glucose_readings SET ownerEmail = :owner WHERE ownerEmail = ''")
    suspend fun claimUnownedRows(owner: String)
}
