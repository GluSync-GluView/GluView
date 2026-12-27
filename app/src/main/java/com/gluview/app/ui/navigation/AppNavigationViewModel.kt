package com.gluview.app.ui.navigation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.ui.screen.terms.TERMS_VERSION
import kotlinx.coroutines.flow.combine
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/**
 * Estado global da navegação — se a aba "Sensor" deve aparecer (não existe pra conta
 * seguidor-apenas) e se a aba "AAPS" deve aparecer (só com a integração com o AndroidAPS ligada
 * em Ajustes › AndroidAPS; sem flag do servidor nem pedido de aprovação).
 */
@HiltViewModel
class AppNavigationViewModel @Inject constructor(
    preferences: AppPreferences
) : ViewModel() {
    val isFollowerOnly: StateFlow<Boolean> = preferences.isFollowerOnly
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /**
     * Primeira entrada sem sensor configurado: quem acabou de instalar cai direto no fluxo de
     * configuração em vez de precisar descobrir sozinho, em Ajustes, onde se conecta um sensor.
     *
     * Só vale para quem usa sensor próprio e escolheu uma fonte lida por Bluetooth — conta
     * seguidora e fonte de nuvem não têm sensor para configurar. Assim que existir um sensor
     * salvo, de qualquer marca, deixa de valer e o login segue direto para a Home.
     */
    val needsSensorSetup: StateFlow<Boolean> = combine(
        preferences.isFollowerOnly,
        preferences.dataSource,
        with(preferences) {
            combine(listOf(sibionicsMac, ecoMac, libre2Mac, libre3Serial, accuChekSerial, medLevensohnMac,
                dexcomG6TransmitterId, dexcomG7Code, libreBridgeMac)) { saved -> saved.any(String::isNotBlank) }
        }
    ) { followerOnly, sourceId, hasSensor ->
        val source = DataSourceType.fromId(sourceId)
        // Fontes pelo app (plano 27) não têm MAC: o assistente já termina com elas configuradas.
        !followerOnly && source.usesBluetooth && source.isUsableOnThisDevice && !hasSensor
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Plano 24, P1 — passo "Seu perfil" no primeiro uso: só quem nunca viu o perfil nem pulou o passo. */
    val needsProfileStep: StateFlow<Boolean> = combine(
        preferences.profileWizardDone,
        preferences.profileOpened,
        preferences.isFollowerOnly
    ) { done, opened, follower -> !done && !opened && !follower }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** Falta o aceite dos termos: outra pessoa entrou na conta deste celular. */
    val needsTerms: StateFlow<Boolean> = preferences.termsAcceptedVersion.map { it < TERMS_VERSION }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** Aba "AAPS": aparece quando a pessoa liga a integração com o AndroidAPS em Ajustes. */
    val aapsTabEnabled: StateFlow<Boolean> = preferences.aapsIntegration
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
}
