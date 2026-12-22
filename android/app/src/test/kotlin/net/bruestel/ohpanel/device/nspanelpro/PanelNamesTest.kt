package net.bruestel.ohpanel.device.nspanelpro

import org.junit.Assert.assertEquals
import org.junit.Test

/** The model by the eWeLink app's UIID (PanelNames): the known ones, an unknown one, none. */
class PanelNamesTest {
    @Test fun known() {
        assertEquals("NSPanel Pro" to 1, PanelNames.of(195, "x"))
        assertEquals("NSPanel Pro 120" to 1, PanelNames.of(228, null))
        assertEquals("NSPanel Pro Gen2" to 2, PanelNames.of(278, "SN-RK3326S-NSP86PR-01(278)"))
    }

    @Test fun unknownUiid() {
        assertEquals("Unknown (UIID 219, Coolkit_219)" to 0, PanelNames.of(219, "Coolkit_219"))
        assertEquals("Unknown (UIID 999)" to 0, PanelNames.of(999, null))
    }

    @Test fun none() {
        assertEquals("Unknown" to 0, PanelNames.of(null, null))
    }
}
