package com.gluview.app.data.local.eco

import com.gluview.app.data.sibionics.EcoReadingValidator
import com.gluview.app.data.sibionics.EcoRecord
import com.gluview.app.data.sibionics.EcoRecordStore
import com.gluview.app.data.sibionics.EcoStoredSession

internal class RoomEcoRecordStore(private val dao: EcoRecordDao) : EcoRecordStore {

    override suspend fun resume(transmitter: String, sensorCode: String): EcoStoredSession? {
        val latest = dao.latest(transmitter) ?: return null
        if (latest.sensorCode.isEmpty()) dao.nameSession(latest.id, transmitter, sensorCode)
        else if (latest.sensorCode != sensorCode) return null
        return dao.latest(transmitter)?.toStored()
    }

    override suspend fun open(transmitter: String, startSecs: Long, sensorCode: String): EcoStoredSession {
        dao.near(transmitter, startSecs, EcoReadingValidator.TOLERANCE_SECS)?.let { return it.toStored() }
        val session = EcoSessionEntity(transmitter = transmitter, startSecs = startSecs, sensorCode = sensorCode)
        return session.copy(id = dao.insert(session)).toStored()
    }

    override suspend fun indexes(sessionId: Long): List<Int> = dao.indexes(sessionId)

    override suspend fun save(sessionId: Long, records: List<EcoRecord>, nextIndex: Int): Int = dao.save(sessionId, records.map {
        EcoRawRecordEntity(sessionId, it.index, it.timeSecs, it.temperatureRaw, it.dump, it.currentRaw, it.extra)
    }, nextIndex)

    private fun EcoSessionEntity.toStored() = EcoStoredSession(id, startSecs, sensorCode, nextIndex)
}
