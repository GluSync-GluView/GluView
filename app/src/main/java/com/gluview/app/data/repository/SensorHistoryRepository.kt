package com.gluview.app.data.repository

import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.local.dao.SensorHistoryDao
import com.gluview.app.data.local.entity.SensorHistoryEntity
import com.gluview.app.data.remote.GluSyncApi
import com.gluview.app.data.remote.dto.SensorCalibrationRequestDto
import com.gluview.app.data.remote.dto.SensorHistoryDto
import com.gluview.app.data.remote.dto.SensorHistoryStartRequestDto
import com.gluview.app.data.sibionics.SibionicsFineTune
import com.gluview.app.data.sibionics.SibionicsQrParser
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import java.time.Instant
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Histórico de sensores — mesmo modelo do histórico de glicemia: log local (Room, retenção de
 * 3 meses) espelhado no GluSync (retenção de 1 ano, gated no servidor). A sincronização com a
 * nuvem é best-effort (falha silenciosa — reenviada no próximo flush) já que o histórico local
 * é a fonte de verdade para a UI do app.
 *
 * Cada período é da conta que usou o sensor: quem entra depois neste celular não vê nem envia os dela.
 */
@Singleton
class SensorHistoryRepository @Inject constructor(
    private val dao: SensorHistoryDao,
    private val api: GluSyncApi,
    private val preferences: AppPreferences
) {
    /** O sensor em uso NESTE celular, de qualquer conta: é ele que manda as leituras. */
    fun observeActive(): Flow<SensorHistoryEntity?> = dao.observeActive()

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeAll(): Flow<List<SensorHistoryEntity>> =
        preferences.userEmail.distinctUntilChanged().flatMapLatest { email -> claim(email); dao.observeAll(email) }

    /** A conta de agora; os períodos sem dono (de antes desta divisão, ou de quando não havia conta) passam a ser dela. */
    private suspend fun owner(): String = preferences.userEmail.first().also { claim(it) }

    private suspend fun claim(email: String) { if (email.isNotBlank()) dao.claimUnownedRows(email) }

    private suspend fun activeIsMine(): Boolean = owner().let { me -> dao.getActive()?.ownerEmail == me }

    /** Fecha o sensor ativo (se houver) e registra um novo — chamado ao salvar um sensor DIFERENTE. */
    suspend fun startNew(mac: String, serial: String?, customerId: String?, source: String) {
        val (id, now) = startLocal(mac, serial, customerId, source)
        // isSuccessful é OBRIGATÓRIO aqui: o Retrofit só lança quando o retorno NÃO é Response<T>,
        // então um 401/400/500 chegava como "sucesso" do runCatching e o registro era marcado como
        // sincronizado sem nunca ter chegado ao servidor — e, como o flushPending só reenvia o que
        // está pendente, o sensor ficava perdido pra sempre (some do portal, fica só no aparelho).
        // A data vai junto: sem ela o servidor grava a hora em que recebeu, e a conferência (que compara o
        // início) não reconhecia o período e o mandava de novo.
        if (postSensorStart(mac, serial, customerId, source, startedAtMs = now)) dao.markSynced(id)
    }

    /**
     * O mesmo que [startNew], só neste celular: na troca de sensor a leitura fica parada até aqui, e a internet não pode
     * segurá-la. Quem chama manda depois com [flushPending]. Devolve o período e a hora em que ele começou.
     */
    suspend fun startLocal(mac: String, serial: String?, customerId: String?, source: String): Pair<Long, Long> {
        val now = System.currentTimeMillis()
        return dao.startPeriod(
            SensorHistoryEntity(mac = mac, serial = serial, customerId = customerId, source = source, startedAt = now, ownerEmail = owner())
        ) to now
    }

    /**
     * Envia um período de sensor; true só quando o servidor confirmou (2xx). Sem [endedAtMs] o servidor
     * entende "este é o sensor em uso" e encerra o anterior; com ela, só guarda o período. O mesmo sensor com
     * o mesmo início não duplica.
     */
    private suspend fun postSensorStart(
        mac: String, serial: String?, customerId: String?, source: String,
        startedAtMs: Long, endedAtMs: Long? = null
    ): Boolean =
        runCatching {
            api.startSensorHistory(
                SensorHistoryStartRequestDto(
                    mac, serial, customerId, source,
                    startedAt = Instant.ofEpochMilli(startedAtMs).toString(),
                    endedAt = endedAtMs?.let { Instant.ofEpochMilli(it).toString() }
                )
            )
        }.getOrNull()?.isSuccessful == true

    /**
     * Reenvia ao GluSync os períodos que existem no aparelho mas não no servidor.
     *
     * Diferente do flushPending, NÃO confia na flag syncedToCloud: ela é justamente o que ficou
     * errado (um bug antigo marcava como sincronizado sem o servidor ter aceitado — ver startNew),
     * então períodos perdidos aparecem como "já enviados" e nunca seriam reenviados. Aqui a
     * comparação é com o que o servidor REALMENTE tem, por (mac, início) — a mesma chave natural
     * que o servidor usa pra ser idempotente, então repetir a reconciliação não duplica nada.
     *
     * Silencioso por design: é uma manutenção de fundo, não deve interromper o uso do app.
     */
    suspend fun reconcileWithServer() {
        val owner = owner()
        val remoteKeys = remoteKeys() ?: return

        for (local in dao.getAll(owner)) {
            if (local.isIn(remoteKeys)) continue

            val ok = postSensorStart(
                local.mac, local.serial, local.customerId, local.source,
                startedAtMs = local.startedAt, endedAtMs = local.endedAt
            )
            // Para no primeiro erro (sem rede/sessão): o resto é tentado na próxima execução, em
            // vez de queimar tentativas uma a uma contra um servidor que já recusou.
            if (!ok) break
            dao.markSynced(local.id)
        }
    }

    /** (mac, início) do que o servidor tem; null = não respondeu. */
    private suspend fun remoteKeys(): Set<Pair<String, Long>>? =
        runCatching { api.getSensorHistory(limit = 200) }.getOrNull()?.mapNotNull { dto ->
            val startMs = runCatching { Instant.parse(dto.startedAt).toEpochMilli() }.getOrNull() ?: return@mapNotNull null
            dto.mac to startMs
        }?.toSet()

    // Tolerância de 1s na comparação: o servidor guarda em microssegundos e o round-trip
    // pode não devolver o mesmo milissegundo exato que saiu daqui.
    private fun SensorHistoryEntity.isIn(remoteKeys: Set<Pair<String, Long>>): Boolean =
        remoteKeys.any { (mac, startMs) -> mac == this.mac && kotlin.math.abs(startMs - startedAt) <= 1000 }

    /** Encerra o sensor ativo sem abrir um novo — "esquecer configuração". */
    suspend fun endActive() {
        val mine = activeIsMine()
        dao.endOpenEntries(System.currentTimeMillis())
        if (mine) runCatching { api.endSensorHistory() }
    }

    /**
     * Grava o fator de calibração — SEMPRE local primeiro (funciona mesmo sem rede/erro no
     * GluSync), e best-effort no servidor (cópia de segurança, sobrevive a limpeza de dados
     * do app). Chamado toda vez que o usuário recalibra.
     */
    suspend fun updateCalibration(factor: Double) {
        dao.updateActiveCalibration(factor)
        if (activeIsMine()) runCatching { api.updateSensorCalibration(SensorCalibrationRequestDto(factor)) }
    }

    /**
     * Consulta o sensor ATIVO no GluSync — usado quando o app não tem período aberto local
     * (ex.: após limpar dados/reinstalar), pra reconciliar mac/serial/customerId e recuperar
     * o fator de calibração sem precisar recalibrar do zero.
     */
    private suspend fun fetchActiveFromServer(): SensorHistoryDto? =
        runCatching { api.getActiveSensorHistory() }
            .getOrNull()
            ?.takeIf { it.isSuccessful }
            ?.body()

    /** Sensor que a conta ainda tem em uso e o ajuste fino que volta com ele, já dentro do limite. */
    class ResumedSensor internal constructor(internal val remote: SensorHistoryDto, val fineTune: Double)

    /**
     * O sensor Sibionics [connectionCode], se é o que o servidor ainda tem em uso (app reinstalado com ele no braço).
     * Só consulta: quem o faz valer aqui é [adopt].
     */
    suspend fun findSibionics(connectionCode: String): ResumedSensor? {
        val remote = fetchActiveFromServer() ?: return null
        val remoteCode = remote.customerId?.ifBlank { null } ?: remote.serial?.let(SibionicsQrParser::connectionCodeFrom)
        return if (remoteCode == connectionCode) ResumedSensor(remote, SibionicsFineTune.restored(remote.calibrationFactor)) else null
    }

    /** O período do servidor passa a ser o aberto aqui também. Não usa a internet: a leitura fica parada até aqui. */
    suspend fun adopt(resumed: ResumedSensor) {
        val now = System.currentTimeMillis()
        val remote = resumed.remote
        dao.endOpenEntries(now)
        dao.insert(
            SensorHistoryEntity(
                mac = remote.mac, serial = remote.serial, customerId = remote.customerId,
                source = remote.source,
                // Com outra data a conferência não reconheceria o período e abriria um novo no servidor, sem o ajuste.
                startedAt = runCatching { Instant.parse(remote.startedAt).toEpochMilli() }.getOrDefault(now),
                syncedToCloud = true, calibrationFactor = remote.calibrationFactor, ownerEmail = owner()
            )
        )
    }

    /** Ajuste guardado por uma versão sem limite: o de fábrica passa a valer no servidor também. */
    suspend fun correct(resumed: ResumedSensor) {
        if (resumed.remote.calibrationFactor != null && resumed.remote.calibrationFactor != resumed.fineTune) updateCalibration(resumed.fineTune)
    }

    /** Reenvia ao GluSync entradas que ainda não sincronizaram (app esteve offline). */
    suspend fun flushPending() {
        for (entry in dao.getUnsynced(owner())) {
            // Mesmo motivo do startNew: `.isSuccess` do runCatching ignorava o código HTTP, então
            // uma resposta de erro marcava como sincronizado e a entrada saía da fila sem ter sido
            // gravada — justamente o oposto do que um "flush de pendências" deve fazer.
            // As datas também: um sensor já encerrado, sem elas, virava o "em uso" no servidor e fechava o de verdade.
            val ok = postSensorStart(entry.mac, entry.serial, entry.customerId, entry.source,
                startedAtMs = entry.startedAt, endedAtMs = entry.endedAt)
            if (ok) dao.markSynced(entry.id) else break
        }
    }

    /**
     * Retenção local: 3 meses, e só do que o servidor mostra que tem (a marca syncedToCloud já esteve errada,
     * ver [reconcileWithServer]). Nunca o sensor em uso. Devolve quantos períodos saíram.
     */
    suspend fun pruneOld(retentionDays: Int = 90): Int {
        if (preferences.localOnlyMode.first() || !preferences.cloudUploadAllowed.first()) return 0
        val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(retentionDays.toLong())
        val owner = owner()
        val old = dao.getAll(owner).filter { it.startedAt < cutoff && it.endedAt != null }
        if (old.isEmpty()) return 0
        val remoteKeys = remoteKeys() ?: return 0
        if (preferences.userEmail.first() != owner) return 0
        return old.filter { it.isIn(remoteKeys) }.onEach { dao.deleteEnded(it.id) }.size
    }
}
