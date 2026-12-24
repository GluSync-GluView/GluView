package com.gluview.app.assistant

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.gluview.app.domain.model.GlucoseReading
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.util.withAppLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Falas do atalho do Assistente — mesmas regras da skill da Alexa no GluSync, nos três idiomas. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class VoiceGlucoseTextTest {
    private val now = 1_800_000_000_000L
    private fun r(sgv: Double, dir: String, ageMin: Int, arrow: String = "") =
        GlucoseReading(sgv, dir, arrow, "", GlucoseZone.NORMAL, 0, false, ageMin, now - ageMin * 60_000L)

    private fun ctx(lang: String): Context =
        ApplicationProvider.getApplicationContext<Context>().withAppLanguage(lang)

    private fun speak(lang: String, reading: GlucoseReading?, mmol: Boolean = false) =
        VoiceGlucoseText.speak(ctx(lang), reading, mmol, 70f, 180f, now)

    @Test fun atualComSetaEFaixa() {
        assertEquals("Sua glicose está em 132 miligramas por decilitro, subindo devagar, medida há 2 minutos.",
            speak("pt", r(132.0, "FortyFiveUp", 2)))
        assertEquals("Sua glicose está em 7,3 milimols por litro, subindo devagar, medida há 2 minutos.",
            speak("pt", r(132.0, "FortyFiveUp", 2), mmol = true))
        assertEquals("Sua glicose está em 65 miligramas por decilitro, descendo, medida agora há pouco. Abaixo da sua faixa.",
            speak("pt", r(65.0, "", 0, arrow = "↓")))
        assertEquals("Sua glicose está em 250 miligramas por decilitro, medida há 1 minuto. Acima da sua faixa.",
            speak("pt", r(250.0, "", 1)))
    }

    @Test fun velhaNuncaComoAtual() {
        val s = speak("pt", r(120.0, "Flat", 35))
        assertEquals("A última leitura do GluView foi há 35 minutos: 120 miligramas por decilitro. " +
            "Pode estar sem sinal; confira o sensor.", s)
        assertFalse(s.startsWith("Sua glicose"))
        assertEquals("A última leitura do GluView foi há mais de uma hora: 120 miligramas por decilitro. " +
            "Pode estar sem sinal; confira o sensor.", speak("pt", r(120.0, "Flat", 61)))
        assertEquals("A última leitura do GluView foi há mais de 2 horas: 120 miligramas por decilitro. " +
            "Pode estar sem sinal; confira o sensor.", speak("pt", r(120.0, "Flat", 150)))
    }

    @Test fun ingles() {
        assertEquals("Your glucose is 132 milligrams per deciliter, rising slowly, measured 2 minutes ago.",
            speak("en", r(132.0, "FortyFiveUp", 2)))
        assertEquals("Your glucose is 7.3 millimoles per liter, rising slowly, measured 2 minutes ago.",
            speak("en", r(132.0, "FortyFiveUp", 2), mmol = true))
        assertEquals("Your glucose is 65 milligrams per deciliter, falling, measured just now. Below your range.",
            speak("en", r(65.0, "", 0, arrow = "↓")))
        assertEquals("Your glucose is 120 milligrams per deciliter, steady, measured 1 minute ago.",
            speak("en", r(120.0, "Flat", 1)))
        assertEquals("The last GluView reading was 35 minutes ago: 120 milligrams per deciliter. " +
            "The sensor may have lost signal; check it.", speak("en", r(120.0, "Flat", 35)))
    }

    @Test fun espanhol() {
        assertEquals("Tu glucosa está en 132 miligramos por decilitro, subiendo despacio, medida hace 2 minutos.",
            speak("es", r(132.0, "FortyFiveUp", 2)))
        assertEquals("Tu glucosa está en 7,3 milimoles por litro, subiendo despacio, medida hace 2 minutos.",
            speak("es", r(132.0, "FortyFiveUp", 2), mmol = true))
        assertEquals("Tu glucosa está en 250 miligramos por decilitro, estable, medida hace 1 minuto. Por encima de tu rango.",
            speak("es", r(250.0, "Flat", 1)))
        assertEquals("La última lectura de GluView fue hace más de 2 horas: 120 miligramos por decilitro. " +
            "Puede estar sin señal; revisa el sensor.", speak("es", r(120.0, "Flat", 150)))
    }

    @Test fun seguidorOuveDeQuemE() {
        val ana = r(132.0, "FortyFiveUp", 2).copy(patientId = "p1", patientName = "Ana")
        assertEquals("A glicose de Ana está em 132 miligramas por decilitro, subindo devagar, medida há 2 minutos.", speak("pt", ana))
        assertEquals("Ana’s glucose is 132 milligrams per deciliter, rising slowly, measured 2 minutes ago.", speak("en", ana))
        assertEquals("La glucosa de Ana está en 132 miligramos por decilitro, subiendo despacio, medida hace 2 minutos.", speak("es", ana))
        assertEquals("A glicose de Ana está em 65 miligramas por decilitro, medida agora há pouco. Abaixo da faixa.",
            speak("pt", ana.copy(sgvMgDl = 65.0, direction = "", arrow = "", epochMs = now)))
        assertEquals("Ana: A última leitura do GluView foi há 35 minutos: 132 miligramas por decilitro. Pode estar sem sinal; confira o sensor.",
            speak("pt", ana.copy(epochMs = now - 35 * 60_000L)))
    }

    @Test fun abaixoDoQueOSensorMede() {
        val lo = r(39.0, "", 1).copy(rangeMark = com.gluview.app.domain.model.SensorRangeMark.LO)
        assertEquals("Sua glicose está abaixo do que o sensor mede, medida há 1 minuto. Abaixo da sua faixa.", speak("pt", lo))
        assertEquals("Your glucose is below what the sensor can measure, measured 1 minute ago. Below your range.", speak("en", lo))
        assertEquals("Tu glucosa está por debajo de lo que mide el sensor, medida hace 1 minuto. Por debajo de tu rango.", speak("es", lo))
    }

    @Test fun semLeitura() {
        assertEquals("Ainda não há leitura de glicose no GluView.", speak("pt", null))
        assertEquals("There is no glucose reading in GluView yet.", speak("en", null))
        assertEquals("Todavía no hay lecturas de glucosa en GluView.", speak("es", null))
    }
}
