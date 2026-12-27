package com.gluview.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.gluview.app.data.local.entity.OwnNsTreatmentEntity

/** Plano 27, E1 — diário já enviado ao Nightscout próprio (ver [OwnNsTreatmentEntity]). */
@Dao
interface OwnNsTreatmentDao {
    @Query("SELECT * FROM own_ns_treatment")
    suspend fun getAll(): List<OwnNsTreatmentEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(link: OwnNsTreatmentEntity)

    @Query("DELETE FROM own_ns_treatment WHERE uuid = :uuid")
    suspend fun delete(uuid: String)

    @Query("DELETE FROM own_ns_treatment WHERE occurredAt < :beforeMs")
    suspend fun deleteOlderThan(beforeMs: Long)

    @Query("DELETE FROM own_ns_treatment")
    suspend fun clear()
}
