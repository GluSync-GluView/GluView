package com.gluview.app.data.sibionics

import com.gluview.app.data.source.DataSourceType
import java.util.concurrent.TimeUnit

/** Quando o [SibionicsBleSource] tenta de novo depois de uma queda. Preso por SibionicsReconnectTest. */
internal object SibionicsReconnectPolicy {

    /**
     * Grade de reconexão:
     *   5 × 1 min + 3 × 5 min + 4 × 10 min = 12 tentativas em ~60 min.
     * Cada tentativa tem [HANDSHAKE_MS] para o handshake GATT antes da próxima espera.
     */
    val SCHEDULE_MS: List<Long> = buildList {
        repeat(5) { add(TimeUnit.MINUTES.toMillis(1)) }
        repeat(3) { add(TimeUnit.MINUTES.toMillis(5)) }
        repeat(4) { add(TimeUnit.MINUTES.toMillis(10)) }
    }

    const val HANDSHAKE_MS = 20_000L

    /**
     * Tentativas de reconexão no endereço memorizado antes de procurar o sensor pela
     * IDENTIDADE da embalagem. Cobre a fase 1 do backoff (5 × 1 min): falha rápida por sensor
     * longe/Bluetooth ocupado se resolve sozinha nesse intervalo, sem custo de scan.
     * Passando disso, o endereço memorizado provavelmente não é mais o sensor certo — e aí
     * reescanear é o que devolve o app ao sensor correto sem intervenção do usuário.
     */
    const val RESCAN_AFTER_ATTEMPTS = 5

    /** Só o chinês procura de novo pela caixa: é a família cuja regra de nome foi confirmada. */
    fun rescansByBox(type: DataSourceType?): Boolean = type == DataSourceType.SIBIONICS_CHINES
}
