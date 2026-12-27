package com.gluview.app.ui.screen.account

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gluview.app.R
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.datastore.OwnerItem
import com.gluview.app.data.repository.AccountHandover
import com.gluview.app.ui.components.kit.CheckboxRow
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class AccountHandoverViewModel @Inject constructor(
    preferences: AppPreferences,
    private val handover: AccountHandover
) : ViewModel() {
    /** Só com alguém na conta: entre sair e entrar não há para quem perguntar. */
    val question: StateFlow<AppPreferences.PreviousOwnerItems?> =
        combine(preferences.previousOwner, preferences.userEmail) { previous, email ->
            previous?.takeIf { email.isNotEmpty() && !email.equals(it.email, ignoreCase = true) }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun answer(keep: Set<OwnerItem>) { viewModelScope.launch { handover.settle(keep) } }
}

@StringRes
private fun OwnerItem.label(): Int = when (this) {
    OwnerItem.DEXCOM_SHARE -> R.string.handover_dexcom
    OwnerItem.NIGHTSCOUT -> R.string.own_ns_title
    OwnerItem.IFTTT -> R.string.alertsettings_ifttt_section
    OwnerItem.BROADCAST -> R.string.local_broadcast_section
    OwnerItem.AAPS -> R.string.aaps_switch
    OwnerItem.HEALTH_CONNECT -> R.string.hc_title
    OwnerItem.MIRROR -> R.string.handover_mirror
    OwnerItem.CALCULATOR -> R.string.handover_calculator
    OwnerItem.PROFILE -> R.string.handover_profile
}

/**
 * Outra pessoa entrou na conta deste celular: os envios, o perfil e a calculadora da anterior já estão desligados, e
 * aqui ela escolhe o que manter. Montado uma vez, na raiz do app.
 */
@Composable
fun AccountHandoverHost(vm: AccountHandoverViewModel = hiltViewModel()) {
    val question by vm.question.collectAsState()
    // "Decidir depois" vale até o app abrir de novo; enquanto isso, tudo continua desligado.
    var later by rememberSaveable { mutableStateOf(false) }
    question?.takeIf { !later }?.let { q -> AccountHandoverDialog(q.email, q.items, vm::answer, onLater = { later = true }) }
}

@Composable
internal fun AccountHandoverDialog(email: String, items: Set<OwnerItem>, onAnswer: (Set<OwnerItem>) -> Unit, onLater: () -> Unit) {
    var keep by remember(items) { mutableStateOf(emptySet<OwnerItem>()) }
    AlertDialog(
        onDismissRequest = onLater,
        title = { Text(stringResource(R.string.handover_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.handover_body, email), style = MaterialTheme.typography.bodyMedium)
                items.sorted().forEach { item ->
                    CheckboxRow(stringResource(item.label()), item in keep, { on -> keep = if (on) keep + item else keep - item })
                }
                Text(stringResource(R.string.handover_forget), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(onClick = { onAnswer(keep) }) {
                Text(stringResource(if (keep.isEmpty()) R.string.handover_none else R.string.handover_keep))
            }
        },
        dismissButton = { TextButton(onClick = onLater) { Text(stringResource(R.string.aaps_send_later)) } }
    )
}
