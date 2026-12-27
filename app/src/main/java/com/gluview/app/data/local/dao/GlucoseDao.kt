package com.gluview.app.data.local.dao

import androidx.room.*
import com.gluview.app.data.local.entity.DayStats
import com.gluview.app.data.local.entity.GlucoseEntity
import kotlinx.coroutines.flow.Flow

data class SensorSource(val mac: String, val source: String)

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
    /**
     * A leitura atual: a mais nova até [atOrBeforeMs] (uma linha "no futuro", de relógio adiantado, prenderia o lugar)
     * cuja qualidade permite ser a glicemia de agora (os códigos de ReadingQuality com canBeCurrent = false ficam fora).
     * [confirmedOnly]: sem as provisórias do Sibionics (confirmed = 0, que só repetem o valor anterior), que o gráfico
     * também não mostra. Null em `confirmed` = fonte sem esse conceito, sempre aparece.
     */
    @Query("SELECT * FROM glucose_readings WHERE ownerEmail = :owner AND dateMs <= :atOrBeforeMs AND quality NOT IN (1, 2) AND (:confirmedOnly = 0 OR confirmed IS NULL OR confirmed != 0) ORDER BY dateMs DESC LIMIT 1")
    fun observeCurrent(owner: String, atOrBeforeMs: Long, confirmedOnly: Boolean): Flow<GlucoseEntity?>

    @Query("SELECT * FROM glucose_readings WHERE ownerEmail = :owner AND dateMs <= :atOrBeforeMs AND quality NOT IN (1, 2) AND (:confirmedOnly = 0 OR confirmed IS NULL OR confirmed != 0) ORDER BY dateMs DESC LIMIT 1")
    suspend fun getCurrent(owner: String, atOrBeforeMs: Long, confirmedOnly: Boolean): GlucoseEntity?

    /** Hora da medição mais nova até [atOrBeforeMs], mesmo a provisória: diz se o sensor segue medindo. */
    @Query("SELECT MAX(dateMs) FROM glucose_readings WHERE ownerEmail = :owner AND dateMs <= :atOrBeforeMs AND quality != 2")
    fun observeNewestMs(owner: String, atOrBeforeMs: Long): Flow<Long?>

    /** A mais nova até [atOrBeforeMs] — ignora linha "no futuro" deixada por relógio adiantado. */
    @Query("SELECT * FROM glucose_readings WHERE ownerEmail = :owner AND dateMs <= :atOrBeforeMs ORDER BY dateMs DESC LIMIT 1")
    suspend fun getLatestAtOrBefore(owner: String, atOrBeforeMs: Long): GlucoseEntity?

    @Query("SELECT * FROM glucose_readings WHERE ownerEmail = :owner AND dateMs >= :fromMs ORDER BY dateMs ASC")
    suspend fun getFrom(owner: String, fromMs: Long): List<GlucoseEntity>

    @Query("SELECT * FROM glucose_readings WHERE ownerEmail = :owner AND dateMs >= :fromMs ORDER BY dateMs ASC")
    fun observeFrom(owner: String, fromMs: Long): Flow<List<GlucoseEntity>>

    @Query("SELECT * FROM glucose_readings WHERE ownerEmail = :owner AND dateMs >= :fromMs AND dateMs < :toMs ORDER BY dateMs ASC")
    suspend fun getBetween(owner: String, fromMs: Long, toMs: Long): List<GlucoseEntity>

    /** Apaga as leituras da conta em [fromMs, toMs) (ferramenta de teste da versão de demonstração). */
    @Query("DELETE FROM glucose_readings WHERE ownerEmail = :owner AND dateMs >= :fromMs AND dateMs < :toMs")
    suspend fun deleteBetween(owner: String, fromMs: Long, toMs: Long)

    @Query("SELECT * FROM glucose_readings WHERE ownerEmail = :owner AND dateMs >= :fromMs ORDER BY dateMs ASC LIMIT :limit")
    suspend fun getPage(owner: String, fromMs: Long, limit: Int): List<GlucoseEntity>

    // Retenção local (ReadingPruner): conta pela DATA DA MEDIÇÃO (dateMs), não pelo fetchedAt — assim
    // backfill de leituras antigas não estoura a janela local. Só da conta de agora: é a única que dá
    // para conferir na nuvem antes de apagar.
    @Query("SELECT * FROM glucose_readings WHERE ownerEmail = :owner AND dateMs < :cutoffMs ORDER BY dateMs ASC LIMIT :limit")
    suspend fun getOldest(owner: String, cutoffMs: Long, limit: Int): List<GlucoseEntity>

    /** De que fonte é cada sensor que este celular já usou, do mais antigo para o mais novo. */
    @Query("SELECT mac, source FROM sensor_history ORDER BY startedAt ASC")
    suspend fun sensorSources(): List<SensorSource>

    @Query("DELETE FROM glucose_readings WHERE ownerEmail = :owner AND dateMs IN (:dates)")
    suspend fun deleteReadings(owner: String, dates: List<Long>)

    // Relógio do celular voltou para trás: leituras deste sensor gravadas com a hora adiantada
    // ficaram "no futuro" e prenderiam a leitura atual (observeLatest ordena por dateMs).
    @Query("UPDATE OR IGNORE glucose_readings SET dateMs = dateMs + :shiftMs WHERE sensorMac = :mac AND dateMs > :afterMs")
    suspend fun shiftSensorReadingsAfter(mac: String, afterMs: Long, shiftMs: Long): Int

    @Query("DELETE FROM glucose_readings WHERE sensorMac = :mac AND dateMs > :afterMs")
    suspend fun deleteSensorReadingsAfter(mac: String, afterMs: Long): Int

    // Sibionics: a hora de cada leitura é "início do sensor + minuto do sensor". As deste período ([session]) com outro
    // início foram datadas errado, para qualquer lado. Nas de antes da coluna do período só dá para afirmar isso das que
    // começariam DEPOIS do início verdadeiro (um sensor anterior no mesmo endereço sempre começou antes) e das gravadas
    // com o início anterior ([exactStartMs]). As de outro período conhecido são de outro sensor e nunca mudam de hora.
    @Query("SELECT * FROM glucose_readings WHERE sensorMac = :mac AND sensorAgeMin IS NOT NULL AND ((sensorSession = :session AND ABS(dateMs - sensorAgeMin * 60000 - :startMs) > :toleranceMs) OR (sensorSession IS NULL AND (dateMs - sensorAgeMin * 60000 > :startMs + :toleranceMs OR dateMs - sensorAgeMin * 60000 = :exactStartMs)))")
    suspend fun misdatedSensorReadings(mac: String, session: Long?, startMs: Long, toleranceMs: Long, exactStartMs: Long): List<GlucoseEntity>

    @Query("DELETE FROM glucose_readings WHERE sensorMac = :mac AND sensorAgeMin IS NOT NULL AND ((sensorSession = :session AND ABS(dateMs - sensorAgeMin * 60000 - :startMs) > :toleranceMs) OR (sensorSession IS NULL AND (dateMs - sensorAgeMin * 60000 > :startMs + :toleranceMs OR dateMs - sensorAgeMin * 60000 = :exactStartMs)))")
    suspend fun deleteMisdatedSensorReadings(mac: String, session: Long?, startMs: Long, toleranceMs: Long, exactStartMs: Long): Int

    /** Leva as leituras mal datadas de [mac] para a hora certa; a que já existir na hora certa vence. */
    @Transaction
    suspend fun realignSensorReadings(mac: String, session: Long?, startMs: Long, toleranceMs: Long, exactStartMs: Long): Int {
        val rows = misdatedSensorReadings(mac, session, startMs, toleranceMs, exactStartMs)
        if (rows.isEmpty()) return 0
        deleteMisdatedSensorReadings(mac, session, startMs, toleranceMs, exactStartMs)
        rows.forEach { insertIfNotExists(it.copy(dateMs = startMs + it.sensorAgeMin!! * 60_000L)) }
        return rows.size
    }

    @Query("SELECT sensorAgeMin FROM glucose_readings WHERE sensorMac = :mac AND sensorAgeMin IS NOT NULL AND dateMs BETWEEN :fromMs AND :toMs")
    suspend fun sensorMinutesBetween(mac: String, fromMs: Long, toMs: Long): List<Int>

    @Query("SELECT dateMs FROM glucose_readings WHERE sensorMac = :mac AND dateMs BETWEEN :fromMs AND :toMs")
    suspend fun sensorTimesBetween(mac: String, fromMs: Long, toMs: Long): List<Long>

    // S27 — estatísticas do dia (min, max, avg, contagem) desde :startMs
    @Query("SELECT MIN(sgvMgDl) AS min_sgv, MAX(sgvMgDl) AS max_sgv, AVG(sgvMgDl) AS avg_sgv, COUNT(*) AS count FROM glucose_readings WHERE ownerEmail = :owner AND dateMs >= :startMs")
    fun observeDayStats(owner: String, startMs: Long): Flow<DayStats>

    // Migration 12→13: linhas gravadas antes do isolamento por conta nascem com ownerEmail="".
    // A 1ª conta que logar depois da atualização reclama esse histórico legado — idempotente,
    // não sobra nenhuma linha "" pra reclamar de novo depois da 1ª vez.
    @Query("UPDATE glucose_readings SET ownerEmail = :owner WHERE ownerEmail = ''")
    suspend fun claimUnownedRows(owner: String)
}
