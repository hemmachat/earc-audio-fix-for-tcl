package com.hemmachat.fixaudio

import com.hemmachat.fixaudio.WatcherService.Companion.SPDIF_AUTO
import com.hemmachat.fixaudio.WatcherService.Companion.SPDIF_PASSTHROUGH
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Collections

class SpdifOrderTest {
    private val applied = Collections.synchronizedList(mutableListOf<Int>())

    private fun request(mode: Int, slowMs: Long = 0) = WatcherService.requestSpdifMode(mode) {
        Thread.sleep(slowMs)
        applied += it
    }

    /** HDMI → HDMI logs a release and an open about 10 ms apart; even a short Auto makes the TV redo its eARC output (TV log, 2026-12-16). */
    @Test
    fun hdmiToHdmiNeverGoesThroughAuto() {
        request(SPDIF_AUTO)
        Thread.sleep(10)
        request(SPDIF_PASSTHROUGH)
        Thread.sleep(1500)
        assertEquals(listOf(SPDIF_PASSTHROUGH), applied)
    }

    @Test
    fun leavingHdmiForAnAppSwitchesToAuto() {
        request(SPDIF_PASSTHROUGH)
        Thread.sleep(200)
        request(SPDIF_AUTO)
        Thread.sleep(1500)
        assertEquals(listOf(SPDIF_PASSTHROUGH, SPDIF_AUTO), applied)
    }

    /** Auto already being applied over a slow adb connection must not finish after a later Passthrough. */
    @Test
    fun slowAutoCannotOvertakeLaterPassthrough() {
        request(SPDIF_AUTO, slowMs = 800)
        Thread.sleep(800) // past the settle time, so Auto is under way
        request(SPDIF_PASSTHROUGH)
        Thread.sleep(1500)
        assertEquals(listOf(SPDIF_AUTO, SPDIF_PASSTHROUGH), applied)
    }
}
