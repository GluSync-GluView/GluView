package com.gluview.app.data.notificationsource

import com.gluview.app.util.FUTURE_TOLERANCE_MS

/**
 * Plano 27, A3 — decide se uma glicemia lida de notificação vira leitura nova, e com que hora.
 * Puro (sem Android); uma instância guarda o estado de todos os pacotes.
 *
 * **Hora da leitura** ([resolveTimestamp]): `notification.when` → `postTime` → agora (correção do
 * Strimma: quando o Android religa o leitor ele reentrega a notificação antiga; usar "agora" faria
 * leitura velha parecer nova e calaria o alerta de "sem dados"). A mais: `when` muito anterior ao
 * `postTime` (app que reaproveita a notificação sem atualizar o `when`) cai para o `postTime`.
 *
 * **Repetição** — muitos apps repintam a notificação a cada minuto com o mesmo valor:
 *  - leitura com hora igual ou anterior à última aceita: reentrega, descarta — a não ser que o valor tenha mudado
 *    e a notificação seja mais nova (app que não atualiza o `when`): vale o `postTime`;
 *  - valor DIFERENTE do último: aceita se passou ≥ [MIN_GAP_MS] (o `minDiff` de 50 s do GDH);
 *  - valor IGUAL: só depois do intervalo do app menos 30 s (5 min → 4 min 30 s; regras do GDH em
 *    [NotificationAppCatalog.intervalMinutes]). Não depende da "fase" do app, então cobre sozinho o
 *    "modo fora de sincronia" do GDH (depois de um buraco, a primeira leitura sempre passa).
 *
 * **Valor travado** (xDrip+ `isJammed`): mais de [NotificationAppCatalog.jamThreshold] leituras
 * iguais seguidas = o app parou de atualizar e repete o último número; para de gravar até mudar
 * (sem isso, sensor desconectado viraria uma linha reta de leituras "novas"). "LO"/"HI" não têm número
 * para variar, então repetir é o normal numa baixa longa: o limite deles é [MARK_JAM_FACTOR] vezes maior.
 *
 * **Notificação comum × fixa**: só os apps de [NotificationAppCatalog.allowsNonOngoing] valem em
 * notificação comum; e se o app já mostrou uma fixa, as comuns dele passam a ser ignoradas (regra
 * do GDH: a comum, nesse caso, é alerta — "baixa há 20 min" — e não a leitura).
 */
class NotificationReadingGate {

    enum class Verdict { ACCEPT, NOT_ONGOING, REDELIVERED, TOO_SOON, SAME_VALUE_TOO_SOON, JAMMED }

    data class Decision(val verdict: Verdict, val atMs: Long) {
        val accepted: Boolean get() = verdict == Verdict.ACCEPT
    }

    private class PkgState {
        var lastAtMs = 0L
        var lastMgdl = Double.NaN
        var repeats = 0
        var sawOngoing = false
    }

    private val states = HashMap<String, PkgState>()

    @Synchronized
    fun offer(pkg: String, mgdl: Double, whenMs: Long, postTimeMs: Long, nowMs: Long, ongoing: Boolean, marked: Boolean = false): Decision {
        // A última aceita ficou no futuro: o relógio do celular voltou, e tudo o que chega pareceria reentrega antiga.
        states[pkg]?.let { if (it.lastAtMs > nowMs + FUTURE_TOLERANCE_MS) { it.lastAtMs = 0L; it.lastMgdl = Double.NaN; it.repeats = 0 } }
        val st = states.getOrPut(pkg) { PkgState() }
        var at = resolveTimestamp(whenMs, postTimeMs, nowMs)
        // Valor novo numa notificação publicada depois da última aceita, com o `when` parado: vale a hora em que saiu.
        if (st.lastAtMs > 0 && at <= st.lastAtMs && mgdl != st.lastMgdl && postTimeMs in (st.lastAtMs + 1)..nowMs) at = postTimeMs
        if (ongoing) st.sawOngoing = true
        else if (st.sawOngoing || !NotificationAppCatalog.allowsNonOngoing(pkg)) return Decision(Verdict.NOT_ONGOING, at)

        if (st.lastAtMs > 0 && at <= st.lastAtMs) return Decision(Verdict.REDELIVERED, at)
        val gap = if (st.lastAtMs > 0) at - st.lastAtMs else Long.MAX_VALUE
        val same = st.lastMgdl == mgdl
        if (!same && gap < MIN_GAP_MS) return Decision(Verdict.TOO_SOON, at)
        if (same && gap < sameValueGapMs(pkg)) return Decision(Verdict.SAME_VALUE_TOO_SOON, at)
        if (same) {
            if (st.repeats + 1 > NotificationAppCatalog.jamThreshold(pkg) * (if (marked) MARK_JAM_FACTOR else 1)) return Decision(Verdict.JAMMED, at)
            st.repeats++
        } else {
            st.repeats = 0
        }
        st.lastAtMs = at
        st.lastMgdl = mgdl
        return Decision(Verdict.ACCEPT, at)
    }

    /** Esquece tudo (troca de fonte ou de app). */
    @Synchronized
    fun reset() = states.clear()

    companion object {
        /** Nunca duas leituras a menos de 50 s (GDH `minDiff`; o Libre 3 tem leitura por minuto). */
        const val MIN_GAP_MS = 50_000L
        /** `when` mais velho que isso em relação ao `postTime` = `when` esquecido pelo app. */
        const val MAX_WHEN_BEHIND_POST_MS = 15 * 60_000L

        /** 6 repetições a cada 5 min dão 30 min; uma baixa ou alta fora da faixa pode durar bem mais (2 h). */
        const val MARK_JAM_FACTOR = 4

        fun sameValueGapMs(pkg: String): Long =
            maxOf(MIN_GAP_MS, NotificationAppCatalog.intervalMinutes(pkg) * 60_000L - 30_000L)

        fun resolveTimestamp(whenMs: Long, postTimeMs: Long, nowMs: Long): Long {
            val postOk = postTimeMs in 1..nowMs
            if (whenMs in 1..nowMs && (!postOk || whenMs >= postTimeMs - MAX_WHEN_BEHIND_POST_MS)) return whenMs
            if (postOk) return postTimeMs
            return nowMs
        }
    }
}
