package com.hemmachat.fixaudio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The TV keeps one sound delay for all its apps, so Fix Audio sets the person's own value as each app or HDMI input opens. */
class SoundTimingTest {
    private fun app(component: String, user: String = " 1000") =
        "12-17 09:52:17.062 I/wm_set_resumed_activity($user:  601): [0,$component,minimalResumeActivityLocked - onActivityStateChanged]"

    private fun input(id: Int, event: Int = 3) =
        "12-17 09:52:18.346 D/TclSoundSetting( 1000:  601): input_spdif_delay eventType=$event, currentInputId=$id, preInputId=16"

    private val prime = app("com.amazon.amazonvideo.livingroom/com.amazon.ignition.IgnitionActivity")
    private val netflix = app("com.netflix.ninja/.MainActivity")
    private val liveTv = app("com.tcl.tv/.TVActivity")
    private val fixAudio = app("com.hemmachat.fixaudio/.MainActivity")

    private val primeOnly = mapOf("com.amazon.amazonvideo.livingroom" to -100)
    private val hdmiOnly = mapOf("input:16" to -50)

    private fun timingsAfter(saved: Map<String, Int>, vararg lines: String): List<Int?> {
        val d = Detector()
        return lines.map { d.onLine(it); SoundTiming.wanted(d.source, saved) }
    }

    @Test
    fun primeAndNetflixGetTheirOwnTiming() {
        val both = primeOnly + ("com.netflix.ninja" to 30)
        assertEquals(listOf(null, -100, 30, -100), timingsAfter(both, input(21), prime, netflix, prime))
    }

    @Test
    fun withoutSavedTimingsTheTvIsLeftAlone() {
        assertEquals(listOf(null, null, null, null), timingsAfter(emptyMap(), input(21), prime, liveTv, input(16)))
    }

    /** Apps share one value in the TV, so an app without its own must not inherit Prime's. */
    @Test
    fun anAppWithoutATimingGetsZeroOnceAnotherAppHasOne() {
        assertEquals(listOf(null, 0), timingsAfter(primeOnly, input(21), netflix))
        assertEquals("a Blu-ray timing alone changes no app", listOf(null, null), timingsAfter(hdmiOnly, input(21), netflix))
    }

    /** Real order: the app opens 1.3 s before the sound leaves HDMI. Setting anything in between could land on the wrong one. */
    @Test
    fun waitsUntilTheSoundHasMoved() {
        assertEquals(listOf(null, -50, null, -100), timingsAfter(primeOnly + hdmiOnly, liveTv, input(16), prime, input(21)))
        assertEquals(listOf(null, -100, null, -50), timingsAfter(primeOnly + hdmiOnly, input(21), prime, liveTv, input(16)))
    }

    /** Changing the timing on Fix Audio's own screen still belongs to the film app underneath. */
    @Test
    fun openingFixAudioKeepsTheFilmApp() {
        assertEquals(listOf(null, -100, -100), timingsAfter(primeOnly, input(21), prime, fixAudio))
    }

    /** Apps that play no films stay off the Sound timing list, and opening one changes nothing. */
    @Test
    fun appsWithoutFilmsDoNotCount() {
        for (pkg in listOf("com.tcl.suspension", "com.tcl.guard", "com.tcl.gallery", "com.tcl.exhibit", "com.tcl.ocean.instructions",
            "com.tcl.t_solo", "com.android.vending", "com.google.android.play.games", "com.lonelycatgames.Xplore", "com.spocky.projengmenu")) {
            assertTrue(pkg, pkg in Detector.NOT_FILM_APPS)
            assertEquals(pkg, listOf(null, -100, -100), timingsAfter(primeOnly, input(21), prime, app("$pkg/.MainActivity")))
        }
        for (pkg in listOf("com.tcl.ui_mediaCenter", "com.tcl.browser", "com.tcl.waterfall.overseas", "com.netflix.ninja"))
            assertTrue("$pkg plays video", pkg !in Detector.NOT_FILM_APPS)
    }

    /** Disc and app with the same number are still two values in the TV: both must be set. */
    @Test
    fun sameNumberOnAnotherInputIsANewSource() {
        val d = Detector()
        listOf(liveTv, input(16)).forEach { d.onLine(it) }
        val disc = d.source
        listOf(prime, input(21)).forEach { d.onLine(it) }
        assertEquals(Source(16, "input:16"), disc)
        assertEquals(Source(21, "com.amazon.amazonvideo.livingroom"), d.source)
    }

    @Test
    fun soundbarTurningOnAlsoShowsTheInput() {
        val on = "12-17 09:41:26.495 D/TclAudioServiceEx( 1000:  601): input_spdif_delay STATE_ON currentInputId = 21"
        assertEquals(listOf(null, -100), timingsAfter(primeOnly, prime, on))
    }

    /** logcat -e only sees the message, not the tag. */
    @Test
    fun logFilterLetsTheseLinesThrough() {
        val filter = Regex(Detector.LOG_FILTER)
        for (line in listOf(prime, input(21))) assertTrue(line, filter.containsMatchIn(line.substringAfter("): ")))
    }

    @Test
    fun stepsStayInsideTheTvsRange() {
        assertEquals(-60, SoundTiming.step(-50, -1))
        assertEquals(10, SoundTiming.step(0, 1))
        assertEquals(-100, SoundTiming.step(-100, -1))
        assertEquals(300, SoundTiming.step(300, 1))
        assertEquals("a value set elsewhere lands on the next round step", -50, SoundTiming.step(-55, 1))
        assertEquals(-60, SoundTiming.step(-55, -1))
    }

    @Test
    fun hdmiPortGivesTheTvsSoundInput() {
        assertEquals("input:16", SoundTiming.sourceOfPort("com.tcl.tvinput/.TvPassThroughService/HW16"))
        assertEquals("a CEC device is not a port", null, SoundTiming.sourceOfPort("com.tcl.tvinput/.TvPassThroughService/HDMI200004"))
    }

    /** Google TV shows one icon per app (C7K, 2026-12-17), so Fix Audio's icon opens whichever screen is useful. */
    @Test
    fun fixAudioOpensTheTimingScreenOnlyAfterATvApp() {
        assertTrue(SoundTiming.opensFirst("com.amazon.amazonvideo.livingroom"))
        assertEquals("a silent disc needs the fix", false, SoundTiming.opensFirst("input:16"))
        assertEquals("not known: the fix, as always", false, SoundTiming.opensFirst(null))
    }

    @Test
    fun lastUsedComesFirstThenSavedThenByName() {
        val rows = listOf("y" to "YouTube", "n" to "Netflix", "p" to "Prime Video", "d" to "Disney+")
        assertEquals(listOf("n", "p", "d", "y"), SoundTiming.order(rows, lastUsed = "n", saved = setOf("p")).map { it.first })
    }

    /** From app/src/test/pict/appdelay.pict (`pict appdelay.pict /r:1 /e:appdelay.seed`). Expected results come from the plan, not from the code. */
    private val cases = listOf(
        // App Overlay Input Order Writer Saved Expected
        "YouTube None Apps AppFirst System PrimeOnly 0",
        "Netflix QuickPanel Apps AppFirst System Nothing none",
        "Netflix None Apps AppFirst System HdmiOnly none",
        "Prime QuickPanel Apps AppFirst System PrimeAndHdmi -100",
        "LiveTv None Hdmi AppFirst System PrimeAndHdmi -50",
        "Prime None Hdmi AppFirst System PrimeAndHdmi none",
        "YouTube Settings Hdmi InputFirst App HdmiOnly -50",
        "Prime QuickPanel Switching InputFirst App PrimeOnly none",
        "Prime Settings NeverSeen AppFirst App Nothing none",
        "LiveTv Settings Switching InputFirst System HdmiOnly none",
        "Netflix None Switching InputFirst App Nothing none",
        "YouTube QuickPanel NeverSeen InputFirst App PrimeAndHdmi none",
        "LiveTv QuickPanel Apps AppFirst App Nothing none",
        "Prime None NeverSeen AppFirst System HdmiOnly none",
        "Netflix Settings Hdmi InputFirst System PrimeOnly none",
        "LiveTv Settings NeverSeen InputFirst App PrimeOnly none",
        "YouTube QuickPanel Hdmi AppFirst System Nothing none",
        "Netflix Settings Apps InputFirst System PrimeAndHdmi 0",
        "YouTube Settings Switching AppFirst App PrimeAndHdmi none",
        "Netflix QuickPanel NeverSeen InputFirst App HdmiOnly none",
    )

    @Test
    fun pairwise() {
        val failures = cases.filter { case ->
            val f = case.split(" ")
            val opened = app(
                when (f[0]) {
                    "Prime" -> "com.amazon.amazonvideo.livingroom/com.amazon.ignition.IgnitionActivity"
                    "Netflix" -> "com.netflix.ninja/.MainActivity"
                    "YouTube" -> "com.google.android.youtube.tv/.MainActivity"
                    else -> "com.tcl.tv/.TVActivity"
                }, if (f[4] == "System") " 1000" else "u0_a82")
            val inputs = when (f[2]) {
                "Apps" -> listOf(input(21))
                "Hdmi" -> listOf(input(16))
                "Switching" -> listOf(input(21, event = 1))
                else -> emptyList()
            }
            val overlay = when (f[1]) {
                "Settings" -> listOf(app("com.android.tv.settings/com.tcl.settings.PictureActivity"))
                "QuickPanel" -> listOf(app("com.google.android.apps.tv.launcherx/.dashboard.DashboardHandler"))
                else -> emptyList()
            }
            val saved = (if ("Prime" in f[5]) primeOnly else emptyMap()) + (if ("Hdmi" in f[5]) hdmiOnly else emptyMap())
            val lines = (if (f[3] == "AppFirst") listOf(opened) + inputs else inputs + opened) + overlay
            timingsAfter(saved, *lines.toTypedArray()).last() != f[6].toIntOrNull()
        }
        assertEquals("cases with the wrong result", emptyList<String>(), failures)
    }
}
