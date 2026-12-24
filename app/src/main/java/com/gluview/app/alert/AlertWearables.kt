package com.gluview.app.alert

import com.gluview.app.wearables.hub.WearablesHub
import com.gluview.wearables.core.WearableAlertKind
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.SharedFlow

/**
 * O que o motor de alertas usa das pulseiras e relógios. No app é o [WearablesHub]; separado dele para
 * os testes do [AlertManager] não precisarem de nenhum aparelho.
 */
interface AlertWearables {
    /** Minutos de soneca pedidos no pulso. */
    val snoozeRequests: SharedFlow<Int>

    /** [alsoAs]: outro tipo que também descreve o alerta; vale quando [kind] está desligado no aparelho. */
    fun alert(kind: WearableAlertKind, title: String, body: String, alsoAs: WearableAlertKind? = null)
    fun silenceUntil(untilMs: Long)
    fun clearSilence()
}

@Module
@InstallIn(SingletonComponent::class)
abstract class AlertWearablesModule {
    @Binds abstract fun bind(hub: WearablesHub): AlertWearables
}
