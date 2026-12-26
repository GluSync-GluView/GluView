package com.gluview.app.data.aaps.clientcontrol

import com.gluview.app.BuildConfig
import com.gluview.app.demo.DemoMode

/**
 * Plano 25, L1.10 — o GluView como cliente pareado do AndroidAPS existe neste build?
 *
 * Ligado para todos desde a 1.8.0, depois do teste contra um AAPS de verdade (ele grava carbo e
 * insulina no AAPS: um erro aqui pode contar a dose duas vezes). Nunca na demonstração (P5).
 */
object AapsClientControl {
    val available: Boolean get() = BuildConfig.AAPS_CLIENT_CONTROL && !DemoMode.active
}
