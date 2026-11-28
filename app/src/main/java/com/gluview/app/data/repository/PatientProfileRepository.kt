package com.gluview.app.data.repository

import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.remote.GluSyncApi
import com.gluview.app.data.remote.dto.UpdateProfileRequestDto
import com.gluview.app.data.remote.dto.UpdateProfileSettingsDto
import com.gluview.app.domain.profile.DiabetesType
import com.gluview.app.domain.profile.PatientProfile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Repositório do perfil do paciente (Plano 24, P1): grava sempre no aparelho (DataStore) e,
 * quando a nuvem está ligada, sincroniza com o GluSync (`/profile/settings` e `/auth/me`).
 */
@Singleton
class PatientProfileRepository @Inject constructor(
    private val preferences: AppPreferences,
    private val api: GluSyncApi
) {
    val profile: Flow<PatientProfile> = preferences.patientProfile
    val profileOpened: Flow<Boolean> = preferences.profileOpened

    suspend fun current(): PatientProfile = preferences.patientProfile.first()

    /**
     * Salva localmente primeiro. Se a nuvem estiver ligada (conta conectada + nuvem aprovada ou
     * modo demo), sincroniza com o GluSync. Retorna true se a nuvem também sincronizou (ou não
     * era necessária), false se falhou na rede (dados locais permanecem salvos).
     */
    suspend fun save(profile: PatientProfile, markOpened: Boolean = true): Boolean {
        preferences.savePatientProfile(profile, markOpened = markOpened)
        if (!shouldSyncCloud()) return true

        val profileOk = runCatching {
            api.updateProfileSettings(
                UpdateProfileSettingsDto(
                    targetLowMgDl = profile.targetLowMgDl.toDouble(),
                    targetHighMgDl = profile.targetHighMgDl.toDouble(),
                    diabetesType = profile.diabetesType?.key,
                    diagnosisYear = profile.diagnosisYear,
                    wakeTimeMin = profile.wakeTimeMin,
                    breakfastTimeMin = profile.breakfastTimeMin,
                    lunchTimeMin = profile.lunchTimeMin,
                    dinnerTimeMin = profile.dinnerTimeMin,
                    bedTimeMin = profile.bedTimeMin,
                    postMealHours = profile.postMealHours,
                    clearDiabetesType = profile.diabetesType == null,
                    clearDiagnosisYear = profile.diagnosisYear == null
                )
            )
            true
        }.getOrDefault(false)

        val nameOk = runCatching {
            api.updateMe(UpdateProfileRequestDto(profile.displayName.trim().ifBlank { null })).isSuccessful
        }.getOrDefault(false)

        return profileOk && nameOk
    }

    /** Traz do GluSync quando a nuvem está ligada (ex.: outro aparelho já preencheu o perfil). */
    suspend fun pullFromCloud(): PatientProfile {
        val local = preferences.patientProfile.first()
        if (!shouldSyncCloud()) return local

        val remote = runCatching { api.getProfileSettings() }.getOrNull()
        val me = runCatching { api.getMe() }.getOrNull()
        if (remote == null && me == null) return local

        val merged = local.copy(
            displayName = me?.displayName?.takeIf { it.isNotBlank() } ?: local.displayName,
            diabetesType = remote?.diabetesType?.let { DiabetesType.fromKey(it) } ?: local.diabetesType,
            diagnosisYear = remote?.diagnosisYear ?: local.diagnosisYear,
            targetLowMgDl = remote?.targetLowMgDl?.toFloat()
                ?.takeIf { PatientProfile.isValidTargetRange(it, (remote.targetHighMgDl ?: local.targetHighMgDl.toDouble()).toFloat()) }
                ?: local.targetLowMgDl,
            targetHighMgDl = remote?.targetHighMgDl?.toFloat()
                ?.takeIf { PatientProfile.isValidTargetRange((remote.targetLowMgDl ?: local.targetLowMgDl.toDouble()).toFloat(), it) }
                ?: local.targetHighMgDl,
            wakeTimeMin = remote?.wakeTimeMin?.takeIf { PatientProfile.isValidTimeMin(it) } ?: local.wakeTimeMin,
            breakfastTimeMin = remote?.breakfastTimeMin?.takeIf { PatientProfile.isValidTimeMin(it) } ?: local.breakfastTimeMin,
            lunchTimeMin = remote?.lunchTimeMin?.takeIf { PatientProfile.isValidTimeMin(it) } ?: local.lunchTimeMin,
            dinnerTimeMin = remote?.dinnerTimeMin?.takeIf { PatientProfile.isValidTimeMin(it) } ?: local.dinnerTimeMin,
            bedTimeMin = remote?.bedTimeMin?.takeIf { PatientProfile.isValidTimeMin(it) } ?: local.bedTimeMin,
            postMealHours = remote?.postMealHours?.takeIf { it == 1 || it == 2 } ?: local.postMealHours
        )
        preferences.savePatientProfile(merged, markOpened = false)
        return merged
    }

    suspend fun markOpened() = preferences.markProfileOpened()

    suspend fun skipWizard() = preferences.markProfileWizardDone()

    private suspend fun shouldSyncCloud(): Boolean {
        if (preferences.localOnlyMode.first() || !preferences.hasAccount.first()) return false
        val cloudState = preferences.cloudSyncState.first()
        return cloudState.isEmpty() || cloudState == CloudAccessRepository.STATE_APPROVED
    }
}
