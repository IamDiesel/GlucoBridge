package de.glucobridge.app.data

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert

@Dao
interface GlucoseDao {
    @Upsert
    suspend fun upsertAll(rows: List<ReadingEntity>)

    @Query("SELECT * FROM readings WHERE timestampEpochMillis >= :since ORDER BY timestampEpochMillis ASC")
    suspend fun since(since: Long): List<ReadingEntity>

    @Query("SELECT * FROM readings WHERE timestampEpochMillis >= :from AND timestampEpochMillis <= :to ORDER BY timestampEpochMillis ASC")
    suspend fun between(from: Long, to: Long): List<ReadingEntity>

    @Query("SELECT COUNT(*) FROM readings WHERE timestampEpochMillis >= :from AND timestampEpochMillis <= :to")
    suspend fun countBetween(from: Long, to: Long): Int

    @Query("SELECT MIN(timestampEpochMillis) FROM readings")
    suspend fun oldest(): Long?

    /** Aufbewahrung: alles vor dem Stichtag entfernen. */
    @Query("DELETE FROM readings WHERE timestampEpochMillis < :cutoff")
    suspend fun deleteOlderThan(cutoff: Long)

    @Query("DELETE FROM readings")
    suspend fun clear()
}
