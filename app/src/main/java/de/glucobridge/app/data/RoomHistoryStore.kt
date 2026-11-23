package de.glucobridge.app.data

import de.glucobridge.core.model.GlucoseReading
import de.glucobridge.core.model.Trend
import de.glucobridge.domain.HistoryStore

/** Room-Adapter fuer den Domain-Port HistoryStore. */
class RoomHistoryStore(private val dao: GlucoseDao) : HistoryStore {

    override suspend fun upsertAll(readings: List<GlucoseReading>) {
        if (readings.isEmpty()) return
        dao.upsertAll(readings.map { ReadingEntity(it.timestampEpochMillis, it.valueMgDl, it.trend.name) })
    }

    override suspend fun since(sinceEpochMillis: Long): List<GlucoseReading> =
        dao.since(sinceEpochMillis).map(::toReading)

    override suspend fun between(fromEpochMillis: Long, toEpochMillis: Long): List<GlucoseReading> =
        dao.between(fromEpochMillis, toEpochMillis).map(::toReading)

    override suspend fun countBetween(fromEpochMillis: Long, toEpochMillis: Long): Int =
        dao.countBetween(fromEpochMillis, toEpochMillis)

    override suspend fun oldestTimestamp(): Long? = dao.oldest()

    override suspend fun deleteOlderThan(cutoffEpochMillis: Long) = dao.deleteOlderThan(cutoffEpochMillis)

    override suspend fun clear() = dao.clear()

    private fun toReading(e: ReadingEntity) = GlucoseReading(
        valueMgDl = e.valueMgDl,
        trend = runCatching { Trend.valueOf(e.trend) }.getOrDefault(Trend.UNKNOWN),
        timestampEpochMillis = e.timestampEpochMillis
    )
}
