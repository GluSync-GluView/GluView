package com.gluview.app.data.dexcom

import com.gluview.app.domain.model.SensorRangeMark

/**
 * O que os transmissores da Dexcom conseguem medir. Abaixo de 40 e acima de 400 eles mandam um número de
 * aviso (39 e 401), que o app oficial mostra como "LOW" e "HIGH".
 */
internal object DexcomRange {
    val MEASURABLE = 40..400
    fun markOf(mgdl: Int): SensorRangeMark? = SensorRangeMark.outside(mgdl, MEASURABLE)
}
