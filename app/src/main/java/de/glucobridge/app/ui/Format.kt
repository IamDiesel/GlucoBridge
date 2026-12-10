package de.glucobridge.app.ui

import de.glucobridge.core.model.GlucoseUnit
import java.util.Locale
import kotlin.math.roundToInt

internal const val MG_DL_PER_MMOL_L = 18.0182

/** Wert in der gewaehlten Anzeige-Einheit (intern immer mg/dL). */
internal fun formatGlucose(mgdl: Int, unit: GlucoseUnit): String =
    if (unit == GlucoseUnit.MG_DL) mgdl.toString() else String.format(Locale.GERMANY, "%.1f", mgdl / MG_DL_PER_MMOL_L)

internal fun unitLabel(unit: GlucoseUnit): String =
    if (unit == GlucoseUnit.MG_DL) "mg/dL" else "mmol/L"

internal fun mgDlToDisplay(mgDl: Double, unit: GlucoseUnit): Double =
    if (unit == GlucoseUnit.MMOL_L) ((mgDl / MG_DL_PER_MMOL_L) * 100.0).roundToInt() / 100.0 else mgDl

internal fun displayToMgDl(displayValue: Double, unit: GlucoseUnit): Double =
    if (unit == GlucoseUnit.MMOL_L) displayValue * MG_DL_PER_MMOL_L else displayValue

internal fun targetMgDlToDisplay(mgDl: Int, unit: GlucoseUnit): Double =
    if (unit == GlucoseUnit.MMOL_L) ((mgDl / MG_DL_PER_MMOL_L) * 10.0).roundToInt() / 10.0 else mgDl.toDouble()

internal fun displayToTargetMgDl(displayValue: Double, unit: GlucoseUnit): Int =
    if (unit == GlucoseUnit.MMOL_L) (displayValue * MG_DL_PER_MMOL_L).roundToInt() else displayValue.roundToInt()
