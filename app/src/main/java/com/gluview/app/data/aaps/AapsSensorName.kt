package com.gluview.app.data.aaps

import com.gluview.app.data.source.DataSourceType

/**
 * Plano 25, L1.1 — o nome do sensor que vai no broadcast do xDrip (`Extras.SourceInfo`).
 *
 * O AndroidAPS só reconhece nomes EXATOS (`SourceSensor.fromString` em
 * `core/data/.../model/SourceSensor.kt`, AAPS 4.0.0, commit `f77abd9`). Antes ia o nome da fonte no
 * GluView ("FreeStyle Libre 2 Plus") e o AAPS classificava tudo como `Unknown`, ou seja, sensor sem
 * filtragem avançada e com a checagem de linha reta ligada.
 *
 * Regra: dizer qual é o sensor REAL, como o Juggluco faz, e deixar o AAPS decidir pelas regras dele
 * quem é "confiável" (Libre 2/3 e Dexcom sim, o resto não). Nada aqui afrouxa essas regras:
 * - a nuvem (GluSync, seguidor) vai como `Unknown` — pode repetir valor e chega atrasada;
 * - fabricante sem nome conhecido no AAPS também vai como `Unknown`.
 */
object AapsSensorName {
    const val UNKNOWN = "Unknown"

    fun of(source: DataSourceType): String = when (source) {
        DataSourceType.LIBRE2_PLUS -> "Libre2 Native"
        DataSourceType.LIBRE3 -> "Libre3"
        DataSourceType.DEXCOM_G6 -> "G6 Native"
        // O G7 do GluView lê junto com o app oficial (modo companheiro); o AAPS aceita "G7".
        DataSourceType.DEXCOM_G7 -> "G7"
        DataSourceType.SIBIONICS_NACIONAL, DataSourceType.SIBIONICS_CHINES -> "GS1Sb"
        DataSourceType.SIBIONICS_GS3 -> "GS3"
        // Ainda não entrega glicemia; o nome fica para quando o algoritmo for confirmado.
        DataSourceType.SIBIONICS_GS1_ECO -> UNKNOWN
        DataSourceType.ACCU_CHEK_SMARTGUIDE -> "AccuChek"
        // Leitores de Libre 1: nomes que o AAPS conhece como Libre 1 (sem filtragem avançada).
        DataSourceType.LIBRE_BRIDGE_MIAOMIAO -> "Tomato"
        DataSourceType.LIBRE_BRIDGE_BUBBLE -> "Bubble"
        DataSourceType.LIBRE_BRIDGE_ATOM -> "Atom"
        // Fabricante do Smart 2.0 ainda não confirmado contra a lista do AAPS.
        DataSourceType.MEDLEVENSOHN_SMART2 -> UNKNOWN
        DataSourceType.GLUSYNC -> UNKNOWN
        // Plano 27, bloco A: número lido da notificação/broadcast de outro app — pode repetir valor e
        // não diz o sensor; nunca vai como sensor confiável para a alça.
        DataSourceType.NOTIFICATION_APP, DataSourceType.XDRIP_BROADCAST_IN -> UNKNOWN
        // Sem "else": fonte nova no GluView obriga a decidir aqui o nome para o AAPS.
    }
}
