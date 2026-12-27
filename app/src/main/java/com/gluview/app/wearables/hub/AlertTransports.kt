package com.gluview.app.wearables.hub

import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.watchface.miband.HuamiProfile
import com.gluview.app.wear.WearBridge
import com.gluview.app.wearables.huami.HuamiAlertSender
import com.gluview.app.wearables.huami.HuamiLegacyModel
import com.gluview.app.wearables.xiaomi.XiaomiBandClient
import com.gluview.wear.contract.WearAlert
import com.gluview.wearables.core.SendResult
import com.gluview.wearables.core.VibrationStyle
import com.gluview.wearables.core.WearableCapabilities
import com.gluview.wearables.core.WearableCommand
import com.gluview.wearables.core.WearableDeviceInfo
import com.gluview.wearables.core.WearableEvent
import com.gluview.wearables.core.WearableTransport
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first

/**
 * Plano 21, F7.1 — transportes de ALERTA para o núcleo ([com.gluview.wearables.core.WearableDeviceManager]).
 * Pulseiras e relógios aqui não ficam ligados: cada alerta conecta, avisa e solta (como o envio do visor),
 * então "conectado" = configurado. Glicose segue pelos caminhos que já existem (visor, Data Layer, /watch.json).
 */
abstract class AlertTransport(val family: WearableFamily, canSnooze: Boolean, protected val log: (String) -> Unit = {},
                              private val timeText: suspend (Long) -> String = { "" }) : WearableTransport {
    override val info = WearableDeviceInfo(
        id = "alerts_${family.id}", displayName = family.name, family = family.id,
        capabilities = WearableCapabilities(canVibrate = true, canReceiveSnooze = canSnooze)
    )
    protected val _events = MutableSharedFlow<WearableEvent>(extraBufferCapacity = 8)
    override val events: Flow<WearableEvent> = _events.asSharedFlow()

    abstract suspend fun configured(): Boolean
    protected abstract suspend fun alert(cmd: WearableCommand.Alert): SendResult
    protected open suspend fun find(): Boolean = false

    override suspend fun connect(): Boolean = configured()
    override suspend fun disconnect() {}
    override suspend fun isConnected(): Boolean = configured()
    override suspend fun send(command: WearableCommand): Boolean = deliver(command) == SendResult.DELIVERED

    override suspend fun deliver(command: WearableCommand): SendResult {
        val result = runCatching {
            when (command) {
                is WearableCommand.Alert -> alert(withTime(command, System.currentTimeMillis(), timeText))
                is WearableCommand.Find -> if (find()) SendResult.DELIVERED else SendResult.FAILED
                else -> SendResult.FAILED
            }
        }.onFailure { log("Erro ao enviar: ${it.message}") }.getOrDefault(SendResult.FAILED)
        if (command is WearableCommand.Alert) log(when (result) {
            SendResult.DELIVERED -> "Alerta entregue"
            SendResult.WAITING -> "Alerta à espera da próxima consulta do relógio"
            SendResult.UNCONFIRMED -> "Alerta enviado sem confirmação do relógio"
            SendResult.NO_ANSWER -> "Chamada tocou sem resposta (${command.unanswered + 1}ª vez)"
            SendResult.FAILED -> "Alerta não entregue"
        } + " (${command.kind.name}, ${command.style.id}, tentativa ${command.attempt + 1})")
        return result
    }

    companion object {
        const val LATE_MS = 2 * 60_000L

        /** O alerta que chega atrasado diz de que horas é: sem isto a glicemia de antes passa pela de agora. */
        internal suspend fun withTime(a: WearableCommand.Alert, nowMs: Long, timeText: suspend (Long) -> String): WearableCommand.Alert {
            if (a.atMs <= 0L || nowMs - a.atMs < LATE_MS) return a
            return a.copy(body = listOf(timeText(a.atMs), a.body).filter { it.isNotBlank() }.joinToString(" · "))
        }
    }
}

private fun hexKey(s: String): ByteArray? {
    val k = s.trim().removePrefix("0x").lowercase()
    if (k.length != 32 || !k.all { it in '0'..'9' || it in 'a'..'f' }) return null
    return ByteArray(16) { k.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
}

/** Huami/Amazfit (Mi Band 4–7, Amazfit…): texto + vibração escolhida; "chamada" recusada = soneca. */
class HuamiAlertTransport(
    private val prefs: AppPreferences,
    private val sender: HuamiAlertSender,
    log: (String) -> Unit,
    timeText: suspend (Long) -> String = { "" }
) : AlertTransport(WearableFamily.HUAMI, canSnooze = true, log, timeText) {
    override suspend fun configured() = prefs.miBandMac.first().isNotBlank() && hexKey(prefs.miBandAuthKey.first()) != null

    private suspend fun profile(): HuamiProfile =
        HuamiLegacyModel.fromId(prefs.miBandModel.first())?.let { HuamiProfile.of(it) } ?: HuamiProfile.MI_BAND_6

    override suspend fun alert(cmd: WearableCommand.Alert): SendResult {
        val key = hexKey(prefs.miBandAuthKey.first()) ?: return SendResult.FAILED
        val r = sender.alert(prefs.miBandMac.first().trim(), key, profile(), cmd.title, cmd.body, cmd.style, log = log)
        if (r.call == HuamiAlertSender.CallResult.REJECTED) _events.tryEmit(WearableEvent.SnoozeRequested(info.id))
        return result(r)
    }

    companion object {
        internal fun result(r: HuamiAlertSender.Outcome): SendResult = when {
            !r.ok -> SendResult.FAILED
            r.call == HuamiAlertSender.CallResult.TIMEOUT -> SendResult.NO_ANSWER
            else -> SendResult.DELIVERED
        }
    }

    override suspend fun find(): Boolean {
        val key = hexKey(prefs.miBandAuthKey.first()) ?: return false
        return sender.find(prefs.miBandMac.first().trim(), key, profile(), log)
    }
}

/** Xiaomi nova (Mi Band 8 = BLE V1, Mi Band 9 Active = BLE V2): notificação + vibração personalizada. */
class XiaomiAlertTransport(
    private val prefs: AppPreferences,
    private val client: XiaomiBandClient,
    log: (String) -> Unit,
    timeText: suspend (Long) -> String = { "" }
) : AlertTransport(WearableFamily.XIAOMI, canSnooze = false, log, timeText) {
    override suspend fun configured() = prefs.xiaomiBandMac.first().isNotBlank() && hexKey(prefs.xiaomiBandKey.first()) != null

    override suspend fun alert(cmd: WearableCommand.Alert): SendResult =
        if (client.alert(prefs.xiaomiBandMac.first().trim(), prefs.xiaomiBandKey.first(), cmd.title, cmd.body, cmd.style, log))
            SendResult.DELIVERED else SendResult.FAILED

    override suspend fun find(): Boolean =
        client.alert(prefs.xiaomiBandMac.first().trim(), prefs.xiaomiBandKey.first(), "GluView", "📍",
            VibrationStyle.INSISTENT, log)
}

/** Relógio Wear OS com o app do GluView: mensagem com o padrão; o relógio vibra e notifica. */
class WearOsAlertTransport(private val bridge: WearBridge, log: (String) -> Unit = {}, timeText: suspend (Long) -> String = { "" }) :
    AlertTransport(WearableFamily.WEAR_OS, canSnooze = false, log, timeText) {
    override suspend fun configured() = true   // sem relógio por perto o envio falha e é repetido

    override suspend fun alert(cmd: WearableCommand.Alert): SendResult =
        bridge.sendAlert(WearAlert(System.currentTimeMillis(), cmd.kind.name, cmd.title, cmd.body, cmd.style.segmentsMs.toList()))
}

/** Garmin e Zepp OS: o alerta vai para o quadro e sai no próximo /watch.json daquele app. */
class WatchAppAlertTransport(family: WearableFamily, private val board: WatchAlertBoard, log: (String) -> Unit = {}) : AlertTransport(family, canSnooze = false, log) {
    override suspend fun configured() = true

    override suspend fun alert(cmd: WearableCommand.Alert): SendResult {
        val now = System.currentTimeMillis()
        board.post(family.id, WatchAlertBoard.Entry(now, cmd.kind.name, cmd.title, cmd.body, cmd.style.segmentsMs.toList(),
            if (cmd.atMs > 0L) cmd.atMs else now, cmd.readingAtMs))
        return SendResult.WAITING
    }
}
