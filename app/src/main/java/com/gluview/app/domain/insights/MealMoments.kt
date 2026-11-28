package com.gluview.app.domain.insights

import com.gluview.app.domain.profile.PatientProfile
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.abs

/** Momentos do dia lidos da curva do sensor (Plano 24, P2). A ordem é a do dia. */
enum class MomentKind {
    NIGHT,            // madrugada, 03:00
    FASTING,          // jejum, ao acordar
    PRE_BREAKFAST, POST_BREAKFAST,
    PRE_LUNCH, POST_LUNCH,
    PRE_DINNER, POST_DINNER,
    BEDTIME;

    val isPostMeal: Boolean get() = this == POST_BREAKFAST || this == POST_LUNCH || this == POST_DINNER
}

/** De onde veio o horário do momento. */
enum class MomentSource { DIARY, HABITUAL, FIXED }

enum class RangeZone { LOW, IN_RANGE, HIGH }

data class Moment(
    val kind: MomentKind,
    /** Horário em que o valor foi procurado (refeição + 2 h, horário de acordar…). */
    val targetMs: Long,
    val source: MomentSource,
    /** Null = o sensor não tinha leitura perto do horário (nunca é inventado). */
    val valueMgDl: Double?,
    val zone: RangeZone?,
    /** Só nos momentos "depois": maior valor entre a refeição e 3 h depois. */
    val peakMgDl: Double? = null,
    val peakMs: Long? = null,
    /** Pico menos o "antes" da mesma refeição (quando os dois existem). */
    val riseMgDl: Double? = null
)

/**
 * Plano 24, P2 — calcula os momentos de um dia só a partir das leituras do sensor. Ninguém digita
 * valor: o horário de cada refeição vem do diário (refeição registrada até 2 h do horário habitual)
 * ou, sem registro, do horário habitual do perfil.
 */
object MealMoments {
    const val TOLERANCE_MS = 15 * 60_000L
    const val MEAL_MATCH_MS = 2 * 60 * 60_000L
    const val PEAK_WINDOW_MS = 3 * 60 * 60_000L
    private const val FASTING_HALF_WINDOW_MS = 7 * 60_000L + 30_000L
    private const val NIGHT_MIN = 3 * 60

    private enum class Meal(val pre: MomentKind, val post: MomentKind) {
        BREAKFAST(MomentKind.PRE_BREAKFAST, MomentKind.POST_BREAKFAST),
        LUNCH(MomentKind.PRE_LUNCH, MomentKind.POST_LUNCH),
        DINNER(MomentKind.PRE_DINNER, MomentKind.POST_DINNER)
    }

    fun zoneOf(mgDl: Double, profile: PatientProfile): RangeZone = when {
        mgDl < profile.targetLowMgDl -> RangeZone.LOW
        mgDl > profile.targetHighMgDl -> RangeZone.HIGH
        else -> RangeZone.IN_RANGE
    }

    /**
     * [points] pode trazer leituras de antes e depois do dia (precisa do dia seguinte para o
     * pós-jantar tardio e para a hora de dormir depois da meia-noite). [mealTimesMs] são os horários
     * das refeições do diário. Momentos ainda no futuro em relação a [nowMs] ficam de fora.
     */
    fun forDay(
        day: LocalDate,
        zone: ZoneId,
        points: List<GlucosePoint>,
        mealTimesMs: List<Long>,
        profile: PatientProfile,
        nowMs: Long = Long.MAX_VALUE
    ): List<Moment> {
        val sorted = points.sortedBy { it.timeMs }
        fun at(minutes: Int, plusDays: Long = 0): Long =
            day.plusDays(plusDays).atTime(LocalTime.of(minutes / 60, minutes % 60)).atZone(zone).toInstant().toEpochMilli()

        val out = mutableListOf<Moment>()
        fun moment(kind: MomentKind, target: Long, source: MomentSource, value: Double?,
                   peak: GlucosePoint? = null, rise: Double? = null) {
            if (target > nowMs) return
            out += Moment(kind, target, source, value, value?.let { zoneOf(it, profile) },
                peak?.mgDl, peak?.timeMs, rise)
        }

        moment(MomentKind.NIGHT, at(NIGHT_MIN), MomentSource.FIXED, nearest(sorted, at(NIGHT_MIN))?.mgDl)

        val wake = at(profile.wakeTimeMin)
        moment(MomentKind.FASTING, wake, MomentSource.HABITUAL, fastingValue(sorted, wake))

        val habitual = mapOf(
            Meal.BREAKFAST to at(profile.breakfastTimeMin),
            Meal.LUNCH to at(profile.lunchTimeMin),
            Meal.DINNER to at(profile.dinnerTimeMin)
        )
        val fromDiary = matchMeals(habitual, mealTimesMs)
        val postMs = profile.postMealHours.coerceIn(1, 2) * 60 * 60_000L
        for (meal in Meal.entries) {
            val diaryTime = fromDiary[meal]
            val anchor = diaryTime ?: habitual.getValue(meal)
            val source = if (diaryTime != null) MomentSource.DIARY else MomentSource.HABITUAL
            val pre = nearest(sorted, anchor)?.mgDl
            moment(meal.pre, anchor, source, pre)
            val postTarget = anchor + postMs
            val peak = sorted.filter { it.timeMs > anchor && it.timeMs <= anchor + PEAK_WINDOW_MS && it.timeMs <= nowMs }
                .maxByOrNull { it.mgDl }
            moment(meal.post, postTarget, source, nearest(sorted, postTarget)?.mgDl, peak,
                if (peak != null && pre != null) peak.mgDl - pre else null)
        }

        // Dormir depois da meia-noite (antes da hora de acordar) cai no dia seguinte.
        val bed = if (profile.bedTimeMin < profile.wakeTimeMin) at(profile.bedTimeMin, 1) else at(profile.bedTimeMin)
        moment(MomentKind.BEDTIME, bed, MomentSource.HABITUAL, nearest(sorted, bed)?.mgDl)
        return out
    }

    /** Leitura mais próxima de [target] dentro de ±15 min. */
    fun nearest(sorted: List<GlucosePoint>, target: Long): GlucosePoint? =
        sorted.asSequence()
            .filter { abs(it.timeMs - target) <= TOLERANCE_MS }
            .minByOrNull { abs(it.timeMs - target) }

    /** Jejum: média de 15 min ao redor de acordar (evita uma leitura isolada); sem isso, a mais próxima. */
    private fun fastingValue(sorted: List<GlucosePoint>, wake: Long): Double? {
        val around = sorted.filter { abs(it.timeMs - wake) <= FASTING_HALF_WINDOW_MS }
        return if (around.isNotEmpty()) around.map { it.mgDl }.average() else nearest(sorted, wake)?.mgDl
    }

    /**
     * Cada refeição do diário vai para o horário habitual mais próximo (até 2 h); cada horário fica
     * com a refeição mais próxima dele, e uma refeição não serve para dois horários.
     */
    private fun matchMeals(habitual: Map<Meal, Long>, mealTimesMs: List<Long>): Map<Meal, Long> {
        val candidates = mealTimesMs.mapNotNull { t ->
            habitual.entries
                .filter { abs(t - it.value) <= MEAL_MATCH_MS }
                .minByOrNull { abs(t - it.value) }
                ?.let { Triple(it.key, t, abs(t - it.value)) }
        }
        return candidates.groupBy { it.first }.mapValues { (_, list) -> list.minBy { it.third }.second }
    }

    /** Média de cada momento num período (só momentos com valor); [minCount] evita conclusão com 1 dia. */
    fun averages(days: List<List<Moment>>, minCount: Int = 3): Map<MomentKind, Double> =
        days.flatten().filter { it.valueMgDl != null }.groupBy { it.kind }
            .filterValues { it.size >= minCount }
            .mapValues { (_, list) -> list.mapNotNull { it.valueMgDl }.average() }
}
