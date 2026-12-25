package com.gluview.app.data.local.eco

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction

/** Um sensor no transmissor, do início ao fim. Dois sensores no mesmo transmissor são duas sessões. */
@Entity(tableName = "eco_session", indices = [Index(value = ["transmitter", "startSecs"], unique = true)])
data class EcoSessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val transmitter: String,
    /** Início pelo relógio do transmissor, em segundos Unix. */
    val startSecs: Long,
    /** Código de 14 letras da caixa; vazio = o sensor foi trocado sem ler a caixa no GluView. */
    val sensorCode: String,
    /** Primeiro registro ainda não recebido. */
    val nextIndex: Int = 1
)

/** Um minuto do sensor, exatamente como veio no pacote. O cálculo da glicemia precisa de todos. */
@Entity(
    tableName = "eco_record", primaryKeys = ["sessionId", "idx"],
    foreignKeys = [ForeignKey(EcoSessionEntity::class, ["id"], ["sessionId"], onDelete = ForeignKey.CASCADE)]
)
data class EcoRawRecordEntity(
    val sessionId: Long,
    /** Minutos desde o início; o primeiro é 1. */
    val idx: Int,
    val timeSecs: Long,
    val temperatureRaw: Int,
    val dump: Int,
    val currentRaw: Int,
    val extra: Int
)

@Dao
abstract class EcoRecordDao {
    @Query("SELECT * FROM eco_session WHERE transmitter = :transmitter ORDER BY startSecs DESC LIMIT 1")
    abstract suspend fun latest(transmitter: String): EcoSessionEntity?

    @Query("SELECT * FROM eco_session WHERE transmitter = :transmitter AND ABS(startSecs - :startSecs) <= :tolerance ORDER BY ABS(startSecs - :startSecs) LIMIT 1")
    abstract suspend fun near(transmitter: String, startSecs: Long, tolerance: Long): EcoSessionEntity?

    @Insert abstract suspend fun insert(session: EcoSessionEntity): Long

    @Query("""UPDATE eco_session SET sensorCode = :sensorCode WHERE id = :sessionId AND sensorCode = '' AND NOT EXISTS
        (SELECT 1 FROM eco_session WHERE transmitter = :transmitter AND sensorCode = :sensorCode)""")
    abstract suspend fun nameSession(sessionId: Long, transmitter: String, sensorCode: String)

    @Query("UPDATE eco_session SET sensorCode = :sensorCode WHERE id = :sessionId")
    abstract suspend fun setSensorCode(sessionId: Long, sensorCode: String)

    @Query("DELETE FROM eco_session WHERE transmitter = :transmitter AND startSecs BETWEEN :fromSecs AND :toSecs")
    abstract suspend fun deleteStartedBetween(transmitter: String, fromSecs: Long, toSecs: Long)

    @Query("SELECT idx FROM eco_record WHERE sessionId = :sessionId ORDER BY idx")
    abstract suspend fun indexes(sessionId: Long): List<Int>

    @Query("SELECT * FROM eco_record WHERE sessionId = :sessionId ORDER BY idx")
    abstract suspend fun records(sessionId: Long): List<EcoRawRecordEntity>

    @Query("SELECT * FROM eco_record WHERE sessionId = :sessionId AND idx BETWEEN :from AND :to ORDER BY idx LIMIT :limit")
    abstract suspend fun records(sessionId: Long, from: Int, to: Int, limit: Int): List<EcoRawRecordEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insert(records: List<EcoRawRecordEntity>): List<Long>

    @Query("UPDATE eco_session SET nextIndex = :nextIndex WHERE id = :sessionId")
    protected abstract suspend fun setNextIndex(sessionId: Long, nextIndex: Int)

    /** Registros e próximo índice na mesma transação: nunca avança sem ter gravado. */
    @Transaction
    open suspend fun save(sessionId: Long, records: List<EcoRawRecordEntity>, nextIndex: Int): Int {
        val added = insert(records).count { it != -1L }
        setNextIndex(sessionId, nextIndex)
        return added
    }
}

/**
 * Registros crus do GS1 Eco, em um arquivo separado do banco principal: enquanto a leitura é experimental, nada
 * aqui muda o banco de quem usa os outros sensores. A glicemia calculada vai para o banco principal.
 */
@Database(entities = [EcoSessionEntity::class, EcoRawRecordEntity::class], version = 1, exportSchema = true)
abstract class EcoRecordDatabase : RoomDatabase() {
    abstract fun dao(): EcoRecordDao

    companion object { const val NAME = "eco_records.db" }
}
