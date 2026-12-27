package com.gluview.app.data.diary

import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.local.dao.DiaryCatalogDao
import com.gluview.app.data.local.dao.EventLogDao
import com.gluview.app.data.local.dao.FingerstickLogDao
import com.gluview.app.data.local.entity.EventLogEntity
import com.gluview.app.data.local.entity.FingerstickLogEntity
import com.gluview.app.data.local.entity.InsulinEntity
import com.gluview.app.data.local.entity.MedicationEntity
import com.gluview.app.data.local.entity.unreliable
import com.gluview.app.data.repository.GlucoseRepository
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * Diário (plano 17, Fase 1) — **GluView first**: tudo é gravado e lido no aparelho. A nuvem
 * (GluSync) só recebe uma cópia quando a conta tem a liberação de nuvem; isso fica no
 * [DiarySyncScheduler], que confere a liberação antes de qualquer envio.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class DiaryRepository @Inject constructor(
    private val dao: EventLogDao,
    private val catalog: DiaryCatalogDao,
    private val fingerstickDao: FingerstickLogDao,
    private val glucose: GlucoseRepository,
    private val preferences: AppPreferences,
    private val syncScheduler: DiarySyncScheduler,
    // Plano 17, Fase 3 — refeição e ponta de dedo também vão ao Health Connect (se ligado).
    private val healthScheduler: com.gluview.app.data.health.HealthConnectScheduler,
    private val healthSync: com.gluview.app.data.health.HealthConnectSync,
    // Plano 17, Fase 4 — o relógio mostra os totais do dia.
    private val wearDaySync: com.gluview.app.wear.WearDaySync,
    // Plano 25, L1.10e — oferece enviar carbo/insulina ao AndroidAPS (cliente pareado). Provider:
    // só é criado quando usado, e nunca impede o diário de salvar.
    private val aapsSend: javax.inject.Provider<com.gluview.app.data.aaps.clientcontrol.AapsSendCoordinator>
) {
    private suspend fun owner(): String = preferences.userEmail.first()

    // ── Leitura ──
    fun observeDay(day: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Flow<List<EventLogEntity>> {
        val (from, to) = dayBounds(day, zone)
        return preferences.userEmail.flatMapLatest { dao.observeBetween(it, from, to) }
    }

    fun observeDaySummary(day: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Flow<DaySummary> =
        observeDay(day, zone).map(DaySummary::of)

    fun observeFrom(fromMs: Long): Flow<List<EventLogEntity>> =
        preferences.userEmail.flatMapLatest { dao.observeFrom(it, fromMs) }

    fun observeRecent(): Flow<List<EventLogEntity>> =
        preferences.userEmail.flatMapLatest { dao.observeRecent(it) }

    suspend fun getBetween(fromMs: Long, toMs: Long): List<EventLogEntity> = dao.getBetween(owner(), fromMs, toMs)

    suspend fun getAll(): List<EventLogEntity> = dao.getAll(owner())

    suspend fun getByUuid(uuid: String): EventLogEntity? = dao.getByUuid(uuid)?.takeIf { !it.deleted }

    // ── Escrita ──
    /**
     * Grava (novo ou edição, casando pelo uuid). Preenche a glicemia do sensor no horário quando
     * não veio, e a ponta de dedo também alimenta a comparação com o sensor (Diagnóstico).
     */
    suspend fun save(original: EventLogEntity, now: Long = System.currentTimeMillis()): EventLogEntity = withContext(NonCancellable) {
        // NonCancellable: fechar a tela no meio deixaria o registro no diário e fora da fila do AndroidAPS.
        val owner = owner()
        val found = dao.getByUuid(original.uuid)
        // Plano 25, L1.7 — o AndroidAPS lê carbo e insulina rápida do GluSync pelo uuid e, para um
        // registro que já conhece, só aceita a EXCLUSÃO (nunca muda valor nem hora: ver
        // SyncNsCarbsTransaction do AAPS). Então mudar a dose de um registro que já foi à nuvem =
        // apagar o antigo (o AAPS desconta) e criar um novo com outro uuid (o AAPS conta o novo).
        val replace = found != null && !found.deleted && found.remoteId != null &&
            DiaryTreatmentMapper.needsNewIdentifier(found, original)
        if (replace) dao.update(found!!.copy(deleted = true, dirty = true, updatedAt = now))
        // Salvar por cima de um apagado (tela aberta com o uuid velho) também nasce novo.
        val fresh = replace || found?.deleted == true
        val entry = if (fresh) original.copy(uuid = java.util.UUID.randomUUID().toString(), remoteId = null) else original
        val existing = if (fresh) null else found
        val sgv = if (entry.sgvAtEvent > 0) entry.sgvAtEvent else sensorAt(entry.occurredAt)
        val toSave = entry.copy(
            id = existing?.id ?: 0,
            ownerEmail = existing?.ownerEmail?.takeIf { it.isNotEmpty() } ?: owner,
            sgvAtEvent = sgv,
            remoteId = existing?.remoteId ?: entry.remoteId,
            updatedAt = now,
            dirty = true,
            deleted = false
        )
        if (existing == null) dao.insert(toSave) else dao.update(toSave)
        if (existing == null && toSave.type == DiaryType.FINGERSTICK.key && sgv > 0 && toSave.value > 0) {
            recordFingerstickPair(toSave.occurredAt, toSave.value, sgv)
        }
        val saved = dao.getByUuid(toSave.uuid) ?: toSave
        requestSyncs(listOf(saved))
        val before = found?.takeIf { !it.deleted }
        runCatching {
            aapsSend.get().onSaved(saved, before, doseChanged = before != null && DiaryTreatmentMapper.needsNewIdentifier(before, original))
        }
        saved
    }

    /** Registros NOVOS que só fazem sentido juntos (a refeição e a insulina dela): entram os dois ou nenhum. */
    suspend fun saveTogether(entries: List<EventLogEntity>, now: Long = System.currentTimeMillis()) = withContext(NonCancellable) {
        val owner = owner()
        dao.insertAll(entries.map { it.copy(ownerEmail = owner, sgvAtEvent = sensorAt(it.occurredAt), updatedAt = now, dirty = true) })
        val saved = entries.mapNotNull { dao.getByUuid(it.uuid) }
        requestSyncs(saved)
        saved.forEach { e -> runCatching { aapsSend.get().onSaved(e, before = null, doseChanged = false) } }
    }

    private fun requestSyncs(saved: List<EventLogEntity>) {
        syncScheduler.requestSync()
        wearDaySync.request()
        if (saved.any { it.type == DiaryType.MEAL.key || it.type == DiaryType.FINGERSTICK.key }) healthScheduler.requestSync()
    }

    /** Apaga. O que já foi à nuvem vira "apagado pendente" até a nuvem saber; o resto sai na hora. */
    suspend fun delete(entry: EventLogEntity, now: Long = System.currentTimeMillis()) {
        val current = dao.getByUuid(entry.uuid) ?: return
        runCatching { aapsSend.get().onDeleted(current) }
        healthSync.onDiaryEntryDeleted(current)
        wearDaySync.request()
        dao.remove(entry.uuid, now)
        // Também quando só apagou aqui: o Nightscout próprio (plano 27, E2) pode ter o registro.
        syncScheduler.requestSync()
    }

    /** Ponta de dedo vinda da tela Diagnóstico: entra no diário sem duplicar a comparação. */
    suspend fun addFingerstickFromDiagnostic(mgdl: Double, sensorMgDl: Double, at: Long) {
        dao.insert(
            EventLogEntity(
                occurredAt = at, type = DiaryType.FINGERSTICK.key, value = mgdl, sgvAtEvent = sensorMgDl,
                source = EventLogEntity.SOURCE_DIAGNOSTIC, ownerEmail = owner(), updatedAt = at
            )
        )
        syncScheduler.requestSync()
    }

    private suspend fun recordFingerstickPair(at: Long, fingerstick: Double, sensor: Double) {
        val diff = fingerstick - sensor
        fingerstickDao.insert(
            FingerstickLogEntity(ts = at, fingerstickMgDl = fingerstick, sensorMgDl = sensor, diff = diff,
                diffPct = if (fingerstick > 0) diff / fingerstick * 100.0 else 0.0)
        )
    }

    /** Leitura do sensor mais próxima do horário (até 10 min de distância); 0 se não houver. */
    private suspend fun sensorAt(at: Long): Double {
        val window = 10 * 60_000L
        val near = glucose.getReadingsBetween(at - window, at + window).filter { !it.unreliable }
        return near.minByOrNull { abs(it.dateMs - at) }?.sgvMgDl ?: 0.0
    }

    // ── Cadastros (F1.2) ──
    fun observeInsulins(): Flow<List<InsulinEntity>> = catalog.observeInsulins()
    fun observeMedications(): Flow<List<MedicationEntity>> = catalog.observeMedications()
    // O relógio usa a lista de insulinas no seletor (plano 17, F4.2): mudou, avisa.
    suspend fun saveInsulin(insulin: InsulinEntity) { catalog.upsertInsulin(insulin); wearDaySync.request() }
    suspend fun archiveInsulin(uuid: String) { catalog.archiveInsulin(uuid); wearDaySync.request() }
    suspend fun saveMedication(medication: MedicationEntity) { catalog.upsertMedication(medication) }
    suspend fun archiveMedication(uuid: String) = catalog.archiveMedication(uuid)
    suspend fun getInsulin(uuid: String) = catalog.getInsulin(uuid)
    suspend fun getMedication(uuid: String) = catalog.getMedication(uuid)

    /** "Basal registrada hoje?" — base do lembrete de basal (F2.4). */
    suspend fun hasBasalOn(day: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        val (from, to) = dayBounds(day, zone)
        return dao.countBasalBetween(owner(), from, to) > 0
    }

    suspend fun hasMealBetween(fromMs: Long, toMs: Long): Boolean = dao.countMealsBetween(owner(), fromMs, toMs) > 0

    companion object {
        fun dayBounds(day: LocalDate, zone: ZoneId): Pair<Long, Long> =
            day.atStartOfDay(zone).toInstant().toEpochMilli() to day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

        fun dayOf(ms: Long, zone: ZoneId = ZoneId.systemDefault()): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
    }
}
