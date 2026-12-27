package com.gluview.wear

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import com.gluview.wear.contract.SnapshotSource
import com.gluview.wear.data.CloudFetcher
import com.gluview.wear.data.SnapshotStore
import com.gluview.wear.ui.Display
import com.gluview.wear.watchface.FacePusher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Tela do GluView no relógio (Fase 7): valor, seta/variação, hora da medição, minigráfico, origem
 * e "Sincronizar agora" (plano B na nuvem). Sem leitura ainda: pede para abrir o app no celular.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Plano 21, F7.1: sem esta permissão (Wear OS 4+), o alerta do celular só vibra, sem notificação.
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 71)
        }
        setContent { MaterialTheme { GlucoseScreen() } }
    }

    companion object {
        fun pendingIntent(context: Context): PendingIntent = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }
}

@Composable
private fun GlucoseScreen() {
    val context = LocalContext.current
    val snapshot by SnapshotStore.state(context).collectAsState()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var syncMessage by remember { mutableStateOf<String?>(null) }
    var syncing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // Plano 16 (W3): visor do GluView instalado mas não ativo → oferece "Usar". A permissão de
    // ativar só pode ser pedida uma vez; negada, a tela ensina o caminho manual no seletor.
    var faceInactive by remember { mutableStateOf(false) }
    var faceMessage by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { faceInactive = FacePusher.installedButInactive(context) }
    val askActivate = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        FacePusher.markActivationAsked(context)
        scope.launch {
            val ok = granted && FacePusher.activate(context)
            faceInactive = !ok
            faceMessage = context.getString(if (ok) R.string.face_activated else R.string.face_manual)
        }
    }

    // Registro do diário que ficou para trás: confere ao abrir.
    LaunchedEffect(Unit) { runCatching { com.gluview.wear.data.DiaryStore.reconcile(context) } }

    // Relógio da tela: reavalia a idade a cada 30 s (o valor vira "--" sem precisar de leitura nova).
    LaunchedEffect(Unit) { while (true) { delay(30_000); now = System.currentTimeMillis() } }

    val graph = remember(snapshot?.measuredAtMs, snapshot?.owner) { SnapshotStore.graphBitmap(context) }
    val s = snapshot
    val stale = s == null || s.isStale(now)

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (s == null) {
            Text(stringResource(R.string.no_data), textAlign = TextAlign.Center, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.no_data_detail), textAlign = TextAlign.Center, fontSize = 12.sp, color = Color(Display.COLOR_TEXT_DIM))
        } else {
            s.subject?.let {
                Text(it, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(s.displayValue(now), fontSize = 48.sp, fontWeight = FontWeight.Bold, color = Color(Display.zoneColor(s, now)))
            Text(
                if (stale) stringResource(R.string.stale)
                else listOf(s.arrow(now), s.deltaText(now), Display.unitLabel(s)).filter { it.isNotEmpty() }.joinToString("  "),
                fontSize = 16.sp, color = if (stale) Color(Display.COLOR_STALE) else Color.White,
            )
            if (!stale && graph != null) {
                Image(graph.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxWidth().height(64.dp))
            }
            val source = stringResource(if (s.source == SnapshotSource.CLOUD) R.string.via_cloud else R.string.via_phone)
            Text("${stringResource(R.string.measured_at, Display.measuredTime(s))} · $source",
                fontSize = 12.sp, color = Color(Display.COLOR_TEXT_DIM))
        }

        // Avisos do próprio relógio (ligados no celular): dizer que estão valendo, ou por que não.
        val own = remember(now) { com.gluview.wear.data.WatchAlarms.status(context, now) }
        if (own != null) Text(stringResource(own), fontSize = 11.sp, textAlign = TextAlign.Center, color = Color(Display.COLOR_TEXT_DIM))

        // Plano 17, Fase 4 — registrar no diário e o resumo de hoje.
        Chip(
            onClick = { context.startActivity(LogActivity.intent(context)) },
            label = { ChipLabel(stringResource(R.string.log_title)) },
            colors = ChipDefaults.primaryChipColors(),
            modifier = Modifier.padding(top = 6.dp),
        )
        TodaySection(now)

        if (faceInactive) {
            Chip(
                onClick = {
                    if (FacePusher.activationAsked(context)) {
                        scope.launch {
                            val ok = FacePusher.activate(context)
                            faceInactive = !ok
                            faceMessage = context.getString(if (ok) R.string.face_activated else R.string.face_manual)
                        }
                    } else askActivate.launch("com.google.wear.permission.SET_PUSHED_WATCH_FACE_AS_ACTIVE")
                },
                label = { ChipLabel(stringResource(R.string.face_use)) },
                colors = ChipDefaults.primaryChipColors(),
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        faceMessage?.let { Text(it, fontSize = 11.sp, textAlign = TextAlign.Center, color = Color(Display.COLOR_TEXT_DIM)) }

        Chip(
            onClick = {
                if (syncing) return@Chip
                syncing = true
                scope.launch {
                    syncMessage = when (CloudFetcher.fetch(context)) {
                        CloudFetcher.Result.Updated, CloudFetcher.Result.NotNewer -> context.getString(R.string.sync_ok)
                        CloudFetcher.Result.NoToken -> context.getString(R.string.sync_no_token)
                        is CloudFetcher.Result.Failed -> context.getString(R.string.sync_failed)
                    }
                    now = System.currentTimeMillis()
                    syncing = false
                }
            },
            label = { ChipLabel(stringResource(if (syncing) R.string.syncing else R.string.sync_now)) },
            colors = ChipDefaults.secondaryChipColors(),
            modifier = Modifier.padding(top = 6.dp),
        )
        syncMessage?.let { Text(it, fontSize = 11.sp, textAlign = TextAlign.Center, color = Color(Display.COLOR_TEXT_DIM)) }
        Text(stringResource(R.string.not_medical), fontSize = 10.sp, color = Color(Display.COLOR_TEXT_DIM))
    }
}

/**
 * Rótulo de botão centralizado e com no máximo 2 linhas: com fonte grande (acessibilidade) e textos
 * em português o rótulo quebrava alinhado à esquerda, fora do padrão da tela redonda (Fase 10).
 */
@Composable
private fun ChipLabel(text: String) {
    Text(text, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
}

/** "Hoje" (plano 17, F4.3): totais do diário, próximo lembrete, avisos e o que espera o celular. */
@Composable
private fun TodaySection(now: Long) {
    val context = LocalContext.current
    val day by com.gluview.wear.data.DiaryStore.day(context).collectAsState()
    val logs by com.gluview.wear.data.DiaryStore.pending(context).collectAsState()
    val scope = rememberCoroutineScope()
    val d = day?.takeIf { com.gluview.wear.contract.WearDayInfo.isFromToday(it, now) }
    val dim = Color(Display.COLOR_TEXT_DIM)
    Text(stringResource(R.string.today), fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
    val fmt = java.text.DecimalFormat("0.#")
    val time = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT)
    if (d == null) {
        // Sem resumo de hoje não se sabe o total: "0 g · 0 U" diria que a pessoa não aplicou nada.
        Text(stringResource(R.string.today_no_data), fontSize = 12.sp, textAlign = TextAlign.Center)
    } else {
        Text(
            stringResource(R.string.today_totals, fmt.format(d.carbsG), fmt.format(d.rapidU), fmt.format(d.basalU)),
            fontSize = 12.sp, textAlign = TextAlign.Center
        )
        Text(stringResource(R.string.today_updated_at, time.format(java.util.Date(d.updatedAtMs))), fontSize = 11.sp, color = dim, textAlign = TextAlign.Center)
        Text(
            if (d.nextReminderAtMs > now) stringResource(R.string.next_reminder_at, time.format(java.util.Date(d.nextReminderAtMs)), d.nextReminderTitle)
            else stringResource(R.string.no_reminder),
            fontSize = 11.sp, color = dim, textAlign = TextAlign.Center
        )
    }
    logs.filter { it.refused }.forEach { log ->
        val whenAt = log.entry?.let { java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(it.occurredAtMs)) }
        Text(if (whenAt == null) stringResource(R.string.log_refused) else stringResource(R.string.log_refused_at, whenAt),
            fontSize = 11.sp, color = Color(Display.COLOR_WARNING), textAlign = TextAlign.Center)
        Chip(onClick = { scope.launch { com.gluview.wear.data.DiaryStore.dismissRefused(context, log.uuid) } },
            label = { ChipLabel(stringResource(R.string.log_understood)) }, colors = ChipDefaults.secondaryChipColors())
    }
    val pending = logs.count { !it.refused }
    if (pending > 0) Text(stringResource(R.string.pending_phone, pending), fontSize = 11.sp, color = Color(Display.COLOR_STALE), textAlign = TextAlign.Center)
    d?.notices?.take(3)?.forEach { Text(it, fontSize = 11.sp, color = dim, textAlign = TextAlign.Center) }
}
