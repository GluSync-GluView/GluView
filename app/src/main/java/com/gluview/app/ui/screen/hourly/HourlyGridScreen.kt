package com.gluview.app.ui.screen.hourly

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.gluview.app.R
import com.gluview.app.ui.components.kit.GluCallout
import com.gluview.app.ui.components.kit.GluCard
import com.gluview.app.ui.components.kit.Page
import com.gluview.app.ui.components.kit.Tone
import com.gluview.app.ui.theme.Spacing
import com.gluview.app.util.monthLabel
import java.time.YearMonth

@Composable
fun HourlyGridScreen(onBack: () -> Unit, vm: HourlyGridViewModel = hiltViewModel()) {
    val state by vm.ui.collectAsState()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.exportMsg) {
        state.exportMsg?.let { snackbar.showSnackbar(context.getString(it)); vm.clearExportMsg() }
    }
    HourlyGridContent(state, vm::onFrom, vm::onTo, vm::onPatientName, vm::exportPdf, onBack, snackbar)
}

/**
 * 1.8.3 — Glicemias por horário: período de 1 a 12 meses, nome do paciente e "Exportar PDF".
 * O PDF tem uma folha A4 por mês, com todos os dias; horário sem leitura fica em branco.
 */
@Composable
internal fun HourlyGridContent(
    state: HourlyGridUiState,
    onFrom: (YearMonth) -> Unit,
    onTo: (YearMonth) -> Unit,
    onPatientName: (String) -> Unit,
    onExportPdf: () -> Unit,
    onBack: () -> Unit,
    snackbarHostState: SnackbarHostState? = null
) {
    Page(title = stringResource(R.string.hourly_title), onBack = onBack, snackbarHostState = snackbarHostState) {
        Text(stringResource(R.string.hourly_intro), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (state.followerOnly) GluCallout(stringResource(R.string.hourly_follower_note), tone = Tone.Info)

        GluCard {
            // Um embaixo do outro: lado a lado o nome do mês cortava ("Setembro 2…").
            MonthDropdown(stringResource(R.string.hourly_from), state.from, onFrom, Modifier.fillMaxWidth())
            MonthDropdown(stringResource(R.string.hourly_to), state.to, onTo, Modifier.fillMaxWidth())
            val n = state.months.size
            Text(pluralStringResource(R.plurals.hourly_months_pages, n, n), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(
                value = state.patientName,
                onValueChange = onPatientName,
                label = { Text(stringResource(R.string.hourly_patient_name)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (state.adjusted) GluCallout(stringResource(R.string.hourly_max_note), tone = Tone.Info)

        Button(onClick = onExportPdf, enabled = !state.exporting, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
                if (state.exporting) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = LocalContentColor.current)
                Text(stringResource(R.string.hourly_export_pdf))
            }
        }
        GluCallout(stringResource(R.string.hourly_disclaimer), tone = Tone.Neutral)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MonthDropdown(label: String, selected: YearMonth, onSelect: (YearMonth) -> Unit, modifier: Modifier) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }, modifier = modifier) {
        OutlinedTextField(
            value = monthLabel(selected),
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth()
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            HourlyGridViewModel.selectableMonths().forEach { m ->
                DropdownMenuItem(text = { Text(monthLabel(m)) }, onClick = { onSelect(m); expanded = false })
            }
        }
    }
}
