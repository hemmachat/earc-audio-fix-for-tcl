package com.hemmachat.fixaudio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DetectorTest {
    private fun tx(t: String, ch: Int, khz: Long, mode: String) = listOf(
        "10-16 $t I/        ( root:  369): [HAL_AUDIO_eARC_TxOutputSetSequence][9647]DIGITAL_TX eARC ATOP ChCount = $ch, Freq = $khz",
        "10-16 $t I/        ( root:  369): [HAL_AUDIO_eARC_TxOutputSetSequence][9758]u8eARC_mode == SPDIF_OUT_$mode",
    )

    private fun input(t: String, type: String, rate: Long, ch: Int, user: String = "mediacodec") =
        "10-16 $t I/C2MtkHdmiCap($user:  469): preCheck: Config update !!! outMediaType = $type, sampleRateInfo = $rate, channelCountInfo = $ch"

    private fun Detector.feed(lines: List<String>) = lines.count { onLine(it) }

    @Test
    fun realSilentTrueHdLogTriggersOneFix() {
        val d = Detector()
        val lines = javaClass.getResource("/silent-truehd.log")!!.readText().lines()
        assertEquals("no fix while the menu sound is playing", 0, d.feed(lines))
        // TrueHD detected at 20:33:59.250; no eARC setup follows
        assertTrue(d.tick(Detector.timeOf("10-16 20:34:02.000")!!))
        assertEquals("com.tcl.tvinput/.TvPassThroughService/HDMI200004", d.lastInput)
    }

    /** Replays log lines with a tick every second in between, like WatcherService. Returns fix times. */
    private fun Detector.replay(lines: List<String>): List<Long> {
        val fixes = mutableListOf<Long>()
        var clock: Long? = null
        for (line in lines) {
            val t = Detector.timeOf(line) ?: continue
            var c = clock ?: t
            while (c + 1000 <= t) { c += 1000; if (tick(c)) fixes += c }
            clock = c
            if (onLine(line)) fixes += t
        }
        clock?.let { c -> for (i in 1..10) if (tick(c + i * 1000)) fixes += c + i * 1000 }
        return fixes
    }

    @Test
    fun realWakeFromStandbyLogFixesOnceAfterTrueHd() {
        val lines = javaClass.getResource("/wake-from-standby.log")!!.readText().lines()
        val fixes = Detector().replay(lines)
        // TrueHD detected 21:02:47.822 with output stuck at 2ch 48kHz PCM; "audio/none" while loading must not trigger
        assertEquals(1, fixes.size)
        val trueHd = Detector.timeOf("10-16 21:02:47.822")!!
        assertTrue(fixes[0] in trueHd + 2500..trueHd + 3500) // 2.5 s grace + up to one 1 s tick
    }

    @Test
    fun realDtsLogFixesOnce() {
        val lines = javaClass.getResource("/dts-silent.log")!!.readText().lines()
        val fixes = Detector().replay(lines)
        // DTS detected 21:09:08.502 with output stuck at 2ch 48kHz PCM
        assertEquals(1, fixes.size)
        val dts = Detector.timeOf("10-16 21:09:08.502")!!
        assertTrue(fixes[0] in dts + 2500..dts + 3500)
    }

    @Test
    fun realDtsMenuToFilmLogFixesOnceAndLeavesDolbyMenuAlone() {
        // recorded live (logcat -v time,uid) during the final on-TV test; the real app fixed it at 21:43:55.788
        val lines = javaClass.getResource("/dts-menu-to-film.log")!!.readText().lines()
        val fixes = Detector().replay(lines)
        assertEquals(1, fixes.size)
        val dts = Detector.timeOf("10-16 21:43:53.013")!!
        assertTrue(fixes[0] in dts + 2500..dts + 3500)
    }

    @Test
    fun realLanguageSwitchesAreFixedEvenAfterEarlierFixesThatWorked() {
        val d = Detector()
        // an earlier silence at 07:50, fixed, and the output then matched (as on the TV that morning)
        d.feed(tx("07:50:40.000", 2, 48, "PCM"))
        d.onLine(input("07:50:41.000", "audio/vnd.dolby.mlp", 192000, 2))
        assertTrue(d.tick(Detector.timeOf("10-16 07:50:44.000")!!))
        d.feed(tx("07:50:50.502", 8, 192, "NONPCM"))
        d.onLine(input("07:50:51.000", "audio/vnd.dolby.mlp", 192000, 2))
        // recorded live (logcat -v time,uid): DTS 48k on a PCM output at 07:52:38, TrueHD on a PCM output at 07:53:07
        val lines = javaClass.getResource("/language-switch.log")!!.readText().lines()
        val fixes = d.replay(lines)
        assertEquals(2, fixes.size)
        assertTrue(fixes[0] in Detector.timeOf("10-16 07:52:38.771")!! + 2500..Detector.timeOf("10-16 07:52:38.771")!! + 3500)
        val trueHd = Detector.timeOf("10-16 07:53:07.399")!!
        assertTrue("third fix in 5 minutes must not be blocked", fixes[1] in trueHd + 2500..trueHd + 3500)
    }

    @Test
    fun laterLineDoesNotHideAnOverdueFormat() {
        val d = Detector()
        d.feed(tx("21:10:00.000", 2, 48, "PCM"))
        d.onLine(input("21:10:26.376", "audio/vnd.dts", 192000, 2))
        // no ticks ran; the next line arrives 6 s later
        assertTrue(d.onLine(input("21:10:32.555", "audio/raw", 48000, 2)))
    }

    @Test
    fun linesWrittenByAppsOrShellAreIgnored() {
        val d = Detector()
        d.feed(tx("21:10:00.000", 2, 48, "PCM"))
        d.onLine(input("21:10:01.000", "audio/vnd.dts", 192000, 2, user = "u0_a123"))
        d.onLine(input("21:10:01.000", "audio/vnd.dts", 192000, 2, user = "shell"))
        assertFalse(d.tick(Detector.timeOf("10-16 21:10:10.000")!!))
    }

    @Test
    fun numericUsersAreTrustedOnlyBelowAppRange() {
        assertTrue(Detector.fromSystem("10-16 21:13:23.014 D/TvInputManagerService( 1000:  542): x"))
        assertTrue(Detector.fromSystem("10-16 21:13:23.014 I/        ( root:  369): x"))
        assertFalse(Detector.fromSystem("10-16 21:13:23.014 I/C2MtkHdmiCap( 2000:12730): x"))
        assertFalse(Detector.fromSystem("10-16 21:13:23.014 I/C2MtkHdmiCap(10123:12730): x"))
        assertFalse(Detector.fromSystem("10-16 21:13:23.014 I/C2MtkHdmiCap(u0_a123:12730): x"))
        assertFalse(Detector.fromSystem("10-16 21:13:23.014 I/C2MtkHdmiCap(  469): no user shown"))
    }

    @Test
    fun bitstreamFormatResolvedSignalsSyncFix() {
        val d = Detector()
        d.feed(tx("20:35:00.000", 2, 48, "PCM"))
        d.onLine(input("20:35:01.000", "audio/vnd.dolby.mlp", 192000, 2))
        d.feed(tx("20:35:01.500", 8, 192, "NONPCM"))
        assertFalse("no audio fix needed", d.tick(Detector.timeOf("10-16 20:35:10.000")!!))
        assertTrue("MEMC toggle needed", d.consumeSyncFix())
        assertFalse("consumed", d.consumeSyncFix())
    }

    @Test
    fun pcmFormatResolvedDoesNotSignalSyncFix() {
        val d = Detector()
        d.feed(tx("20:35:00.000", 2, 48, "PCM"))
        d.onLine(input("20:35:01.000", "audio/raw", 48000, 2))
        assertFalse(d.tick(Detector.timeOf("10-16 20:35:10.000")!!))
        assertFalse("no MEMC toggle for PCM menu sound", d.consumeSyncFix())
    }

    @Test
    fun silenceFixDoesNotSignalSyncFix() {
        val d = Detector()
        d.feed(tx("20:35:00.000", 2, 48, "PCM"))
        d.onLine(input("20:35:01.000", "audio/vnd.dolby.mlp", 192000, 2))
        assertTrue("audio fix needed", d.tick(Detector.timeOf("10-16 20:35:10.000")!!))
        assertFalse("audio fix handles MEMC", d.consumeSyncFix())
    }

    @Test
    fun dtsFormatResolvedSignalsSyncFix() {
        val d = Detector()
        d.feed(tx("20:35:00.000", 2, 48, "PCM"))
        d.onLine(input("20:35:01.000", "audio/vnd.dts", 192000, 2))
        d.feed(tx("20:35:01.500", 8, 192, "NONPCM"))
        assertFalse(d.tick(Detector.timeOf("10-16 20:35:10.000")!!))
        assertTrue("MEMC toggle needed for DTS too", d.consumeSyncFix())
    }

    @Test
    fun oversizedNumbersAreSkippedWithoutThrowing() {
        val d = Detector()
        d.feed(tx("21:10:00.000", 2, 48, "PCM"))
        d.onLine(input("21:10:01.000", "audio/vnd.dts", 192000, 2))
        d.feed(tx("21:10:01.500", 99999999, 999999999999, "NONPCM"))
        // the bad line didn't count as a matching eARC setup, and nothing threw
        assertTrue(d.tick(Detector.timeOf("10-16 21:10:05.000")!!))
    }

    @Test
    fun inputIdsWithShellCharactersAreNotRemembered() {
        val d = Detector()
        d.onLine("10-16 21:10:00.000 D/TvInputManagerService( 1000:  542): createSessionInternalLocked(inputId=a/b/HDMI1'x, sessionId=1)")
        assertEquals(null, d.lastInput)
        d.onLine("10-16 21:10:01.000 D/TvInputManagerService( 1000:  542): createSessionInternalLocked(inputId=com.tcl.tvinput/.TvPassThroughService/HDMI200004, sessionId=1)")
        assertEquals("com.tcl.tvinput/.TvPassThroughService/HDMI200004", d.lastInput)
        // an HDMI port without a CEC device is named after the hardware input
        d.onLine("10-16 21:10:02.000 D/TvInputManagerService( 1000:  542): createSessionInternalLocked(inputId=com.tcl.tvinput/.TvPassThroughService/HW16, sessionId=2)")
        assertEquals("com.tcl.tvinput/.TvPassThroughService/HW16", d.lastInput)
    }

    @Test
    fun hdmiInputChangeTracking() {
        val d = Detector()
        assertFalse(d.onHdmiInput)
        assertFalse(d.hdmiInputChanged)

        // opening an HDMI input sets onHdmiInput
        d.onLine("10-16 21:10:00.000 D/TvInputManagerService( 1000:  542): createSessionInternalLocked(inputId=com.tcl.tvinput/.TvPassThroughService/HDMI200004, sessionId=1)")
        assertTrue(d.onHdmiInput)
        assertTrue(d.consumeHdmiInputChanged())
        assertFalse("consumed", d.consumeHdmiInputChanged())

        // opening another HDMI input stays on
        d.onLine("10-16 21:10:01.000 D/TvInputManagerService( 1000:  542): createSessionInternalLocked(inputId=com.tcl.tvinput/.TvPassThroughService/HW16, sessionId=2)")
        assertTrue(d.onHdmiInput)
        assertFalse("already on HDMI, no change", d.consumeHdmiInputChanged())

        // releasing the session clears onHdmiInput
        d.onLine("10-16 21:29:00.959 D/TvInputManagerService( 1000:  542): releaseSession(sessionToken=android.os.Binder@2075d08)")
        assertFalse(d.onHdmiInput)
        assertTrue(d.consumeHdmiInputChanged())
        assertFalse("consumed", d.consumeHdmiInputChanged())

        // another release while already off doesn't trigger
        d.onLine("10-16 21:29:05.000 D/TvInputManagerService( 1000:  542): releaseSession(sessionToken=android.os.Binder@abc)")
        assertFalse(d.onHdmiInput)
        assertFalse("already off HDMI, no change", d.consumeHdmiInputChanged())
    }

    @Test
    fun noAudioWhileLoadingIsLeftAlone() {
        val d = Detector()
        d.feed(tx("21:02:38.272", 2, 48, "PCM"))
        d.onLine(input("21:02:39.235", "audio/none", 0, 2))
        assertFalse(d.tick(Detector.timeOf("10-16 21:02:45.000")!!))
    }

    @Test
    fun trueHdWithMatchingOutputIsLeftAlone() {
        val d = Detector()
        d.feed(tx("20:35:00.000", 2, 48, "PCM"))
        d.onLine(input("20:35:01.000", "audio/vnd.dolby.mlp", 192000, 2))
        d.feed(tx("20:35:01.500", 8, 192, "NONPCM"))
        assertFalse(d.tick(Detector.timeOf("10-16 20:35:10.000")!!))
    }

    @Test
    fun trueHdOnA48kHzBitstreamOutputIsFixed() {
        val d = Detector()
        d.feed(tx("20:40:17.211", 2, 48, "NONPCM"))
        d.onLine(input("20:40:18.000", "audio/vnd.dolby.mlp", 192000, 2))
        assertTrue(d.tick(Detector.timeOf("10-16 20:40:21.000")!!))
    }

    @Test
    fun stereoPcmMenuIsLeftAlone() {
        val d = Detector()
        d.feed(tx("20:33:58.294", 2, 48, "PCM"))
        d.onLine(input("20:33:57.909", "audio/raw", 192000, 2))
        assertFalse(d.tick(Detector.timeOf("10-16 20:34:05.000")!!))
    }

    @Test
    fun stopsAfterTwoFixesInFiveMinutes() {
        val d = Detector()
        d.feed(tx("21:00:00.000", 2, 48, "PCM"))
        var fixes = 0
        for (min in 1..4) {
            d.onLine(input("21:0$min:00.000", "audio/vnd.dolby.mlp", 192000, 2))
            if (d.tick(Detector.timeOf("10-16 21:0$min:05.000")!!)) fixes++
        }
        assertEquals(2, fixes)
    }

    private fun motionSet(level: Int, act: Int = 2, user: String = " root") =
        "12-17 13:02:14.017 I/VIDEOFUNC($user:  683): TclPqManager [setMemcConfig,1585] type is [0],value is [$level], act is [$act], ret is [1]"

    /** The TV's menu only sets the level. With the main switch stuck on off, the menu jumps back to Off (C7K, 2026-12-17). */
    @Test
    fun pickingAMotionLevelInTheMenuIsNoticedOnce() {
        for (level in 0..6) for (act in 0..2) for (user in listOf(" root", " 1000", "shell", "u0_a12")) {
            val d = Detector()
            d.onLine(motionSet(level, act, user))
            val picked = level > 0 && act == 2 && user in listOf(" root", " 1000")
            assertEquals("level=$level act=$act user=$user", picked, d.consumeMotionPicked())
            assertFalse(d.consumeMotionPicked())
        }
    }

    @Test
    fun motionPickedThenOffLeavesItOff() {
        val d = Detector()
        d.onLine(motionSet(1)); d.onLine(motionSet(0))
        assertFalse(d.consumeMotionPicked())
    }

    @Test
    fun theLogFilterLetsTheMotionLineThrough() = assertTrue(Regex(Detector.LOG_FILTER).containsMatchIn(motionSet(1)))
}
