package com.gluview.app.ui.screen.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.repository.DebugRepository
import com.gluview.app.util.JwtClaims
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Gerador de dados sintéticos, só para a conta de administrador. */
@HiltViewModel
class AdminDataViewModel @Inject constructor(
    preferences: AppPreferences,
    private val debugRepository: DebugRepository
) : ViewModel() {

    // isAdmin lê a claim "admin" do access token já salvo (a mesma que o servidor exige nas rotas
    // de admin) — sem chamada de rede extra e sem e-mail fixo no código público.
    val isAdmin: StateFlow<Boolean> = preferences.accessToken
        .map { JwtClaims.isAdmin(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    private val _debugSeedEnabled = MutableStateFlow(false)
    val debugSeedEnabled: StateFlow<Boolean> = _debugSeedEnabled.asStateFlow()

    private val _debugBusy = MutableStateFlow(false)
    val debugBusy: StateFlow<Boolean> = _debugBusy.asStateFlow()

    private val _debugMessage = MutableStateFlow<String?>(null)
    val debugMessage: StateFlow<String?> = _debugMessage.asStateFlow()

    /** Chamado pela tela ao entrar (se admin) — reflete o interruptor com o estado real do servidor. */
    fun refreshDebugStatus() {
        viewModelScope.launch {
            runCatching { debugRepository.isContinuousEnabled() }
                .onSuccess { _debugSeedEnabled.value = it }
        }
    }

    fun onDebugBackfillClick() {
        viewModelScope.launch {
            _debugBusy.value = true
            runCatching { debugRepository.backfillToday() }
                .onSuccess { count -> _debugMessage.value = "Geradas $count leituras de hoje." }
                .onFailure { e -> _debugMessage.value = "Erro: ${e.message}" }
            _debugBusy.value = false
        }
    }

    fun onDebugSeedToggle(enabled: Boolean) {
        viewModelScope.launch {
            _debugBusy.value = true
            runCatching { debugRepository.setContinuousEnabled(enabled) }
                .onSuccess { _debugSeedEnabled.value = enabled }
                .onFailure { e -> _debugMessage.value = "Erro: ${e.message}" }
            _debugBusy.value = false
        }
    }

    fun clearDebugMessage() { _debugMessage.value = null }
}
