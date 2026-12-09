package de.glucobridge.app.export

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.BloodGlucoseRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.MealType
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.health.connect.client.units.BloodGlucose
import de.glucobridge.core.model.GlucoseReading
import de.glucobridge.domain.ActivityEvent
import de.glucobridge.domain.ActivityTracker
import java.time.Instant
import java.time.ZoneId
import kotlin.math.roundToInt

/** Schreibt Glukosewerte nach Google Health Connect und liest optional Trainings, Schlaf und Puls ein. */
class HealthConnectExporter(private val context: Context) {

    val permissions = setOf(HealthPermission.getWritePermission(BloodGlucoseRecord::class))
    val readActivityPermissions = setOf(
        HealthPermission.getReadPermission(ExerciseSessionRecord::class),
        HealthPermission.getReadPermission(SleepSessionRecord::class),
        HealthPermission.getReadPermission(HeartRateRecord::class)
    )

    fun available(): Boolean =
        HealthConnectClient.getSdkStatus(context) == HealthConnectClient.SDK_AVAILABLE

    private fun client(): HealthConnectClient = HealthConnectClient.getOrCreate(context)

    suspend fun hasPermission(): Boolean =
        available() && client().permissionController.getGrantedPermissions().containsAll(permissions)

    suspend fun hasReadActivityPermission(): Boolean {
        if (!available()) return false
        val granted = client().permissionController.getGrantedPermissions()
        return HealthPermission.getReadPermission(ExerciseSessionRecord::class) in granted ||
            HealthPermission.getReadPermission(SleepSessionRecord::class) in granted
    }

    /** Liest abgeschlossene Trainings- und Schlafphasen (inkl. Pulsstatistiken, falls freigegeben) im Zeitraum. */
    suspend fun readActivities(fromEpochMillis: Long, toEpochMillis: Long): List<ActivityEvent> {
        if (!available() || toEpochMillis <= fromEpochMillis) return emptyList()
        val c = client()
        val granted = c.permissionController.getGrantedPermissions()
        val canEx = HealthPermission.getReadPermission(ExerciseSessionRecord::class) in granted
        val canSleep = HealthPermission.getReadPermission(SleepSessionRecord::class) in granted
        val canHr = HealthPermission.getReadPermission(HeartRateRecord::class) in granted
        if (!canEx && !canSleep) return emptyList()

        val start = Instant.ofEpochMilli(fromEpochMillis)
        val end = Instant.ofEpochMilli(toEpochMillis)

        // Pulsproben einmal im ganzen Fenster laden und chronologisch indizieren.
        val hrList = ArrayList<Pair<Long, Int>>()
        if (canHr) {
            var token: String? = null
            do {
                val resp = c.readRecords(
                    ReadRecordsRequest(
                        recordType = HeartRateRecord::class,
                        timeRangeFilter = TimeRangeFilter.between(start, end),
                        pageToken = token
                    )
                )
                for (rec in resp.records) {
                    for (s in rec.samples) {
                        val bpm = s.beatsPerMinute.toInt()
                        if (bpm > 0) hrList.add(s.time.toEpochMilli() to bpm)
                    }
                }
                token = resp.pageToken
            } while (token != null)
            hrList.sortBy { it.first }
        }
        val hrTs = LongArray(hrList.size) { hrList[it].first }
        val hrVal = IntArray(hrList.size) { hrList[it].second }

        fun hrStats(sMs: Long, eMs: Long): Triple<Int, Int, Int> {
            if (hrTs.isEmpty()) return Triple(0, 0, 0)
            var idx = hrTs.binarySearch(sMs).let { if (it >= 0) it else -it - 1 }
            while (idx > 0 && hrTs[idx - 1] >= sMs) idx--
            var sum = 0L
            var max = 0
            var count = 0
            while (idx < hrTs.size && hrTs[idx] <= eMs) {
                val v = hrVal[idx]
                sum += v
                if (v > max) max = v
                count++
                idx++
            }
            if (count == 0) return Triple(0, 0, 0)
            return Triple((sum.toDouble() / count).roundToInt(), max, count)
        }

        val out = ArrayList<ActivityEvent>()
        if (canEx) {
            var token: String? = null
            do {
                val resp = c.readRecords(
                    ReadRecordsRequest(
                        recordType = ExerciseSessionRecord::class,
                        timeRangeFilter = TimeRangeFilter.between(start, end),
                        pageToken = token
                    )
                )
                for (rec in resp.records) {
                    val sMs = rec.startTime.toEpochMilli()
                    val eMs = rec.endTime.toEpochMilli()
                    if (eMs <= sMs) continue
                    val id = "${ActivityTracker.HEALTH_CONNECT}e-${rec.metadata.id}"
                    val (avg, max, cnt) = hrStats(sMs, eMs)
                    val type = mapExerciseType(rec.exerciseType, rec.title)
                    out.add(
                        ActivityEvent(
                            id = id,
                            start = sMs,
                            end = eMs,
                            type = type,
                            avgHr = avg,
                            maxHr = max,
                            samples = cnt,
                            lastAt = eMs
                        )
                    )
                }
                token = resp.pageToken
            } while (token != null)
        }

        if (canSleep) {
            var token: String? = null
            do {
                val resp = c.readRecords(
                    ReadRecordsRequest(
                        recordType = SleepSessionRecord::class,
                        timeRangeFilter = TimeRangeFilter.between(start, end),
                        pageToken = token
                    )
                )
                for (rec in resp.records) {
                    val sMs = rec.startTime.toEpochMilli()
                    val eMs = rec.endTime.toEpochMilli()
                    if (eMs <= sMs) continue
                    val id = "${ActivityTracker.HEALTH_CONNECT}s-${rec.metadata.id}"
                    val (avg, max, cnt) = hrStats(sMs, eMs)
                    out.add(
                        ActivityEvent(
                            id = id,
                            start = sMs,
                            end = eMs,
                            type = ActivityTracker.TYPE_SLEEP,
                            avgHr = avg,
                            maxHr = max,
                            samples = cnt,
                            lastAt = eMs
                        )
                    )
                }
                token = resp.pageToken
            } while (token != null)
        }
        return out
    }

    private fun mapExerciseType(code: Int, title: String?): String = when (code) {
        ExerciseSessionRecord.EXERCISE_TYPE_WALKING -> "Gehen (Training)"
        ExerciseSessionRecord.EXERCISE_TYPE_RUNNING,
        ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL -> "Laufen"
        ExerciseSessionRecord.EXERCISE_TYPE_BIKING,
        ExerciseSessionRecord.EXERCISE_TYPE_BIKING_STATIONARY -> "Radfahren"
        ExerciseSessionRecord.EXERCISE_TYPE_HIKING -> "Wandern"
        ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL,
        ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_OPEN_WATER -> "Schwimmen"
        ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING,
        ExerciseSessionRecord.EXERCISE_TYPE_WEIGHTLIFTING -> "Krafttraining"
        ExerciseSessionRecord.EXERCISE_TYPE_BOXING -> "Boxen"
        ExerciseSessionRecord.EXERCISE_TYPE_MARTIAL_ARTS -> "Kampfsport"
        ExerciseSessionRecord.EXERCISE_TYPE_YOGA -> "Yoga"
        ExerciseSessionRecord.EXERCISE_TYPE_HIGH_INTENSITY_INTERVAL_TRAINING -> "Intervalltraining"
        ExerciseSessionRecord.EXERCISE_TYPE_TENNIS,
        ExerciseSessionRecord.EXERCISE_TYPE_BADMINTON,
        ExerciseSessionRecord.EXERCISE_TYPE_SQUASH,
        ExerciseSessionRecord.EXERCISE_TYPE_TABLE_TENNIS,
        ExerciseSessionRecord.EXERCISE_TYPE_RACQUETBALL -> "Schlägersport"
        ExerciseSessionRecord.EXERCISE_TYPE_ELLIPTICAL,
        ExerciseSessionRecord.EXERCISE_TYPE_ROWING_MACHINE,
        ExerciseSessionRecord.EXERCISE_TYPE_STAIR_CLIMBING -> "Ausdauertraining"
        else -> title?.trim()?.takeIf { it.isNotBlank() }?.take(30) ?: ActivityTracker.TYPE_TRAINING
    }

    /** Schreibt die Messwerte; gibt die Anzahl geschriebener Records zurueck. */
    suspend fun write(readings: List<GlucoseReading>): Int {
        if (readings.isEmpty() || !available()) return 0
        val zone = ZoneId.systemDefault()
        val recs = readings.map { r ->
            val instant = Instant.ofEpochMilli(r.timestampEpochMillis)
            BloodGlucoseRecord(
                time = instant,
                zoneOffset = zone.rules.getOffset(instant),
                level = BloodGlucose.milligramsPerDeciliter(r.valueMgDl.toDouble()),
                specimenSource = BloodGlucoseRecord.SPECIMEN_SOURCE_INTERSTITIAL_FLUID,
                relationToMeal = BloodGlucoseRecord.RELATION_TO_MEAL_UNKNOWN,
                mealType = MealType.MEAL_TYPE_UNKNOWN,
                metadata = Metadata.manualEntry()
            )
        }
        // In Paketen schreiben: Health Connect begrenzt die Groesse eines einzelnen Aufrufs.
        recs.chunked(BATCH).forEach { client().insertRecords(it) }
        return recs.size
    }

    private companion object { const val BATCH = 500 }
}
