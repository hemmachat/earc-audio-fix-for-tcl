package com.hemmachat.fixaudio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.media.tv.TvContract
import android.util.Log
import dadb.AdbKeyPair
import dadb.Dadb
import java.io.File
import java.time.LocalTime
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Automatic mode: watches the TV's log through its own adb port (USB debugging must stay on; on TCL TVs it also opens adb on port 5555)
 * and reopens the HDMI input (through its other id, or Home → reselect) when the eARC output isn't set up for a new audio format.
 */
class WatcherService : Service() {
    private val detector = Detector()
    private val ticker = Executors.newSingleThreadScheduledExecutor()

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("watch", "Audio watcher", NotificationManager.IMPORTANCE_MIN))
        startForeground(1, Notification.Builder(this, "watch")
            .setContentTitle("Watching for silent eARC audio")
            .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .build())
        // one watcher per process, even if Android recreates the service
        if (!watching) {
            watching = true
            thread(name = "watch") { watchLoop() }
            ticker.scheduleAtFixedRate({
                // an uncaught exception would silently cancel all future ticks
                try {
                    val now = LocalTime.now().toNanoOfDay() / 1_000_000
                    val needsFix = synchronized(detector) { detector.tick(now) }
                    if (needsFix) fix()
                    else if (synchronized(detector) { detector.consumeSyncFix() }) syncOnly()
                    updateTiming()
                } catch (e: Throwable) {
                    Log.e(TAG, "tick failed", e)
                }
            }, 1, 1, TimeUnit.SECONDS)
        }
        return START_STICKY
    }

    private fun watchLoop() {
        while (watching) {
            try {
                val key = keyPair()
                // first run shows the TV's "Allow USB debugging?" prompt; give up after 60 s so a missed prompt is asked again
                waitingForAllow = true
                Dadb.create("127.0.0.1", 5555, key, 2000, 60_000).use {
                    it.shell("echo ok")
                    // TCL blocks apps from starting on boot/update unless they have its AUTO_START app op;
                    // grant it to ourselves only (fails harmlessly on TVs without this op)
                    it.shell("appops set $packageName AUTO_START allow")
                    // after boot Android only lets battery-optimisation-exempt apps start a foreground service
                    // from the background (no battery on a TV, so this costs nothing)
                    it.shell("cmd deviceidle whitelist +$packageName")
                }
                waitingForAllow = false
                File(filesDir, ALLOWED_FILE).createNewFile()
                Dadb.create("127.0.0.1", 5555, key).use { dadb ->
                    connection = dadb
                    Log.i(TAG, "connected to TV adb, key ${keyFingerprint(this)}")
                    // what is open right now, in case the app starts after the film app did
                    dadb.shell("logcat -b all -v time,uid -d -e 'currentInputId|onActivityStateChanged'").output.lines()
                        .forEach { synchronized(detector) { detector.onLine(it) } }
                    updateTiming()
                    // -T 1: only new lines, so old log entries never trigger a fix; uid shows who wrote each line
                    dadb.open("shell:logcat -b all -v time,uid -T 1 -e '${Detector.LOG_FILTER}'").use { stream ->
                        while (true) {
                            val line = stream.source.readUtf8Line() ?: break
                            val (needsFix, input) = synchronized(detector) { detector.onLine(line) to detector.lastInput }
                            input?.let { MainActivity.saveInput(this, it) }
                            if (needsFix) fix()
                            else if (synchronized(detector) { detector.consumeSyncFix() }) syncOnly()
                            if (synchronized(detector) { detector.consumeMotionPicked() }) repairMotion(this)
                            val spdifSwitch = synchronized(detector) {
                                if (detector.consumeHdmiInputChanged()) detector.onHdmiInput else null
                            }
                            if (spdifSwitch != null) {
                                val mode = if (spdifSwitch) SPDIF_PASSTHROUGH else SPDIF_AUTO
                                Log.i(TAG, "HDMI input ${if (spdifSwitch) "active" else "released"}: switching spdif to $mode")
                                setSpdifMode(this, mode)
                            }
                            updateTiming()
                        }
                    }
                }
            } catch (e: Exception) {
                // adb off, not yet allowed on the TV, or the TV went to standby: retry
                Log.w(TAG, "adb connection lost: $e")
            }
            connection = null
            waitingForAllow = false
            if (watching) Thread.sleep(5000)
        }
    }

    private var lastTiming: Pair<Source, Int>? = null

    /** Sets the person's sound timing for the app or HDMI input that is playing. Called after each log line and every second. */
    private fun updateTiming() {
        val wanted = wantedTiming()
        synchronized(spdifThread) {
            if (connection == null || wanted == lastTiming) return
            lastTiming = wanted
        }
        val (source, ms) = wanted ?: return
        spdifThread.execute {
            try {
                Dadb.create("127.0.0.1", 5555, keyPair(), 2000, 15_000).use {
                    val stored = { it.shell("settings get system $TIMING_SETTING${source.input}").output.trim() }
                    if (stored() != "$ms") {
                        ensureDex(this, it, "spdifdelay.dex")
                        // shortcut: checked just before setting; the sound could still move during the ~0.2 s this takes
                        if (wantedTiming() != wanted) return@execute
                        val out = it.shell("$SPDIF_DELAY_CMD $ms").output.trim().replace('\n', ' ')
                        Log.i(TAG, "sound timing for ${source.key}: $out")
                    }
                    refused = if (stored() == "$ms") refused - source.key else refused + (source.key to ms)
                }
            } catch (e: Exception) {
                Log.w(TAG, "sound timing failed: $e")
                synchronized(spdifThread) { lastTiming = null } // try again on the next tick
            }
        }
    }

    private fun wantedTiming(): Pair<Source, Int>? {
        val source = synchronized(detector) { detector.source } ?: return null
        lastSource = source.key
        return SoundTiming.wanted(source, MainActivity.savedTimings(this))?.let { source to it }
    }

    @Volatile private var lastSyncOnlyMs = 0L

    private fun syncOnly() {
        val now = System.currentTimeMillis()
        if (now - lastSyncOnlyMs < 30_000) return
        lastSyncOnlyMs = now
        Log.i(TAG, "bitstream format change resolved, toggling MEMC for sync")
        fixSync(this)
    }

    private fun fix() {
        val input = MainActivity.savedInput(this)
        Log.i(TAG, "eARC output not set up for new audio format: reselecting $input")
        if (input == null) return
        val open = { id: String -> "am start -a android.intent.action.VIEW -d '${TvContract.buildChannelUriForPassthroughInput(id)}'" }
        // switching to the port's other id skips the Home screen; without one, leave the input and come back
        val cmd = MainActivity.samePortInput(this, input)?.let(open) ?: "input keyevent KEYCODE_HOME; sleep 3; ${open(input)}"
        val ctx = this
        // own connection with a 30 s timeout (audio fix + MEMC toggle)
        thread(name = "fix") {
            try {
                Dadb.create("127.0.0.1", 5555, keyPair(), 2000, 30_000).use {
                    it.shell(cmd)
                    Thread.sleep(2000) // let PQ pipeline settle after input switch
                    ensureDex(ctx, it, MEMC_DEX)
                    val memcOut = it.shell(MEMC_TOGGLE_CMD).output.trim()
                    Log.i(TAG, "MEMC toggle: $memcOut")
                }
                Log.i(TAG, "fix done")
            } catch (e: Exception) {
                Log.w(TAG, "fix failed: $e")
            }
        }
    }

    private fun keyPair() = keyPairFor(this)

    override fun onDestroy() {
        watching = false
        ticker.shutdownNow()
        // unblocks the log read so the watch thread ends
        connection?.close()
    }

    companion object {
        const val TAG = "FixAudio"
        const val ALLOWED_FILE = "adb-allowed"
        // new name whenever the tool changes: ensureDex only copies a file the TV doesn't have yet
        private const val MEMC_DEX = "memc3.dex"
        private const val MEMC_CMD = "CLASSPATH=/data/local/tmp/$MEMC_DEX:/system_ext/framework/com.tcl.tv.display.jar app_process / MemcToggle"
        const val MEMC_TOGGLE_CMD = "$MEMC_CMD toggle"
        const val SPDIF_MODE_CMD = "CLASSPATH=/data/local/tmp/spdifmode.dex:/apex/com.tcl.tcore/javalib/tcl-framework.jar app_process / SpdifModeToggle"
        const val SPDIF_DELAY_CMD = "CLASSPATH=/data/local/tmp/spdifdelay.dex:/apex/com.tcl.tcore/javalib/tcl-framework.jar app_process / SpdifDelay"
        const val TIMING_SETTING = "tcl_sys_audio_spdif_delay_" // + sound input; the TV keeps one value each
        const val SPDIF_PASSTHROUGH = 4
        const val SPDIF_AUTO = 3
        @Volatile var waitingForAllow = false
        @Volatile private var watching = false
        @Volatile private var connection: Dadb? = null
        val automaticMode get() = connection != null
        /** Key of the app or HDMI input that played last. */
        @Volatile var lastSource: String? = null
            private set
        /** Timings this TV didn't take, by key. */
        @Volatile var refused = emptyMap<String, Int>()
            private set

        fun keyPairFor(c: android.content.Context): AdbKeyPair {
            val priv = File(c.filesDir, "adbkey")
            val pub = File(c.filesDir, "adbkey.pub")
            if (!priv.exists()) AdbKeyPair.generate(priv, pub)
            return AdbKeyPair.read(priv, pub)
        }

        fun ensureDex(c: android.content.Context, dadb: Dadb, name: String) {
            val check = dadb.shell("[ -f /data/local/tmp/$name ] && echo y").output.trim()
            if (check == "y") return
            val tmp = File(c.cacheDir, name)
            c.assets.open(name).use { src -> tmp.outputStream().use { src.copyTo(it) } }
            dadb.push(tmp, "/data/local/tmp/$name", 420, tmp.lastModified())
            tmp.delete()
            Log.i(TAG, "pushed $name to TV")
        }

        private const val AUTO_SETTLE_MS = 500L
        private val spdifThread = Executors.newSingleThreadExecutor() // one thread, so modes land in the order requested
        @Volatile private var wantedSpdif = 0

        /** HDMI → HDMI asks for Auto, then Passthrough ~10 ms later. Auto waits and is dropped if replaced: even a short Auto makes the TV redo its eARC output. */
        fun requestSpdifMode(mode: Int, apply: (Int) -> Unit) {
            wantedSpdif = mode
            spdifThread.execute {
                if (mode == SPDIF_AUTO) Thread.sleep(AUTO_SETTLE_MS)
                if (wantedSpdif == mode) apply(mode)
            }
        }

        fun setSpdifMode(c: android.content.Context, mode: Int) {
            requestSpdifMode(mode) {
                try {
                    Dadb.create("127.0.0.1", 5555, keyPairFor(c), 2000, 15_000).use {
                        ensureDex(c, it, "spdifmode.dex")
                        val out = it.shell("$SPDIF_MODE_CMD set $mode").output.trim()
                        Log.i(TAG, "spdif mode: $out")
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "spdif mode switch failed: $e")
                }
            }
        }

        /** Toggle MEMC off and back on to fix audio/video sync drift. Safe to call from any context with adb access. */
        fun fixSync(c: android.content.Context, settleDelayMs: Long = 0) {
            thread(name = "fix-sync") {
                try {
                    if (settleDelayMs > 0) Thread.sleep(settleDelayMs)
                    Dadb.create("127.0.0.1", 5555, keyPairFor(c), 2000, 30_000).use {
                        ensureDex(c, it, MEMC_DEX)
                        val memcOut = it.shell(MEMC_TOGGLE_CMD).output.trim()
                        Log.i(TAG, "MEMC toggle: $memcOut")
                    }
                    Log.i(TAG, "sync fix done")
                } catch (e: Exception) {
                    Log.w(TAG, "sync fix failed: $e")
                }
            }
        }

        /** Versions before 2.6 could leave the TV's hidden main Motion switch off, and the TV's menu can't turn it back on. */
        fun repairMotion(c: android.content.Context) {
            thread(name = "repair-motion") {
                try {
                    Dadb.create("127.0.0.1", 5555, keyPairFor(c), 2000, 15_000).use {
                        ensureDex(c, it, MEMC_DEX)
                        Log.i(TAG, "Motion picked in the menu: ${it.shell("$MEMC_CMD repair").output.trim()}")
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Motion repair failed: $e")
                }
            }
        }

        /** Same format the TV shows in its "Allow USB debugging?" prompt: MD5 of the public key, AA:BB:… */
        fun keyFingerprint(c: android.content.Context): String? = try {
            val key = File(c.filesDir, "adbkey.pub").readText().trim().split(Regex("\\s+"))[0]
            java.security.MessageDigest.getInstance("MD5").digest(android.util.Base64.decode(key, android.util.Base64.DEFAULT))
                .joinToString(":") { "%02X".format(it) }
        } catch (e: Exception) {
            null
        }
    }
}
