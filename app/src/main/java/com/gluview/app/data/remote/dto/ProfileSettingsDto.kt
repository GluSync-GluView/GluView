package com.gluview.app.data.remote.dto

data class ProfileSettingsDto(
    val locale: String? = null,
    val timezone: String? = null,
    val glucoseUnit: String? = null,
    val targetLowMgDl: Double? = null,
    val targetHighMgDl: Double? = null,
    val diabetesType: String? = null,
    val diagnosisYear: Int? = null,
    val wakeTimeMin: Int? = null,
    val breakfastTimeMin: Int? = null,
    val lunchTimeMin: Int? = null,
    val dinnerTimeMin: Int? = null,
    val bedTimeMin: Int? = null,
    val postMealHours: Int? = null
)

data class UpdateProfileSettingsDto(
    val locale: String? = null,
    val timezone: String? = null,
    val glucoseUnit: String? = null,
    val targetLowMgDl: Double? = null,
    val targetHighMgDl: Double? = null,
    val diabetesType: String? = null,
    val diagnosisYear: Int? = null,
    val wakeTimeMin: Int? = null,
    val breakfastTimeMin: Int? = null,
    val lunchTimeMin: Int? = null,
    val dinnerTimeMin: Int? = null,
    val bedTimeMin: Int? = null,
    val postMealHours: Int? = null,
    val clearDiabetesType: Boolean = false,
    val clearDiagnosisYear: Boolean = false
)
