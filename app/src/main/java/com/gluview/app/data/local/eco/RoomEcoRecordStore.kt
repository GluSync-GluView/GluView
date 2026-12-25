package com.gluview.app.data.local.eco

import com.gluview.app.data.sibionics.EcoReadingValidator
import com.gluview.app.data.sibionics.EcoRecord
import com.gluview.app.data.sibionics.EcoRecordStore
import com.gluview.app.data.sibionics.EcoStoredSession

internal class RoomEcoRecordStore(
    private val dao: EcoRecordDao,
    /** O código [String] desta sessão estava errado: a glicemia calculada com ele, desde o início em segundos, não vale. */
    private val onCodeReplaced: suspend (oldCode: String, startSecs: Long) -> Unit = { _, _ -> }
) : EcoRecordStore {

    override suspend fun resume(transmitter: String, sensorCode: String): EcoStoredSession? {
        val latest = dao.latest(transmitter) ?: return null
        if (latest.sensorCode.isEmpty()) dao.nameSession(latest.id, transmitter, sensorCode)
        else if (latest.sensorCode != sensorCode) return null
        return dao.latest(transmitter)?.toStored()
    }

    override suspend fun open(transmitter: String, startSecs: Long, sensorCode: String): EcoStoredSession {
        dao.near(transmitter, startSecs, EcoReadingValidator.TOLERANCE_SECS)?.let {
            if (sensorCode.isEmpty() || it.sensorCode == sensorCode) return it.toStored()
            if (it.sensorCode.isNotEmpty()) onCodeReplaced(it.sensorCode, it.startSecs)
            dao.setSensorCode(it.id, sensorCode)
            return it.copy(sensorCode = sensorCode).toStored()
        }
        val session = EcoSessionEntity(transmitter = transmitter, startSecs = startSecs, sensorCode = sensorCode)
        return session.copy(id = dao.insert(session)).toStored()
    }

    override suspend fun indexes(sessionId: Long): List<Int> = dao.indexes(sessionId)

    override suspend fun save(sessionId: Long, records: List<EcoRecord>, nextIndex: Int): Int = dao.save(sessionId, records.map {
        EcoRawRecordEntity(sessionId, it.index, it.timeSecs, it.temperatureRaw, it.dump, it.currentRaw, it.extra)
    }, nextIndex)

    override suspend fun records(sessionId: Long, from: Int, to: Int, limit: Int): List<EcoRecord> =
        dao.records(sessionId, from, to, limit).map { EcoRecord(it.idx, it.timeSecs, it.temperatureRaw, it.dump, it.currentRaw, it.extra, remaining = 0) }

    override suspend fun startOver(transmitter: String, startSecs: Long) =
        dao.deleteStartedBetween(transmitter, startSecs - EcoReadingValidator.TOLERANCE_SECS, startSecs + EcoReadingValidator.TOLERANCE_SECS)

    private fun EcoSessionEntity.toStored() = EcoStoredSession(id, startSecs, sensorCode, nextIndex)
}
