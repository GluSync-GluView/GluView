package com.gluview.app.data.notificationsource

import com.gluview.app.BuildConfig
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.repository.CloudUpload
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.data.source.GlucoseSource
import com.gluview.app.util.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Plano 27, bloco A — fonte "App oficial do sensor": a glicemia vem da notificação fixa do app do
 * fabricante (Dexcom, CamAPS, Libre, Eversense, AiDEX…), lida por [GluNotificationListener].
 *
 * O leitor de notificações é ligado pelo Android, não por nós: ele recebe sempre, e esta fonte
 * decide se aproveita. Só age com a fonte [DataSourceType.NOTIFICATION_APP] escolhida e só com o app
 * escolhido no assistente; com outra fonte, ignora (registra uma vez no log). A decisão lê as
 * preferências (e não um sinal de start/stop), porque o leitor pode ser religado pelo sistema antes
 * de o serviço do GluView subir — a leitura não se perde, vai para o histórico.
 *
 * Sem histórico: a notificação só mostra o agora. Buraco (celular desligado, app parado) fica buraco.
 * Os alertas do app oficial continuam valendo; os do GluView passam a valer também.
 */
@Singleton
class NotificationAppSource @Inject constructor(
    private val preferences: AppPreferences,
    private val writer: AppBridgeWriter,
    private val status: AppBridgeStatusHolder,
    private val appLogger: AppLogger
) : GlucoseSource {

    /** O que o leitor tirou de uma notificação (textos na ordem do [NotificationGlucoseParser]). */
    data class Event(
        val pkg: String,
        val texts: List<String?>,
        val whenMs: Long,
        val postTimeMs: Long,
        val ongoing: Boolean
    )

    private val gate = NotificationReadingGate()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val loggedOnce = ConcurrentHashMap.newKeySet<String>()

    override fun start(type: DataSourceType) {
        gate.reset(); writer.reset(); loggedOnce.clear()
        appLogger.usage(LOG, "Fonte pela notificação do app oficial ligada")
    }

    override fun stop() {
        gate.reset(); writer.reset()
    }

    override suspend fun onWallClockJump(jumpMs: Long) { gate.reset(); writer.onWallClockJump(jumpMs) }

    fun onNotification(event: Event) {
        scope.launch {
            runCatching { handle(event, System.currentTimeMillis()) }
                .onFailure { appLogger.error(LOG, "Falha ao ler a notificação", mapOf("app" to event.pkg, "erro" to (it.message ?: ""))) }
        }
    }

    internal suspend fun handle(event: Event, nowMs: Long) {
        if (com.gluview.app.demo.DemoMode.active) return // Plano 24, P5: nada de fora entra na demonstração.
        val allowShell = BuildConfig.NOTIFICATION_SHELL_TEST
        if (!NotificationAppCatalog.isKnown(event.pkg, allowShell)) return
        val source = DataSourceType.fromId(preferences.dataSource.first())
        if (source != DataSourceType.NOTIFICATION_APP) {
            if (loggedOnce.add("fonte:${event.pkg}")) {
                appLogger.usage(LOG, "Notificação de app de sensor ignorada: outra fonte escolhida",
                    mapOf("app" to event.pkg, "fonte" to source.id))
            }
            return
        }
        val chosen = preferences.notificationAppPackage.first()
        val isShell = allowShell && event.pkg == NotificationAppCatalog.SHELL_PACKAGE
        if (event.pkg != chosen && !isShell) {
            if (loggedOnce.add("outro:${event.pkg}")) {
                appLogger.usage(LOG, "Notificação de outro app de sensor ignorada", mapOf("app" to event.pkg, "escolhido" to chosen))
            }
            return
        }
        status.onNotification(event.pkg, nowMs)
        val parsed = NotificationGlucoseParser.parse(event.texts, NotificationAppCatalog.unitHint(event.pkg))
        if (parsed == null) {
            status.onProblem(AppBridgeProblem.NO_VALUE)
            if (loggedOnce.add("semvalor:${event.pkg}")) {
                // Só a contagem de textos: o conteúdo pode ter nome ou outro dado da pessoa.
                appLogger.usage(LOG, "Notificação do app sem glicemia legível", mapOf("app" to event.pkg, "textos" to event.texts.count { !it.isNullOrBlank() }))
            }
            return
        }
        val decision = gate.offer(event.pkg, parsed.mgDl, event.whenMs, event.postTimeMs, nowMs, event.ongoing, parsed.mark != null)
        if (!decision.accepted) {
            if (decision.verdict == NotificationReadingGate.Verdict.JAMMED) {
                status.onProblem(AppBridgeProblem.JAMMED)
                if (loggedOnce.add("travado:${event.pkg}")) {
                    appLogger.error(LOG, "App repete o mesmo valor há muito tempo — parei de gravar até mudar",
                        mapOf("app" to event.pkg, "mgdl" to parsed.mgDl))
                }
            } else appLogger.usage(LOG, "Notificação não virou leitura", mapOf("app" to event.pkg, "mgdl" to parsed.mgDl,
                "motivo" to decision.verdict.name, "horaMs" to decision.atMs))
            return
        }
        loggedOnce.remove("travado:${event.pkg}")
        val current = writer.store(parsed.mgDl, decision.atMs, parsed.trend, "${CloudUpload.FROM_NOTIFICATION}${event.pkg}", parsed.mark)
        status.onReading(decision.atMs, parsed.iobUnits, parsed.cobGrams)
        appLogger.usage(LOG, "Leitura pela notificação gravada",
            mapOf("app" to event.pkg, "mgdl" to parsed.mgDl, "atual" to current, "seta" to (parsed.trend ?: "calculada")))
    }

    private companion object {
        const val LOG = "NOTIF_SRC"
    }
}
