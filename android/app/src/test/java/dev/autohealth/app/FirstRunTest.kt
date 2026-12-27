package dev.autohealth.app

import org.junit.Assert.*
import org.junit.Test

class FirstRunTest {
    @Test fun phoneNumbersAndOldUsernames() {
        val number = localPhone("+86 139-0000-0001")
        assertTrue(isMobile(number))
        assertFalse(isMobile("12900000001"))
        assertFalse(isMobile("139000000012"))
        assertFalse(isMobile("1390000000a"))
        assertEquals("139••••0001", maskedAccount(number))
        assertEquals("owner", maskedAccount("owner"))
    }

    @Test fun movingTheRulerUsesTenthsAndStopsAtBothEnds() {
        assertEquals(1700, rulerTick(1700, 0.4f, 4000))
        assertEquals(1701, rulerTick(1700, 0.6f, 4000))
        assertEquals(628, rulerTick(650, -22.3f, 9999))
        assertEquals(1, rulerTick(10, -50f, 4000))
        assertEquals(4000, rulerTick(3990, 50f, 4000))
        assertEquals(62.8, setupMeasurement("62,8", 999.9)!!, 0.001)
    }

    @Test fun rejectInvalidMeasurementsInsteadOfSilentlyRounding() {
        assertEquals(168.5, setupMeasurement("168.5", 400.0)!!, 0.001)
        for (text in listOf("0", "401", "70.02", "1e2", "NaN", "-", "")) {
            assertNull(setupMeasurement(text, 400.0))
        }
    }
}
