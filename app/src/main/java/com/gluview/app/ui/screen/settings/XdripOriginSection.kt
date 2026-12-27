package com.gluview.app.ui.screen.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gluview.app.R
import com.gluview.app.data.broadcast.XdripOrigin
import com.gluview.app.data.broadcast.XdripOriginState
import com.gluview.app.ui.components.kit.GluCallout
import com.gluview.app.ui.components.kit.GluCard
import com.gluview.app.ui.components.kit.GluSection
import com.gluview.app.ui.components.kit.RadioRow
import com.gluview.app.ui.components.kit.Tone
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** [apps]: os que podem ser escolhidos, pacote e nome. */
internal data class XdripOriginUi(val apps: List<Pair<String, String>> = emptyList(), val state: XdripOriginState = XdripOriginState())

@HiltViewModel
class XdripOriginViewModel @Inject constructor(private val origin: XdripOrigin) : ViewModel() {
    private val apps = MutableStateFlow<List<Pair<String, String>>>(emptyList())
    internal val ui: StateFlow<XdripOriginUi> = combine(apps, origin.state) { installed, state -> XdripOriginUi(installed, state) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), XdripOriginUi())

    fun refresh() { apps.value = origin.installedSenders() }
    fun choose(app: String) { viewModelScope.launch { origin.choose(app) } }
    fun confirmChange() { viewModelScope.launch { origin.confirmChange() } }
}

/** Fonte "broadcast do xDrip+": de qual app a glicemia vem. Sem isso ela aparece e alarma, mas não entra em dose. */
@Composable
internal fun XdripOriginSection(ui: XdripOriginUi, onChoose: (String) -> Unit, onConfirmChange: () -> Unit) {
    val s = ui.state
    GluSection(stringResource(R.string.xdrip_origin_title), description = stringResource(R.string.xdrip_origin_desc)) {
        if (s.app.isBlank()) GluCallout(stringResource(R.string.xdrip_origin_missing), tone = Tone.Warning)
        if (s.changedTo.isNotBlank()) {
            GluCallout(stringResource(R.string.xdrip_origin_changed, s.declared, s.changedTo), tone = Tone.Warning,
                actionLabel = stringResource(R.string.xdrip_origin_confirm), onAction = onConfirmChange)
        }
        GluCard {
            if (ui.apps.isEmpty()) {
                Text(stringResource(R.string.xdrip_origin_none), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            ui.apps.forEach { (pkg, label) ->
                RadioRow(label, pkg == s.app, { onChoose(pkg) },
                    description = if (pkg == s.app && s.declared.isNotBlank()) stringResource(R.string.xdrip_origin_declared, s.declared) else null)
            }
        }
    }
}
