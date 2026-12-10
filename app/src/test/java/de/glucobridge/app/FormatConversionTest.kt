package de.glucobridge.app

import de.glucobridge.app.ui.displayToMgDl
import de.glucobridge.app.ui.displayToTargetMgDl
import de.glucobridge.app.ui.mgDlToDisplay
import de.glucobridge.app.ui.targetMgDlToDisplay
import de.glucobridge.core.model.GlucoseUnit
import org.junit.Assert.assertEquals
import org.junit.Test

class FormatConversionTest {
    @Test
    fun round_trips_target_and_correction_factor_for_mg_dl_and_mmol_l() {
        assertEquals(45.0, mgDlToDisplay(45.0, GlucoseUnit.MG_DL), 1e-6)
        assertEquals(45.0, displayToMgDl(45.0, GlucoseUnit.MG_DL), 1e-6)
        assertEquals(110.0, targetMgDlToDisplay(110, GlucoseUnit.MG_DL), 1e-6)
        assertEquals(110, displayToTargetMgDl(110.0, GlucoseUnit.MG_DL))

        val cfMmol = mgDlToDisplay(36.0364, GlucoseUnit.MMOL_L)
        assertEquals(2.0, cfMmol, 0.01)
        assertEquals(36.0, displayToMgDl(2.0, GlucoseUnit.MMOL_L), 0.1)

        val targetMmol = targetMgDlToDisplay(108, GlucoseUnit.MMOL_L)
        assertEquals(6.0, targetMmol, 0.05)
        assertEquals(108, displayToTargetMgDl(6.0, GlucoseUnit.MMOL_L))
    }
}
