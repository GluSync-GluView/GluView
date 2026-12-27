package com.gluview.app.data.local.dao

import androidx.room.*
import com.gluview.app.data.local.entity.EventLogEntity
import kotlinx.coroutines.flow.Flow

/**
 * Diário (plano 17). Toda leitura filtra pela conta dona ([EventLogEntity.ownerEmail]) e esconde os
 * apagados que só esperam a nuvem ([EventLogEntity.deleted]).
 */
@Dao
interface EventLogDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(event: EventLogEntity): Long

    /** Todos ou nenhum: o Room grava a lista numa transação. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(events: List<EventLogEntity>)

    @Update
    suspend fun update(event: EventLogEntity)

    @Delete
    suspend fun delete(event: EventLogEntity)

    /** Entre [uuids], os registros que ainda existem (os do AndroidAPS não contam: não são exportados). */
    @Query("SELECT uuid FROM event_log WHERE uuid IN (:uuids) AND deleted = 0 AND source != 'aaps'")
    suspend fun getAliveUuids(uuids: List<String>): List<String>

    @Query("SELECT * FROM event_log WHERE uuid = :uuid LIMIT 1")
    suspend fun getByUuid(uuid: String): EventLogEntity?

    @Query("SELECT * FROM event_log WHERE id = :id")
    suspend fun getById(id: Long): EventLogEntity?

    @Query("SELECT * FROM event_log WHERE ownerEmail = :owner AND deleted = 0 ORDER BY occurredAt DESC LIMIT 200")
    fun observeRecent(owner: String): Flow<List<EventLogEntity>>

    @Query("""SELECT * FROM event_log WHERE ownerEmail = :owner AND deleted = 0
              AND occurredAt >= :fromMs AND occurredAt < :toMs ORDER BY occurredAt DESC""")
    fun observeBetween(owner: String, fromMs: Long, toMs: Long): Flow<List<EventLogEntity>>

    @Query("""SELECT * FROM event_log WHERE ownerEmail = :owner AND deleted = 0
              AND occurredAt >= :fromMs AND occurredAt < :toMs ORDER BY occurredAt ASC""")
    suspend fun getBetween(owner: String, fromMs: Long, toMs: Long): List<EventLogEntity>

    @Query("SELECT * FROM event_log WHERE ownerEmail = :owner AND deleted = 0 AND occurredAt >= :fromMs ORDER BY occurredAt ASC")
    fun observeFrom(owner: String, fromMs: Long): Flow<List<EventLogEntity>>

    @Query("SELECT * FROM event_log WHERE ownerEmail = :owner AND deleted = 0 ORDER BY occurredAt ASC")
    suspend fun getAll(owner: String): List<EventLogEntity>

    /**
     * Pendentes de envio à nuvem (inclui os apagados que já tinham ido). O que veio do AndroidAPS
     * nunca sai daqui: o AAPS já sobe o dele, e reenviar faria ele contar a mesma dose duas vezes.
     * O que veio do Health Connect também não sai; só a exclusão do que versões antigas já mandaram.
     */
    @Query("""SELECT * FROM event_log WHERE ownerEmail = :owner AND dirty = 1 AND source != 'aaps'
              AND (source != 'health_connect' OR (deleted = 1 AND remoteId IS NOT NULL)) ORDER BY occurredAt ASC LIMIT :limit""")
    suspend fun getDirty(owner: String, limit: Int = 200): List<EventLogEntity>

    /**
     * Plano 27, E1 — vivos da janela para o Nightscout próprio. Sem os do AndroidAPS e os do Health
     * Connect, pelos mesmos motivos de [getDirty].
     */
    @Query("""SELECT * FROM event_log WHERE ownerEmail = :owner AND deleted = 0 AND source NOT IN ('aaps', 'health_connect')
              AND occurredAt >= :fromMs ORDER BY occurredAt ASC""")
    suspend fun getLiveForExport(owner: String, fromMs: Long): List<EventLogEntity>

    @Query("SELECT * FROM event_log WHERE ownerEmail = :owner AND remoteId IS NOT NULL AND deleted = 0 AND occurredAt >= :fromMs")
    suspend fun getSyncedFrom(owner: String, fromMs: Long): List<EventLogEntity>

    @Query("UPDATE event_log SET ownerEmail = :owner WHERE ownerEmail = ''")
    suspend fun claimUnownedRows(owner: String)

    @Query("DELETE FROM event_log WHERE id = :id")
    suspend fun hardDelete(id: Long)

    // ── Mudanças que disputam a mesma linha com a tela: sempre relidas dentro da transação ──

    /**
     * Tira [uuid] do diário. O que já foi à nuvem fica escondido até ela saber. O exercício do Health
     * Connect fica escondido para sempre: sem essa marca, a próxima leitura traria ele de volta.
     */
    @Transaction
    suspend fun remove(uuid: String, now: Long) {
        val current = getByUuid(uuid) ?: return
        if (current.remoteId == null && current.source != EventLogEntity.SOURCE_HEALTH_CONNECT) hardDelete(current.id)
        else update(current.copy(deleted = true, dirty = current.remoteId != null, updatedAt = now))
    }

    /**
     * A nuvem confirmou a gravação de [sent] como [remoteId]. A linha pode ter mudado durante o envio:
     * corrigida continua pendente; apagada (ou com a dose trocada, [replaces]) deixa um apagado
     * pendente para sair de lá também.
     */
    @Transaction
    suspend fun confirmSaved(sent: EventLogEntity, remoteId: String?, newUuid: String, replaces: (EventLogEntity, EventLogEntity) -> Boolean) {
        val current = getByUuid(sent.uuid)
        val removedThere = sent.copy(id = 0, remoteId = remoteId, deleted = true, dirty = true)
        when {
            current == null -> if (remoteId != null) insert(removedThere)
            current.updatedAt == sent.updatedAt && current.deleted == sent.deleted ->
                update(current.copy(remoteId = remoteId, dirty = remoteId == null))
            !current.deleted && remoteId != null && replaces(sent, current) -> {
                update(current.copy(uuid = newUuid, remoteId = null, dirty = true))
                insert(removedThere)
            }
            else -> update(current.copy(remoteId = remoteId, dirty = true))
        }
    }

    /** A nuvem confirmou a exclusão de [sent]. */
    @Transaction
    suspend fun confirmDeleted(sent: EventLogEntity) {
        if (sent.source == EventLogEntity.SOURCE_HEALTH_CONNECT) update(sent.copy(remoteId = null, dirty = false))
        else hardDelete(sent.id)
    }

    @Query("UPDATE event_log SET remoteId = NULL WHERE id = :id")
    suspend fun forgetRemote(id: Long)

    /** Junta um registro que veio da nuvem com o que houver aqui. */
    @Transaction
    suspend fun mergeRemote(incoming: EventLogEntity) {
        val local = getByUuid(incoming.uuid)
        when {
            local == null -> insert(incoming)
            local.dirty && local.remoteId == null && incoming.remoteId != null ->
                update(local.copy(remoteId = incoming.remoteId)) // segue sujo: vai como PUT
            local.dirty -> Unit // a mudança local vence até ser enviada
            local.deleted -> update(local.copy(remoteId = incoming.remoteId, dirty = incoming.remoteId != null))
            incoming.updatedAt > local.updatedAt -> update(incoming.copy(id = local.id, ownerEmail = local.ownerEmail))
            local.remoteId == null -> update(local.copy(remoteId = incoming.remoteId))
        }
    }

    @Query("DELETE FROM event_log WHERE id = :id AND dirty = 0")
    suspend fun deleteIfSynced(id: Long)

    /** Insulina basal registrada no intervalo? (lembrete "basal ainda não registrada", F2.4) */
    @Query("""SELECT COUNT(*) FROM event_log WHERE ownerEmail = :owner AND deleted = 0 AND type = 'insulin'
              AND subtype = 'basal' AND occurredAt >= :fromMs AND occurredAt < :toMs""")
    suspend fun countBasalBetween(owner: String, fromMs: Long, toMs: Long): Int

    /** Refeição registrada no intervalo? (aviso "subindo sem refeição", F2.4) */
    @Query("""SELECT COUNT(*) FROM event_log WHERE ownerEmail = :owner AND deleted = 0 AND type = 'meal'
              AND occurredAt >= :fromMs AND occurredAt < :toMs""")
    suspend fun countMealsBetween(owner: String, fromMs: Long, toMs: Long): Int
}
