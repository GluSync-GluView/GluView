package com.gluview.app.ui.screen.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gluview.app.R
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.repository.AuthRepository
import com.gluview.app.data.repository.CaregiverRepository
import com.gluview.app.data.repository.CloudAccessRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** A tela Conta: nome de exibição, troca de senha e o pedido de liberação da nuvem. */
@HiltViewModel
class AccountSettingsViewModel @Inject constructor(
    private val preferences: AppPreferences,
    private val auth: AuthRepository,
    private val caregivers: CaregiverRepository,
    private val cloudAccess: CloudAccessRepository,
    @ApplicationContext private val context: Context
) : ViewModel() {

    val email: StateFlow<String> = preferences.userEmail.stateIn(viewModelScope, SharingStarted.Eagerly, "")

    // ── Nome de exibição — cadastro já coletava, faltava editar depois. Sem nome, o
    // seguidor via o e-mail do paciente no seletor em vez de um nome (CaregiverLinkViewDto
    // .otherPartyName já prefere nome sobre e-mail; só faltava ter como preencher).
    private val _displayName = MutableStateFlow("")
    val displayName: StateFlow<String> = _displayName.asStateFlow()

    private val _displayNameSaving = MutableStateFlow(false)
    val displayNameSaving: StateFlow<Boolean> = _displayNameSaving.asStateFlow()

    private val _displayNameSaved = MutableStateFlow(false)
    val displayNameSaved: StateFlow<Boolean> = _displayNameSaved.asStateFlow()

    private val _displayNameMessage = MutableStateFlow<String?>(null)
    val displayNameMessage: StateFlow<String?> = _displayNameMessage.asStateFlow()

    /** L6: o nome não carregou — salvar mandaria o campo vazio e apagaria o nome no servidor. */
    private val _displayNameLoadFailed = MutableStateFlow(false)
    val displayNameLoadFailed: StateFlow<Boolean> = _displayNameLoadFailed.asStateFlow()

    init { loadDisplayName() }

    fun loadDisplayName() {
        viewModelScope.launch {
            if (!preferences.localOnlyMode.first()) {
                runCatching { caregivers.me() }
                    .onSuccess { _displayName.value = it.displayName ?: ""; _displayNameLoadFailed.value = false }
                    .onFailure { _displayNameLoadFailed.value = true }
            }
        }
    }

    fun onDisplayNameChange(name: String) { _displayName.value = name; _displayNameSaved.value = false }

    fun saveDisplayName() {
        if (_displayNameLoadFailed.value) return
        viewModelScope.launch {
            _displayNameSaving.value = true
            runCatching { caregivers.updateDisplayName(_displayName.value) }
                .onSuccess { ok ->
                    _displayNameMessage.value = if (ok)
                        context.getString(R.string.settings_display_name_saved)
                    else
                        context.getString(R.string.settings_display_name_error)
                    _displayNameSaved.value = ok
                }
                .onFailure { _displayNameMessage.value = context.getString(R.string.settings_display_name_error) }
            _displayNameSaving.value = false
        }
    }

    fun clearDisplayNameMessage() { _displayNameMessage.value = null }

    // ── Conta — troca de senha (mesmo par forgot/reset que a tela de login já usa; aqui o
    // e-mail já é conhecido, então pula direto pro "enviar código") ───────────────────────────
    private val _passwordCodeSent = MutableStateFlow(false)
    val passwordCodeSent: StateFlow<Boolean> = _passwordCodeSent.asStateFlow()

    private val _passwordCode = MutableStateFlow("")
    val passwordCode: StateFlow<String> = _passwordCode.asStateFlow()

    private val _newAccountPassword = MutableStateFlow("")
    val newAccountPassword: StateFlow<String> = _newAccountPassword.asStateFlow()

    private val _passwordChangeLoading = MutableStateFlow(false)
    val passwordChangeLoading: StateFlow<Boolean> = _passwordChangeLoading.asStateFlow()

    private val _accountMessage = MutableStateFlow<String?>(null)
    val accountMessage: StateFlow<String?> = _accountMessage.asStateFlow()

    // ── ADR-0030 — nuvem e acompanhamento (liberação por pedido) ───────────────
    val cloudSyncState: StateFlow<String> = preferences.cloudSyncState
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    private val _cloudSyncRequesting = MutableStateFlow(false)
    val cloudSyncRequesting: StateFlow<Boolean> = _cloudSyncRequesting.asStateFlow()

    /** Ao abrir a tela: reconsulta se a última consulta tem mais de 1 min (concessão recente aparece). */
    fun refreshCloudSync() {
        viewModelScope.launch { runCatching { cloudAccess.refreshIfStale(maxAgeMs = 60_000L) } }
    }

    fun requestCloudSync() {
        viewModelScope.launch {
            _cloudSyncRequesting.value = true
            val result = cloudAccess.request()
            _accountMessage.value = context.getString(
                if (result.isSuccess) R.string.settings_cloud_requested
                else R.string.settings_cloud_request_error)
            if (result.isFailure) runCatching { cloudAccess.refresh() } // ex.: pedido já existia
            _cloudSyncRequesting.value = false
        }
    }

    fun requestPasswordChangeCode() {
        viewModelScope.launch {
            _passwordChangeLoading.value = true
            val result = auth.forgotPassword(email.value)
            _accountMessage.value = if (result.isSuccess)
                context.getString(R.string.settings_password_code_sent)
            else
                result.exceptionOrNull()?.message ?: context.getString(R.string.settings_password_change_error)
            if (result.isSuccess) _passwordCodeSent.value = true
            _passwordChangeLoading.value = false
        }
    }

    fun onPasswordCodeChange(v: String) { if (v.length <= 6) _passwordCode.value = v }
    fun onNewAccountPasswordChange(v: String) { _newAccountPassword.value = v }

    fun confirmPasswordChange() {
        viewModelScope.launch {
            _passwordChangeLoading.value = true
            val result = auth.resetPassword(email.value, _passwordCode.value, _newAccountPassword.value)
            _accountMessage.value = if (result.isSuccess)
                context.getString(R.string.settings_password_changed)
            else
                result.exceptionOrNull()?.message ?: context.getString(R.string.settings_password_change_error)
            if (result.isSuccess) {
                _passwordCodeSent.value = false
                _passwordCode.value = ""
                _newAccountPassword.value = ""
            }
            _passwordChangeLoading.value = false
        }
    }

    fun cancelPasswordChange() {
        _passwordCodeSent.value = false
        _passwordCode.value = ""
        _newAccountPassword.value = ""
    }

    fun clearAccountMessage() { _accountMessage.value = null }
}
