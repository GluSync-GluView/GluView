package com.gluview.app.data.sibionics

import com.gluview.app.data.source.DataSourceType
import java.util.concurrent.TimeUnit

/** Quando o [SibionicsBleSource] tenta de novo depois de uma queda. Preso por SibionicsReconnectTest. */
internal object SibionicsReconnectPolicy {

    /** Uma tentativa por minuto, sem parar: o sensor continua medindo e volta a ficar ao alcance horas depois. */
    val EVERY_MS: Long = TimeUnit.MINUTES.toMillis(1)

    /** Até o aviso de que o sensor não voltou: cerca de 1 h, contando os [HANDSHAKE_MS] de cada tentativa. */
    val SCHEDULE_MS: List<Long> = List(45) { EVERY_MS }

    const val HANDSHAKE_MS = 20_000L

    /**
     * Nestas o app larga a espera do Android e tenta na hora; nas outras só confere que ela continua aberta. A espera
     * gasta menos e funciona com o celular dormindo, mas em alguns aparelhos não vê o sensor que está ali.
     */
    const val CONNECT_NOW_EVERY_ATTEMPTS = 5

    fun connectsNowAt(attempt: Int): Boolean = attempt == 1 || attempt % CONNECT_NOW_EVERY_ATTEMPTS == 0

    /**
     * Tentativas de reconexão no endereço memorizado antes de procurar o sensor pela
     * IDENTIDADE da embalagem. Cobre os primeiros minutos: falha rápida por sensor
     * longe/Bluetooth ocupado se resolve sozinha nesse intervalo, sem custo de scan.
     * Passando disso, o endereço memorizado provavelmente não é mais o sensor certo — e aí
     * reescanear é o que devolve o app ao sensor correto sem intervenção do usuário.
     */
    const val RESCAN_AFTER_ATTEMPTS = 5

    /** Depois da primeira, procura de novo de tempos em tempos (a busca gasta mais bateria). */
    const val RESCAN_EVERY_ATTEMPTS = 20

    fun rescansAt(attempt: Int): Boolean = attempt == RESCAN_AFTER_ATTEMPTS || attempt % RESCAN_EVERY_ATTEMPTS == 0

    /** Só o chinês procura de novo pela caixa: é a família cuja regra de nome foi confirmada. */
    fun rescansByBox(type: DataSourceType?): Boolean = type == DataSourceType.SIBIONICS_CHINES
}
