package de.glucobridge.app.export

import de.glucobridge.core.model.GlucoseReading
import de.glucobridge.core.model.Trend
import java.time.Instant

/**
 * Reine Formatierer (kein I/O). Glukose wird in mg/dL exportiert (Standard fuer LOINC 2339-0
 * und Nightscout sgv). Eingaben sind ausschliesslich Zahlen/feste Strings -> kein JSON-Escaping noetig.
 *
 * Jedes Format gibt es zweimal: als String (kleine Mengen, z. B. Upload) und als write…-Variante,
 * die direkt in eine Datei schreibt - so passt auch der komplette Verlauf, ohne ihn als einen
 * riesigen String im Speicher zu halten.
 */
object GlucoseExporters {

    private fun iso(ts: Long): String = Instant.ofEpochMilli(ts).toString()  // UTC ISO-8601

    fun csv(readings: List<GlucoseReading>): String = buildString { writeCsv(this, readings) }

    fun writeCsv(out: Appendable, readings: List<GlucoseReading>) {
        out.append("timestamp_iso,epoch_ms,mg_dl,trend\n")
        for (r in readings) {
            out.append(iso(r.timestampEpochMillis)).append(',')
                .append(r.timestampEpochMillis.toString()).append(',')
                .append(r.valueMgDl.toString()).append(',')
                .append(r.trend.name).append('\n')
        }
    }

    /** HL7 FHIR R4 Bundle (collection) aus Observation-Ressourcen (LOINC 2339-0, mg/dL). */
    fun fhirBundle(readings: List<GlucoseReading>): String = buildString { writeFhirBundle(this, readings) }

    fun writeFhirBundle(out: Appendable, readings: List<GlucoseReading>) {
        out.append("{\"resourceType\":\"Bundle\",\"type\":\"collection\",\"entry\":[")
        readings.forEachIndexed { i, r ->
            if (i > 0) out.append(',')
            out.append("{\"resource\":{")
            out.append("\"resourceType\":\"Observation\",\"status\":\"final\",")
            out.append("\"category\":[{\"coding\":[{\"system\":\"http://terminology.hl7.org/CodeSystem/observation-category\",\"code\":\"laboratory\"}]}],")
            out.append("\"code\":{\"coding\":[{\"system\":\"http://loinc.org\",\"code\":\"2339-0\",\"display\":\"Glucose [Mass/volume] in Blood\"}]},")
            out.append("\"effectiveDateTime\":\"").append(iso(r.timestampEpochMillis)).append("\",")
            out.append("\"valueQuantity\":{\"value\":").append(r.valueMgDl.toString())
            out.append(",\"unit\":\"mg/dL\",\"system\":\"http://unitsofmeasure.org\",\"code\":\"mg/dL\"}")
            out.append("}}")
        }
        out.append("]}")
    }

    /** Nightscout `entries` (sgv). direction gemappt aus dem Trend. */
    fun nightscoutEntries(readings: List<GlucoseReading>): String = buildString { writeNightscoutEntries(this, readings) }

    fun writeNightscoutEntries(out: Appendable, readings: List<GlucoseReading>) {
        out.append('[')
        readings.forEachIndexed { i, r ->
            if (i > 0) out.append(',')
            out.append("{\"type\":\"sgv\",\"sgv\":").append(r.valueMgDl.toString())
            out.append(",\"date\":").append(r.timestampEpochMillis.toString())
            out.append(",\"dateString\":\"").append(iso(r.timestampEpochMillis)).append("\"")
            out.append(",\"direction\":\"").append(nsDirection(r.trend)).append("\"")
            out.append(",\"device\":\"GlucoBridge\"}")
        }
        out.append(']')
    }

    private fun nsDirection(t: Trend): String = when (t) {
        Trend.RISING_QUICK -> "DoubleUp"
        Trend.RISING -> "SingleUp"
        Trend.STABLE -> "Flat"
        Trend.FALLING -> "SingleDown"
        Trend.FALLING_QUICK -> "DoubleDown"
        Trend.UNKNOWN -> "NONE"
    }
}
