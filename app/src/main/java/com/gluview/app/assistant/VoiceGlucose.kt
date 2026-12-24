package com.gluview.app.assistant

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.annotation.StringRes
import com.gluview.app.R
import com.gluview.app.alert.ttsLocale
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.repository.GlucoseRepository
import com.gluview.app.domain.model.GlucoseReading
import com.gluview.app.domain.model.SensorRangeMark
import com.gluview.app.util.AppLogger
import com.gluview.app.util.withAppLanguage
import com.gluview.app.util.personLabel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Plano 21 (F8, Google) — "Ok Google, abrir glicose no GluView" (App Actions, res/xml/shortcuts.xml)
 * ou o atalho do ícone abrem gluview://assistente/glicose: o app vai para a Home e FALA a glicemia
 * com o leitor de voz do Android. Mesmas regras da skill da Alexa no GluSync: leitura com 20 min ou
 * mais nunca é dita como atual; não decide nem aconselha nada.
 */
object VoiceGlucoseText {
    const val STALE_MIN = 20

    /**
     * Frase falada no idioma de [res] (contexto já no idioma do app, ver [withAppLanguage]): o número
     * sai com a vírgula ou o ponto desse idioma e a unidade por extenso, como se fala.
     */
    fun speak(res: Context, reading: GlucoseReading?, mmol: Boolean, low: Float, high: Float, nowMs: Long): String {
        if (reading == null || reading.epochMs <= 0L) return res.getString(R.string.voice_no_reading)
        // Modo seguidor: diz de quem é; "sua glicose" faria o cuidador pensar que é a dele.
        val person = reading.personLabel(40)
        val ageMin = ((nowMs - reading.epochMs).coerceAtLeast(0L) / 60_000L).toInt()
        val locale = res.resources.configuration.locales[0] ?: Locale.getDefault()
        val value = if (reading.rangeMark != null) res.getString(
                        if (reading.rangeMark == SensorRangeMark.LO) R.string.glucose_lo_spoken else R.string.glucose_hi_spoken)
                    else if (mmol) String.format(locale, "%.1f", reading.sgvMgDl / 18.0)
                    else Math.round(reading.sgvMgDl).toString()
        // "abaixo do que o sensor mede" não leva unidade.
        val unit = if (reading.rangeMark != null) null else res.getString(if (mmol) R.string.voice_unit_mmol else R.string.voice_unit_mgdl)
        val amount = listOfNotNull(value, unit).joinToString(" ")
        val age = ageText(res, ageMin)
        val level = if (unit == null) amount else res.getString(R.string.voice_value_with_unit, amount)
        if (ageMin >= STALE_MIN) return listOfNotNull(person, res.getString(R.string.voice_stale, age, amount)).joinToString(": ")
        val trend = trendRes(reading.direction.ifBlank { reading.arrow })
        val sentence = when {
            person != null && trend == null -> res.getString(R.string.voice_followed, person, level, age)
            person != null && trend != null -> res.getString(R.string.voice_followed_trend, person, level, res.getString(trend), age)
            trend == null -> res.getString(R.string.voice_current, level, age)
            else -> res.getString(R.string.voice_current_trend, level, res.getString(trend), age)
        }
        val range = when {
            reading.sgvMgDl <= low -> if (person == null) R.string.voice_below_range else R.string.voice_below_range_followed
            reading.sgvMgDl >= high -> if (person == null) R.string.voice_above_range else R.string.voice_above_range_followed
            else -> null
        }
        return if (range == null) sentence else "$sentence ${res.getString(range)}"
    }

    /** Mesmas palavras da tendência lida pelo TalkBack na tela inicial. */
    @StringRes
    fun trendRes(d: String): Int? = when (d.trim()) {
        "DoubleUp", "↑↑" -> R.string.trend_double_up
        "SingleUp", "↑" -> R.string.trend_single_up
        "FortyFiveUp", "↗" -> R.string.trend_forty_five_up
        "Flat", "→" -> R.string.trend_flat
        "FortyFiveDown", "↘" -> R.string.trend_forty_five_down
        "SingleDown", "↓" -> R.string.trend_single_down
        "DoubleDown", "↓↓" -> R.string.trend_double_down
        else -> null
    }

    fun ageText(res: Context, min: Int): String = when {
        min == 0 -> res.getString(R.string.voice_age_now)
        min < 60 -> res.resources.getQuantityString(R.plurals.voice_age_minutes, min, min)
        min < 120 -> res.getString(R.string.voice_age_over_hour)
        else -> res.getString(R.string.voice_age_over_hours, min / 60)
    }
}

@Singleton
class VoiceGlucoseSpeaker @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: GlucoseRepository,
    private val preferences: AppPreferences,
    private val appLogger: AppLogger
) {
    private var tts: TextToSpeech? = null

    /** Lê a leitura mais nova do banco local e fala. Chamar fora da main thread (consulta o banco). */
    suspend fun speakLatest() {
        val lang = preferences.appLanguage.first()
        val res = context.withAppLanguage(lang)
        // P5: o atalho de voz não fala valor fictício.
        if (com.gluview.app.demo.DemoMode.isRuntime) { speak(com.gluview.app.demo.DemoMode.blockedMessage(res), lang); return }
        val reading = repository.getLatestOnce()
        // Modo seguidor: faixa do paciente, não a de quem pergunta.
        val th = preferences.followedLastReading.first()?.takeIf { it.patientId == reading?.patientId }?.limits
            ?: preferences.glucoseThresholds.first()
        val text = VoiceGlucoseText.speak(res, reading, preferences.glucoseUnit.first() == "MMOL_L",
            th.low, th.high, System.currentTimeMillis())
        appLogger.usage("ASSISTANT", "Glicemia falada pelo atalho do Assistente")
        speak(text, lang)
    }

    @Synchronized
    private fun speak(text: String, lang: String) {
        tts?.shutdown()
        var engine: TextToSpeech? = null
        engine = TextToSpeech(context) { status ->
            val e = engine ?: return@TextToSpeech
            if (status != TextToSpeech.SUCCESS) { e.shutdown(); return@TextToSpeech }
            e.language = ttsLocale(lang) // a voz no idioma do texto (o mesmo dos alertas falados)
            e.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) { e.shutdown() }
                @Deprecated("API antiga") override fun onError(id: String?) { e.shutdown() }
            })
            e.speak(text, TextToSpeech.QUEUE_FLUSH, null, "gluview-assistant")
        }
        tts = engine
    }
}
