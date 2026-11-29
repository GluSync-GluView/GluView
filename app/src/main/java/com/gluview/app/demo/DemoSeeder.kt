package com.gluview.app.demo

import androidx.room.withTransaction
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.diary.DiaryType
import com.gluview.app.data.local.AppDatabase
import com.gluview.app.data.local.entity.EventLogEntity
import com.gluview.app.data.local.entity.GlucoseEntity
import com.gluview.app.data.repository.AuthRepository
import com.gluview.app.data.repository.CloudAccessRepository
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.domain.profile.DiabetesType
import com.gluview.app.domain.profile.PatientProfile
import com.gluview.app.ui.screen.terms.TERMS_VERSION
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Plano 24, P5 — prepara a demonstração na primeira abertura dela: entra na conta fictícia (o
 * [DemoBackend] responde ao login), marca boas-vindas e termos como vistos, escolhe a "nuvem" como
 * fonte, grava 45 dias da curva de [DemoGlucose], refeições no diário e um perfil de exemplo — para
 * calendário, momentos e resumo já abrirem cheios. Só roda com [DemoMode.isRuntime] (banco próprio).
 */
@Singleton
class DemoSeeder @Inject constructor(
    private val auth: AuthRepository,
    private val preferences: AppPreferences,
    private val db: AppDatabase
) {
    suspend fun seedIfNeeded(nowMs: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()) {
        if (!DemoMode.isRuntime) return
        if (preferences.onboardingDone.first() && preferences.isConfigured.first()) return

        auth.login(DemoMode.BASE_URL, DemoMode.EMAIL, "demo")
        preferences.saveOnboardingDone()
        preferences.saveTermsAccepted(TERMS_VERSION, DemoMode.EMAIL)
        preferences.saveTermsRecordedVersion(TERMS_VERSION)
        preferences.saveDataSource(DataSourceType.GLUSYNC.id)
        preferences.saveCloudSyncState(CloudAccessRepository.STATE_APPROVED)
        preferences.savePatientProfile(
            PatientProfile(displayName = "Você", diabetesType = DiabetesType.DM1, diagnosisYear = 2014),
            markOpened = true
        )
        preferences.markProfileWizardDone()

        val owner = DemoMode.EMAIL
        val from = nowMs - DAYS * DAY_MS
        val readings = DemoGlucose.serie(from, nowMs, zone).map { (t, v) ->
            val dir = DemoGlucose.direcao(t, zone)
            GlucoseEntity(
                dateMs = t, sgvMgDl = v, direction = dir, arrow = DemoGlucose.seta(dir), status = "",
                delta = 0, isStale = false, minutesAgo = 0, ownerEmail = owner
            )
        }
        val meals = mealsFor(from, nowMs, zone, owner)
        db.withTransaction {
            readings.forEach { db.glucoseDao().insertIfNotExists(it) }
            meals.forEach { db.eventLogDao().insert(it) }
        }
    }

    /** Almoço registrado no diário em 2 de cada 3 dias (horário variando), café em dias alternados. */
    private fun mealsFor(from: Long, to: Long, zone: ZoneId, owner: String): List<EventLogEntity> {
        val first = Instant.ofEpochMilli(from).atZone(zone).toLocalDate()
        val last = Instant.ofEpochMilli(to).atZone(zone).toLocalDate()
        return generateSequence(first) { it.plusDays(1) }.takeWhile { !it.isAfter(last) }.flatMap { d ->
            val n = d.toEpochDay()
            buildList {
                if (n % 3 != 0L) add(meal(d, 12, 20 + (n % 4).toInt() * 10, 60.0 + (n % 3) * 10, zone, owner))
                if (n % 2 == 0L) add(meal(d, 7, 25, 40.0, zone, owner))
            }.filter { it.occurredAt in from..to }
        }.toList()
    }

    private fun meal(d: LocalDate, h: Int, m: Int, carbs: Double, zone: ZoneId, owner: String) = EventLogEntity(
        occurredAt = d.atTime(h, m).atZone(zone).toInstant().toEpochMilli(),
        type = DiaryType.MEAL.key, value = carbs, ownerEmail = owner, dirty = false
    )

    private companion object {
        const val DAYS = 45L
        const val DAY_MS = 24 * 60 * 60_000L
    }
}
