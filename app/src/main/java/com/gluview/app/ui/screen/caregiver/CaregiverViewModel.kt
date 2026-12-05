package com.gluview.app.ui.screen.caregiver

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gluview.app.R
import com.gluview.app.util.UiText
import com.gluview.app.util.toUiText
import com.gluview.app.data.remote.dto.CaregiverLinkViewDto
import com.gluview.app.data.repository.CaregiverRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Um vínculo já classificado do ponto de vista do usuário logado. */
data class CaregiverItem(
    val link: CaregiverLinkViewDto,
    val otherName: String,   // nome/e-mail da outra ponta
    val patientId: String,
    val iAmFollower: Boolean
)

data class CaregiverUiState(
    val loading: Boolean = true,
    val error: UiText? = null,
    val message: UiText? = null,
    val invitesReceived: List<CaregiverItem> = emptyList(),
    val invitesSent: List<CaregiverItem> = emptyList(),
    val following: List<CaregiverItem> = emptyList(),  // pacientes que sigo (accepted)
    val followers: List<CaregiverItem> = emptyList()   // quem me segue (accepted)
)

@HiltViewModel
class CaregiverViewModel @Inject constructor(
    private val repo: CaregiverRepository
) : ViewModel() {

    private val _ui = MutableStateFlow(CaregiverUiState())
    val ui: StateFlow<CaregiverUiState> = _ui.asStateFlow()

    init { refresh() }

    fun refresh() {
        viewModelScope.launch {
            _ui.update { it.copy(loading = true, error = null) }
            runCatching {
                val myId = repo.me().id
                val links = repo.links()
                myId to links
            }.onSuccess { (myId, links) ->
                val received = mutableListOf<CaregiverItem>()
                val sent = mutableListOf<CaregiverItem>()
                val following = mutableListOf<CaregiverItem>()
                val followers = mutableListOf<CaregiverItem>()
                for (l in links) {
                    val iAmFollower = l.iAmFollower(myId)
                    val item = CaregiverItem(l, l.otherPartyName(myId), l.patientId, iAmFollower)
                    when (l.status) {
                        "accepted" -> if (iAmFollower) following += item else followers += item
                        "pending"  -> if (l.initiatedBy == myId) sent += item else received += item
                        else -> {} // rejected/revoked: oculto
                    }
                }
                _ui.update {
                    it.copy(
                        loading = false,
                        invitesReceived = received,
                        invitesSent = sent,
                        following = following,
                        followers = followers
                    )
                }
            }.onFailure { e ->
                _ui.update { it.copy(loading = false, error = friendly(e)) }
            }
        }
    }

    fun invite(email: String, asFollower: Boolean) {
        viewModelScope.launch {
            runCatching { repo.invite(email, if (asFollower) "follower" else "patient") }
                .onSuccess {
                    _ui.update { it.copy(message = UiText.Res(R.string.caregiver_msg_invite_sent)) }
                    refresh()
                }
                .onFailure { e -> _ui.update { it.copy(message = UiText.Res(R.string.caregiver_msg_invite_failed, friendly(e))) } }
        }
    }

    fun respond(linkId: String, accept: Boolean) {
        viewModelScope.launch {
            runCatching { repo.respond(linkId, accept) }
                .onSuccess {
                    _ui.update {
                        it.copy(message = UiText.Res(if (accept) R.string.caregiver_msg_accepted else R.string.caregiver_msg_declined))
                    }
                    refresh()
                }
                .onFailure { e -> _ui.update { it.copy(message = friendly(e)) } }
        }
    }

    fun revoke(linkId: String) {
        viewModelScope.launch {
            runCatching { repo.revoke(linkId) }
                .onSuccess {
                    _ui.update { it.copy(message = UiText.Res(R.string.caregiver_msg_access_removed)) }
                    refresh()
                }
                .onFailure { e -> _ui.update { it.copy(message = friendly(e)) } }
        }
    }

    fun clearMessage() = _ui.update { it.copy(message = null) }

    // O corpo do erro só pode ser lido uma vez: lido aqui, serve à regra do ADR-0030 e ao motivo do servidor.
    private fun friendly(e: Throwable): UiText {
        val http = e as? retrofit2.HttpException
        val body = runCatching { http?.response()?.errorBody()?.string() }.getOrNull()
        val code = http?.code()
        return when {
            // ADR-0030 — convite novo exige o acompanhamento liberado para o PACIENTE do vínculo.
            code == 403 && body?.contains("feature_not_entitled") == true -> UiText.Res(R.string.caregiver_follow_not_entitled)
            code == 401 || code == 403 || e.message?.contains("401") == true || e.message?.contains("403") == true ->
                UiText.Res(R.string.caregiver_need_login)
            else -> body?.let { runCatching { org.json.JSONObject(it).optString("erro").ifBlank { null } }.getOrNull() }
                ?.let { UiText.Raw(it) } ?: e.toUiText()
        }
    }
}
