package com.gluview.app.data.repository

import com.gluview.app.BuildConfig
import com.gluview.app.alert.FastDrop
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.local.dao.GlucoseDao
import com.gluview.app.data.local.entity.DayStats
import com.gluview.app.data.local.entity.GlucoseEntity
import com.gluview.app.data.remote.GluSyncApi
import com.gluview.app.data.remote.dto.GlucoseEntryDto
import com.gluview.app.data.sibionics.EcoGlucoseEngine
import com.gluview.app.domain.model.ReadingQuality
import com.gluview.app.data.sibionics.GlucoseDisplayMode
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.util.FUTURE_TOLERANCE_MS
import com.gluview.app.util.isFromFuture
import com.gluview.app.util.recentInstantOf
import com.gluview.app.domain.model.GlucoseReading
import com.gluview.app.domain.model.GlucoseThresholds
import com.gluview.app.domain.model.SensorRangeMark
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class GlucoseRepository @Inject constructor(
    private val api: GluSyncApi,
    private val dao: GlucoseDao,
    private val preferences: AppPreferences,
    // Plano 17: o diário segue a mesma regra de conta dona (claimUnownedReadings reclama os dois).
    private val eventLogDao: com.gluview.app.data.local.dao.EventLogDao,
    // Plano 21, F3.1: calibração com glicemia capilar, aplicada aqui (ponto único dos sensores locais).
    private val calibration: com.gluview.app.therapy.CalibrationManager
) {
    // StateFlow compartilhado entre Service e ViewModels
    private val _currentReading = MutableStateFlow<GlucoseReading?>(null)
    val currentReading: StateFlow<GlucoseReading?> = _currentReading.asStateFlow()

    /** O banco recusou a última gravação (celular sem espaço, disco com erro): a tela e os alarmes seguem, o histórico não. */
    private val _storageFailing = MutableStateFlow(false)
    val storageFailing: StateFlow<Boolean> = _storageFailing.asStateFlow()

    // Isolamento por conta (achado 2026-09-26): tudo que lê do Room reage à conta atualmente
    // logada (AppPreferences.userEmail) via flatMapLatest — troca de conta re-consulta sozinho,
    // sem listener manual. Gravação tagueia ownerEmail na hora de montar o GlucoseEntity (ver
    // fetchAndStore/storeExternalReading/backfillIfNeeded abaixo).

    /** "Precisas a cada 5min" e "Todas, com as confirmadas marcadas": a leitura atual é a última confirmada (Sibionics). */
    private val confirmedOnly: Flow<Boolean> = preferences.glucoseDisplayMode
        .map { GlucoseDisplayMode.fromId(it) != GlucoseDisplayMode.ALL }.distinctUntilChanged()

    /** Anda com o relógio: uma leitura no futuro só entra quando a hora dela chega. */
    private val upToNow: Flow<Long> = flow { while (true) { emit(System.currentTimeMillis() + FUTURE_TOLERANCE_MS); delay(60_000L) } }

    /**
     * A leitura atual segundo o banco: a mesma regra em todo lugar (ver [getLatestOnce]). Zona recalculada com os
     * limites ATUAIS (mudar um limite em Alertas reclassifica na hora).
     */
    val latestFromDb: Flow<GlucoseReading?> =
        combine(combine(preferences.userEmail, upToNow, confirmedOnly) { owner, until, only -> Triple(owner, until, only) }
            .flatMapLatest { (owner, until, only) -> dao.observeCurrent(owner, until, only) }.distinctUntilChanged(),
            preferences.glucoseThresholds) { e, t -> e?.toDomain(t) }

    /** Hora da medição mais nova recebida, mesmo a que não vira a atual (0 = nenhuma): se o sensor segue mandando. */
    val newestMeasurementMs: Flow<Long> =
        combine(preferences.userEmail, upToNow) { owner, until -> owner to until }
            .flatMapLatest { (owner, until) -> dao.observeNewestMs(owner, until) }.map { it ?: 0L }.distinctUntilChanged()

    // S27 — estatísticas do dia para o HomeScreen
    fun observeDayStats(startMs: Long): Flow<DayStats> =
        preferences.userEmail.flatMapLatest { owner -> dao.observeDayStats(owner, startMs) }

    /** Estatísticas das últimas 24 h; a janela anda com o relógio mesmo com a tela aberta há dias. */
    fun observeLast24hStats(everyMs: Long = 5 * 60_000L, clock: () -> Long = System::currentTimeMillis): Flow<DayStats> =
        flow { while (true) { emit(clock()); delay(everyMs) } }
            .flatMapLatest { observeDayStats(it - TimeUnit.HOURS.toMillis(24)) }
            .distinctUntilChanged()

    fun observeRecentReadings(fromMs: Long): Flow<List<GlucoseEntity>> =
        preferences.userEmail.flatMapLatest { owner -> dao.observeFrom(owner, fromMs) }

    suspend fun getRecentReadings(fromMs: Long): List<GlucoseEntity> =
        dao.getFrom(preferences.userEmail.first(), fromMs)

    /**
     * A leitura atual, para quem mostra ou confere a glicemia de agora: a da memória ou, num processo novo, a do
     * banco. A da memória datada no futuro (o relógio do celular voltou) não conta.
     */
    suspend fun latest(): GlucoseReading? = currentReading.value?.takeUnless { it.isFromFuture() } ?: getLatestOnce()

    /**
     * A leitura mais nova guardada no aparelho, ou null se não há nenhuma (consulta única; L5). Ignora a datada no
     * futuro, a de antes de o sensor estabilizar e, conforme o modo de exibição, a provisória. No modo
     * seguidor é a do paciente acompanhado: o banco só tem leituras do próprio usuário, que podem ter
     * sobrado de quando ele usava um sensor e não podem aparecer no lugar das de quem ele segue.
     */
    suspend fun getLatestOnce(): GlucoseReading? =
        if (preferences.isFollowerOnly.first()) followedLatest()
        else dao.getCurrent(preferences.userEmail.first(), System.currentTimeMillis() + FUTURE_TOLERANCE_MS, confirmedOnly.first())
            ?.toDomain(preferences.glucoseThresholds.first())

    private suspend fun followedLatest(): GlucoseReading? {
        val patient = preferences.activeFollowedPatient.first() ?: return null
        return preferences.followedLastReading.first()?.takeIf { it.patientId == patient.id }?.toReading(patient.name)
    }

    /** Leituras locais em [fromMs, toMs) (Histórico › Gráfico, L17). */
    suspend fun getReadingsBetween(fromMs: Long, toMs: Long): List<GlucoseEntity> =
        dao.getBetween(preferences.userEmail.first(), fromMs, toMs)

    /** Zera o estado em memória na troca de conta (login/logout) — sem isso a Home continuaria
     *  mostrando a última leitura da conta anterior até a 1ª leitura nova sobrescrever. */
    fun clearCurrentReadingCache() {
        _currentReading.value = null
        followedReadings.clear()
    }

    /** A leitura atual deixou de valer (o seguidor trocou de paciente): ninguém mostra a do anterior. */
    fun clearCurrentReading() { _currentReading.value = null }

    /** Reclama o histórico local gravado antes do isolamento por conta existir (migration
     *  12→13) para a conta que acabou de logar. Idempotente — chamar em todo login é seguro. */
    suspend fun claimUnownedReadings(owner: String) {
        if (owner.isNotBlank()) {
            dao.claimUnownedRows(owner)
            eventLogDao.claimUnownedRows(owner)
        }
    }

    // ── Modo Seguidor ─────────────────────────────────────────────────────────
    // As leituras do paciente acompanhado NÃO vão pro Room local (que é só do sensor próprio)
    // — ficam em memória, usadas pela notificação persistente e pelo Mi Band pra desenhar o
    // mini-gráfico sem precisar misturar dado de terceiro no banco local. Uma lista por paciente:
    // com mais de uma pessoa acompanhada, a curva de uma nunca recebe pontos da outra.
    private val followedReadings = java.util.concurrent.ConcurrentHashMap<String, List<GlucoseEntity>>()

    /** Junta o histórico vindo do GluSync ao que já chegou ao vivo de [patientId] (últimas 24 h). */
    fun seedFollowerReadings(patientId: String, entries: List<GlucoseEntryDto>) = addFollowed(patientId, entries.map {
        GlucoseEntity(
            dateMs = it.date, sgvMgDl = it.sgv, direction = it.direction, arrow = it.direction,
            status = "", delta = 0, isStale = false, minutesAgo = 0
        )
    })

    /** Chamado a cada leitura nova de [patientId]. */
    fun recordFollowerReading(patientId: String, reading: GlucoseReading) = addFollowed(patientId, listOf(
        GlucoseEntity(
            dateMs = reading.epochMs.takeIf { it > 0 } ?: System.currentTimeMillis(), sgvMgDl = reading.sgvMgDl,
            direction = reading.direction, arrow = reading.arrow, status = reading.zone.name, delta = reading.delta,
            isStale = reading.isStale, minutesAgo = reading.minutesAgo
        )
    ))

    private fun addFollowed(patientId: String, new: List<GlucoseEntity>) {
        val cutoff = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(24)
        followedReadings.compute(patientId) { _, old ->
            (new + old.orEmpty()).filter { it.dateMs >= cutoff }.distinctBy { it.dateMs }.sortedBy { it.dateMs }
        }
    }

    /** Glicemia da última leitura de [patientId] antes de [ms] e no máximo [maxGapMs] antes (para a variação). */
    fun lastFollowerSgvBefore(patientId: String, ms: Long, maxGapMs: Long = TimeUnit.MINUTES.toMillis(16)): Double? =
        followedReadings[patientId]?.lastOrNull { it.dateMs < ms && ms - it.dateMs <= maxGapMs }?.sgvMgDl

    /** Como [getRecentReadings], mas no modo seguidor usa as leituras do paciente acompanhado —
     *  notificação, widgets, Auto, Dream e Mi Band (L9: no seguidor eles ficavam sem gráfico). */
    suspend fun getRecentReadingsForNotification(fromMs: Long): List<GlucoseEntity> =
        if (preferences.isFollowerOnly.first())
            preferences.activeFollowedPatient.first()?.let { followedReadings[it.id] }.orEmpty().filter { it.dateMs >= fromMs }
        else getRecentReadings(fromMs)

    suspend fun fetchAndStore(): GlucoseReading? = runCatching {
        val dto = api.getWearData()
        // Zona pelos limites do usuário (L2) — o status do servidor usa 55/70/180/250 fixos.
        val thresholds = preferences.glucoseThresholds.first()
        val zone = thresholds.classify(dto.sgv, dto.arrow, dto.stale)
        val now = System.currentTimeMillis()
        // Auditoria 28 (S1): o "wear" não traz a hora da medição (só "minutosAtras" quando a leitura
        // é velha). Antes cada consulta gravava a leitura no banco com a hora da CONSULTA: a mesma
        // medição entrava várias vezes com hora errada e, com o sensor parado, o último valor era
        // regravado a cada consulta. Agora o banco só recebe medições com a hora certa, pela consulta
        // por período; o "wear" fica para o valor atual (tela, notificação, alertas).
        val newest = if (dto.stale) null else runCatching { syncFromCloudSince(minGapMs = 0L) }
            .onFailure { if (it is CancellationException) throw it }.getOrNull()
        val previous = _currentReading.value
        val reading: GlucoseReading
        if (newest != null && newest.sgvMgDl != dto.sgv && now - newest.dateMs in -FUTURE_TOLERANCE_MS..freshWindowMs) {
            // O histórico foi consultado depois do "wear" e já traz uma medição mais nova: vale ela, com a hora dela.
            reading = newest.toDomain(thresholds)
        } else {
            // Hora real da medição: a do histórico quando ele traz esta mesma leitura; a idade, quando o servidor a
            // informa; a hora do próprio "wear"; ou a já conhecida, se o valor é o mesmo da consulta anterior.
            // Só um valor novo, sem nenhuma delas, recebe a hora da consulta (o servidor garante no máximo 15 min).
            val measuredAtMs = newest?.takeIf { it.sgvMgDl == dto.sgv && now - it.dateMs in -FUTURE_TOLERANCE_MS..freshWindowMs }?.dateMs
                ?: dto.minutosAtras?.let { now - it * 60_000L }
                ?: recentInstantOf(dto.time, now, freshWindowMs)
                ?: previous?.takeIf { it.patientId == null && it.sgvMgDl == dto.sgv && it.epochMs > 0L && !it.isFromFuture(now) }?.epochMs
                ?: now
            // Consulta que falhou não diz nada: a última linha do banco pode ser do sensor de antes.
            val origin = if (dto.stale) dao.getLatestAtOrBefore(preferences.userEmail.first(), now + 60_000L) else newest
            reading = GlucoseReading(
                sgvMgDl   = dto.sgv,
                direction = dto.arrow,
                arrow     = dto.arrow,
                timestamp = dto.time,
                zone      = zone,
                delta     = dto.delta,
                isStale   = dto.stale,
                minutesAgo = ((now - measuredAtMs) / 60_000L).toInt().coerceAtLeast(0),
                epochMs   = measuredAtMs,
                // O "wear" não diz de que sensor veio; o histórico diz. Sem ele, a origem é desconhecida.
                unproven  = origin == null || EcoGlucoseEngine.isEcoSensor(origin.sensorMac)
            )
        }
        offerCloudReading(reading)
        // Interrompida (o prazo do despertador acabou) não é falha do servidor nem da sessão.
    }.onFailure { if (it is CancellationException) throw it }.getOrNull()

    /**
     * Uma leitura vinda da nuvem. A consulta e o tempo real chegam fora de ordem: a mais velha nunca entra no
     * lugar da mais nova. Devolve a que ficou valendo.
     */
    fun offerCloudReading(reading: GlucoseReading): GlucoseReading {
        while (true) {
            val current = _currentReading.value
            if (current != null && current.patientId == reading.patientId && !current.isFromFuture() && current.epochMs > reading.epochMs) return current
            if (_currentReading.compareAndSet(current, reading)) return reading
        }
    }

    fun updateReading(reading: GlucoseReading) { _currentReading.value = reading }

    /**
     * Ingestão genérica de uma leitura externa (fonte BLE Sibionics ou ponte xDrip).
     * Persiste no Room (mesmo pipeline do polling) e, se for a mais recente, vira a atual.
     * Sem qualquer teto de vida — aceita qualquer dateMs/idade.
     * Usa IGNORE no conflito: leitura existente com mesmo dateMs é preservada.
     * O alarme depende da leitura atual, não do histórico: se o banco recusar a gravação, ela vira a atual
     * do mesmo jeito, [storageFailing] avisa e [onNotStored] é chamado para a fonte não a dar por guardada.
     */
    suspend fun storeExternalReading(
        dateMs: Long,
        sgvMgDl: Double,
        arrow: String,
        delta: Int,
        makeCurrent: Boolean,
        rawMmol: Double? = null,
        calibFactor: Double? = null,
        sensorMac: String? = null,
        sensorAgeMin: Int? = null,
        // Modos de leitura Sibionics — sempre gravado quando disponível, independente do modo
        // escolhido pelo usuário. `makeCurrent` já vem com o gate do modo aplicado pelo chamador
        // (ver SibionicsBleSource.persist()) — esta função é agnóstica ao modo.
        confirmed: Boolean? = null,
        // Libre 2 europeu com a calibração do Juggluco ligada: o valor já vem calibrado e este é o sem
        // calibração; a calibração do usuário (abaixo) não entra por cima. Null nos outros casos.
        uncalibratedMgDl: Double? = null,
        // O sensor só disse "LO"/"HI": sgvMgDl é o valor de apoio e não passa pela calibração.
        rangeMark: SensorRangeMark? = null,
        // Ajuste fino do Sibionics já aplicado a sgvMgDl: a calibração por ponta de dedo só entra por cima
        // se tiver sido feita com ele.
        fineTune: Double = 1.0,
        quality: ReadingQuality = ReadingQuality.NORMAL,
        // Queda rápida pelas leituras gravadas (ver FastDrop). Desligada só no Libre 2 brasileiro, que segue a seta.
        deriveFastDrop: Boolean = true,
        onNotStored: () -> Unit = {}
    ): GlucoseReading {
        // Calibração do usuário (desligada por padrão; só o sensor em que os pares foram feitos).
        val model = if (uncalibratedMgDl != null || rangeMark != null) null else runCatching { calibration.modelFor(sensorMac, fineTune) }.getOrNull()
        val uncalibrated = uncalibratedMgDl ?: sgvMgDl
        @Suppress("NAME_SHADOWING")
        val sgvMgDl = model?.apply(sgvMgDl) ?: sgvMgDl
        // A variação veio do valor original: escala pela inclinação da calibração.
        @Suppress("NAME_SHADOWING")
        val delta = model?.let { Math.round(delta * it.slope).toInt() } ?: delta
        val thresholds = preferences.glucoseThresholds.first()
        val status = thresholds.status(sgvMgDl)
        val sensorValue = uncalibrated.takeIf { model != null || uncalibratedMgDl != null }
        val measured = GlucoseEntity(
            dateMs       = dateMs,
            sgvMgDl      = sgvMgDl,
            direction    = arrow,
            arrow        = arrow,
            status       = status,
            delta        = delta,
            isStale      = false,
            minutesAgo   = 0,
            rawValue     = rawMmol,
            calibFactor  = calibFactor,
            sensorMac    = sensorMac,
            sensorAgeMin = sensorAgeMin,
            confirmed    = confirmed,
            ownerEmail   = preferences.userEmail.first(),
            uncalibratedMgDl = sensorValue,
            rangeMark    = rangeMark?.code,
            quality      = quality.code,
            sensorSession = runCatching { calibration.sensorStart(sensorMac) }.getOrNull()
        )
        // Nem todo sensor manda a seta dupla (o Sibionics e o SmartGuide param antes): a queda sai das leituras.
        @Suppress("NAME_SHADOWING")
        val arrow = if (deriveFastDrop && makeCurrent && isFastDrop(measured)) GlucoseThresholds.FAST_DROP_ARROW else arrow
        val zone   = thresholds.classify(sgvMgDl, arrow, uncalibratedMgDl = sensorValue)
        val stored = runCatching { dao.insertIfNotExists(measured.copy(direction = arrow, arrow = arrow)) }
            .onFailure { if (it is CancellationException) throw it }.isSuccess
        _storageFailing.value = !stored
        if (!stored) onNotStored()
        val reading = GlucoseReading(
            sgvMgDl    = sgvMgDl,
            direction  = arrow,
            arrow      = arrow,
            timestamp  = "",
            zone       = zone,
            delta      = delta,
            isStale    = false,
            minutesAgo = 0,
            epochMs    = dateMs,
            confirmed  = confirmed,
            rangeMark  = rangeMark,
            unproven   = EcoGlucoseEngine.isEcoSensor(sensorMac),
            uncalibratedMgDl = sensorValue,
            quality    = quality
        )
        if (makeCurrent) _currentReading.value = reading
        return reading
    }

    /** Banco que não responde não pode parar a leitura: fica a seta do sensor. */
    private suspend fun isFastDrop(newest: GlucoseEntity): Boolean = runCatching {
        FastDrop.isFast(dao.getBetween(newest.ownerEmail, newest.dateMs - FastDrop.LOOKBACK_MS, newest.dateMs), newest)
    }.onFailure { if (it is CancellationException) throw it }.getOrDefault(false)

    // Retenção local: parametrizável (ver AppPreferences.dataRetentionDays). Hard delete por
    // data da medição. Consultas além disso (relatórios, padrão, TIR) vêm da API quando há
    // GluSync — o servidor guarda o histórico completo independente do que fica no aparelho.
    // Só sai o que ele confirma ter (ver ReadingPruner). Null = sem limite, nada a fazer.
    internal suspend fun pruneOldReadings(retentionDays: Int = 100, now: Long = System.currentTimeMillis()): ReadingPruner.Outcome? {
        if (retentionDays < 0) return null // -1 = sem limite — nunca apaga
        val safeDays = retentionDays.coerceAtLeast(30) // piso de 1 mês, mesmo se o chamador mandar menos
        return ReadingPruner(dao, api, preferences, ::sendReadingsToCloud).prune(now - TimeUnit.DAYS.toMillis(safeDays.toLong()), now)
    }

    /**
     * O relógio do celular voltou [shiftMs] (negativo): leva para a hora certa as leituras de
     * [sensorMac] que ficaram depois de [nowMs]; as que colidirem com uma leitura já existente
     * na hora certa são descartadas. Devolve quantas foram reposicionadas.
     */
    suspend fun shiftFutureSensorReadings(sensorMac: String, nowMs: Long, shiftMs: Long): Int {
        if (sensorMac.isBlank() || shiftMs >= 0) return 0
        val afterMs = nowMs + TimeUnit.MINUTES.toMillis(1)
        val moved = dao.shiftSensorReadingsAfter(sensorMac, afterMs, shiftMs)
        dao.deleteSensorReadingsAfter(sensorMac, afterMs)
        return moved
    }

    /**
     * O início do sensor [sensorMac] é [startMs]: reacerta as leituras deste período do sensor gravadas com início
     * a mais de [toleranceMs] dele, para antes ou para depois (ver o DAO para as sem período). Devolve quantas mudaram.
     */
    suspend fun realignSensorReadings(sensorMac: String, startMs: Long, toleranceMs: Long, oldStartMs: Long?): Int =
        if (sensorMac.isBlank()) 0
        else dao.realignSensorReadings(sensorMac, calibration.sensorStart(sensorMac), startMs, toleranceMs, oldStartMs ?: Long.MIN_VALUE)

    /**
     * Mudou o relógio do celular e a fonte já reposicionou o histórico: a leitura em memória com data no futuro dá
     * lugar à do banco.
     */
    suspend fun onWallClockJump() {
        if (_currentReading.value?.isFromFuture() == true) _currentReading.value = getLatestOnce()
    }

    /** Minutos de vida do sensor [sensorMac] já gravados com data em [fromMs, toMs]. */
    suspend fun storedSensorMinutes(sensorMac: String, fromMs: Long, toMs: Long): Set<Int> =
        if (sensorMac.isBlank()) emptySet() else dao.sensorMinutesBetween(sensorMac, fromMs, toMs).toHashSet()

    /** Hora das leituras do sensor [sensorMac] já gravadas em [fromMs, toMs]. */
    suspend fun storedReadingTimes(sensorMac: String, fromMs: Long, toMs: Long): List<Long> =
        dao.sensorTimesBetween(sensorMac, fromMs, toMs)

    // ── Backfill ──────────────────────────────────────────────────────────────
    //
    // Problema: quando o serviço fica offline (app fechado, SO matou o processo),
    // o xDrip continua enviando leituras ao GluSync. Ao reiniciar, só a leitura
    // mais recente é buscada via /glucose/wear → buraco no gráfico local.
    //
    // Solução: ao iniciar o serviço, verificar o timestamp da última entrada no Room.
    // Se houver gap > 5 min, buscar as leituras faltantes via /glucose/range e
    // inserir no Room. Falha silenciosa — o gap fica, mas não impede o app de funcionar.

    // O "wear" do GluSync só devolve leitura fresca até 15 min; depois ela vem marcada como velha.
    private val freshWindowMs = TimeUnit.MINUTES.toMillis(16)

    private val isoFmt: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC)

    suspend fun backfillIfNeeded() {
        // Build demo: banco vazio na primeira abertura também puxa as últimas 24h, para o gráfico
        // já nascer cheio (no app real, sem leitura local não há buraco a preencher).
        val owner = preferences.userEmail.first()
        if (dao.getLatestAtOrBefore(owner, Long.MAX_VALUE) == null && !com.gluview.app.demo.DemoMode.active) return
        // Falha silenciosa — o buraco fica, mas não impede o app de funcionar.
        runCatching { syncFromCloudSince(minGapMs = TimeUnit.MINUTES.toMillis(5)) }
    }

    /**
     * Traz do GluSync as medições depois da última guardada aqui (no máximo 24 h), cada uma com a
     * hora real, e devolve a mais nova do banco. [minGapMs]: só consulta se a última guardada tiver
     * pelo menos isso de idade. Nunca sobrescreve o que já existe (IGNORE).
     */
    private suspend fun syncFromCloudSince(minGapMs: Long): GlucoseEntity? {
        val owner = preferences.userEmail.first()
        val now  = System.currentTimeMillis()
        // Linha "no futuro" (relógio do celular adiantado antes) não pode travar a busca.
        val latest = dao.getLatestAtOrBefore(owner, now + 60_000L)
        val lastMs = latest?.dateMs ?: (now - TimeUnit.HOURS.toMillis(24) - 60_000L)
        // Nenhum buraco significativo — não vale a chamada de rede
        if (now - lastMs < minGapMs) return latest

        // Cap em 24h: não faz sentido buscar mais do que o período exibido nos gráficos. Começa na
        // própria última leitura (o servidor arredonda ao segundo): antes começava 1 min depois e
        // perdia a medição seguinte de sensor de 1 em 1 minuto que chegasse uns segundos antes.
        val fromMs = maxOf(lastMs, now - TimeUnit.HOURS.toMillis(24))

        val entries = api.getRange(
            from     = isoFmt.format(Instant.ofEpochMilli(fromMs)),
            to       = isoFmt.format(Instant.ofEpochMilli(now + 60_000L)),
            pageSize = 2000,
            order    = "asc"
        ).data

        val sorted = entries.filter { it.date > 0 && it.date <= now + 60_000L }.sortedBy { it.date }
        sorted.forEachIndexed { i, entry ->
            val prev  = if (i > 0) sorted[i - 1] else null
            val delta = if (prev != null) (entry.sgv - prev.sgv).roundToInt() else 0
            val arrow = entry.direction.toArrow()

            dao.insertIfNotExists(
                GlucoseEntity(
                    dateMs     = entry.date,
                    sgvMgDl   = entry.sgv,
                    direction  = entry.direction,
                    arrow      = arrow,
                    status     = GlucoseThresholds.DEFAULT.status(entry.sgv),
                    delta      = delta,
                    isStale    = false,
                    minutesAgo = 0,
                    sensorMac  = entry.device?.takeIf(EcoGlucoseEngine::isEcoSensor),
                    ownerEmail = owner
                )
            )
        }
        return dao.getLatestAtOrBefore(owner, now + 60_000L)
    }

    /** Até [limit] leituras desta conta a partir de [fromMs], da mais antiga para a mais nova. */
    suspend fun getReadingsPage(fromMs: Long, limit: Int): List<GlucoseEntity> =
        dao.getPage(preferences.userEmail.first(), fromMs, limit)

    /** Entre [readings], as que podem subir para o GluSync (ver [CloudUpload.wants]). */
    suspend fun uploadable(readings: List<GlucoseEntity>): List<GlucoseEntity> {
        val confirmedOnly = GlucoseDisplayMode.fromId(preferences.glucoseDisplayMode.first()) == GlucoseDisplayMode.CONFIRMED_ONLY
        return readings.filter { CloudUpload.wants(it, confirmedOnly) }
    }

    /** Endereço → fonte dos sensores deste celular. Os que não têm histórico (Libre, Dexcom) só são reconhecidos enquanto em uso. */
    suspend fun sensorSources(): Map<String, String> {
        val source = preferences.dataSource.first()
        val inUse = if (!DataSourceType.fromId(source).isLocalSensor) null
            else dao.getLatestAtOrBefore(preferences.userEmail.first(), System.currentTimeMillis())?.sensorMac
        return buildMap {
            inUse?.let { put(it, source) }
            dao.sensorSources().forEach { put(it.mac, it.source) }
        }
    }

    /**
     * Manda leituras gravadas para o GluSync, em lotes e com o horário real de cada uma (o servidor grava a data informada,
     * não "agora"). As que não podem subir ficam de fora. False = parou no meio; mandar tudo de novo não duplica.
     */
    suspend fun sendReadingsToCloud(readings: List<GlucoseEntity>): Boolean {
        val wanted = uploadable(readings)
        if (wanted.isEmpty()) return true
        // ADR-0030 — sem a nuvem liberada, nada sai do aparelho (o lote fica para depois).
        if (!preferences.cloudUploadAllowed.first()) return false
        val sources = sensorSources()
        return wanted.chunked(CloudUpload.BATCH).all { batch ->
            val entries = batch.map {
                GlucoseEntryDto(date = it.dateMs, sgv = it.sgvMgDl, direction = it.direction, device = CloudUpload.device(it.sensorMac, sources))
            }
            runCatching {
                val response = api.postEntries(entries)
                // 403 do controle de acesso: a liberação foi revogada — para de tentar até reconsultar.
                if (response.code() == 403) preferences.saveCloudSyncState(CloudAccessRepository.STATE_REVOKED)
                response.isSuccessful
            }.onFailure { if (it is CancellationException) throw it }.getOrDefault(false)
        }
    }

    private fun Double.roundToInt(): Int = Math.round(this).toInt()

    // Converte tanto texto Nightscout ("Flat", "FortyFiveUp") quanto Unicode direto ("→", "↑")
    private fun String.toArrow(): String = when (this.lowercase()) {
        "doubledown",   "↓↓" -> "↓↓"
        "singledown",   "↓"  -> "↓"
        "fortyfivedown","↘"  -> "↘"
        "flat",         "→"  -> "→"
        "fortyfiveup",  "↗"  -> "↗"
        "singleup",     "↑"  -> "↑"
        "doubleup",     "↑↑" -> "↑↑"
        else                  -> "→"
    }

    // Zona pela regra única (GlucoseThresholds, L2): o status gravado é só registro; a zona sai
    // do valor + limites atuais (o status antigo usava 55/70/180/250 fixos).
    private fun GlucoseEntity.toDomain(thresholds: GlucoseThresholds) = GlucoseReading(
        sgvMgDl    = sgvMgDl,
        direction  = direction,
        arrow      = arrow,
        timestamp  = "",
        zone       = thresholds.classify(sgvMgDl, arrow, isStale, uncalibratedMgDl),
        delta      = delta,
        isStale    = isStale,
        minutesAgo = minutesAgo,
        epochMs    = dateMs,
        confirmed  = confirmed,
        rangeMark  = SensorRangeMark.of(rangeMark),
        unproven   = EcoGlucoseEngine.isEcoSensor(sensorMac),
        uncalibratedMgDl = uncalibratedMgDl,
        quality    = ReadingQuality.of(quality)
    )
}
