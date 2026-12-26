package com.gluview.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import com.gluview.app.data.local.entity.SensorHistoryEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface SensorHistoryDao {

    @Insert
    suspend fun insert(entry: SensorHistoryEntity): Long

    /** Fecha qualquer período em aberto (novo sensor substitui o anterior, ou "esquecer"). */
    @Query("UPDATE sensor_history SET endedAt = :endedAt WHERE endedAt IS NULL")
    suspend fun endOpenEntries(endedAt: Long)

    /** Troca de sensor: o que estava em uso termina na hora em que [entry] começa. */
    @Transaction
    suspend fun startPeriod(entry: SensorHistoryEntity): Long {
        endOpenEntries(entry.startedAt)
        return insert(entry)
    }

    @Query("SELECT * FROM sensor_history WHERE endedAt IS NULL ORDER BY startedAt DESC LIMIT 1")
    fun observeActive(): Flow<SensorHistoryEntity?>

    @Query("SELECT * FROM sensor_history WHERE endedAt IS NULL ORDER BY startedAt DESC LIMIT 1")
    suspend fun getActive(): SensorHistoryEntity?

    @Query("SELECT * FROM sensor_history WHERE ownerEmail = :owner ORDER BY startedAt DESC")
    fun observeAll(owner: String): Flow<List<SensorHistoryEntity>>

    @Query("UPDATE sensor_history SET ownerEmail = :owner WHERE ownerEmail = ''")
    suspend fun claimUnownedRows(owner: String)

    @Query("DELETE FROM sensor_history WHERE id = :id AND endedAt IS NOT NULL")
    suspend fun deleteEnded(id: Long)

    @Query("UPDATE sensor_history SET syncedToCloud = 1 WHERE id = :id")
    suspend fun markSynced(id: Long)

    @Query("SELECT * FROM sensor_history WHERE ownerEmail = :owner AND syncedToCloud = 0 ORDER BY startedAt ASC")
    suspend fun getUnsynced(owner: String): List<SensorHistoryEntity>

    /** Todos os períodos da conta, inclusive os marcados como sincronizados — usado pela reconciliação, que
     *  precisa reenviar registros marcados como enviados por engano (ver
     *  SensorHistoryRepository.reconcileWithServer). */
    @Query("SELECT * FROM sensor_history WHERE ownerEmail = :owner ORDER BY startedAt ASC")
    suspend fun getAll(owner: String): List<SensorHistoryEntity>

    /** Atualiza o fator de calibração do período atualmente aberto (se houver). */
    @Query("UPDATE sensor_history SET calibrationFactor = :factor WHERE endedAt IS NULL")
    suspend fun updateActiveCalibration(factor: Double)
}
