package com.hemmachat.fixaudio

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File

/** "Sound timing": moves the sound earlier or later for the Blu-ray input and each TV app. WatcherService applies the numbers. */
class TimingActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // before setup, starting the watcher would bring up "Allow USB debugging?" without Fix Audio's explanation
        val allowed = File(filesDir, WatcherService.ALLOWED_FILE).exists()
        if (allowed) startForegroundService(Intent(this, WatcherService::class.java))
        val port = MainActivity.savedInput(this)?.let { if (SoundTiming.sourceOfPort(it) != null) it else MainActivity.samePortInput(this, it) }
        val portRow = port?.let { id ->
            val name = MainActivity.hdmiInputs(this).firstOrNull { it.id == id }?.loadLabel(this) ?: "HDMI"
            SoundTiming.sourceOfPort(id)?.let { it to "Blu-ray player ($name)" }
        }
        val apps = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER), 0)
            .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
            .distinctBy { it.first }
            .filter { it.first !in Detector.NOT_FILM_APPS && it.first != Detector.TV_SCREEN }
        val rows = SoundTiming.order(listOfNotNull(portRow) + apps, WatcherService.lastSource, MainActivity.savedTimings(this).keys)

        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(160, 60, 160, 60)
        }
        val centred = { size: Float -> TextView(this).apply { textSize = size; gravity = Gravity.CENTER } }
        list.addView(centred(28f).apply { text = "Sound timing" })
        val help = centred(18f)
        list.addView(help)
        val refreshers = rows.map { (key, name) ->
            val row = TextView(this).apply {
                textSize = 24f
                setPadding(40, 18, 40, 18)
                isFocusable = true
                isFocusableInTouchMode = true
                val normal = textColors
                setOnFocusChangeListener { _, focused ->
                    setBackgroundColor(if (focused) 0xFF1565C0.toInt() else 0)
                    if (focused) setTextColor(0xFFFFFFFF.toInt()) else setTextColor(normal)
                }
            }
            val refresh = {
                val ms = timing(key)
                row.text = "$name:  ◂ $ms ▸  " + when {
                    WatcherService.refused[key] == ms -> "this TV didn't accept this number"
                    ms < 0 -> "sound earlier"
                    ms > 0 -> "sound later"
                    else -> "no change"
                }
            }
            row.setOnKeyListener { _, code, event ->
                val direction = when (code) { KeyEvent.KEYCODE_DPAD_LEFT -> -1; KeyEvent.KEYCODE_DPAD_RIGHT -> 1; else -> 0 }
                if (direction != 0 && event.action == KeyEvent.ACTION_DOWN) {
                    MainActivity.saveTiming(this, key, SoundTiming.step(timing(key), direction))
                    refresh()
                }
                direction != 0
            }
            list.addView(row)
            refresh
        }
        // automatic mode may connect, or the TV refuse a number, while this screen is open
        val everySecond = object : Runnable {
            override fun run() {
                help.text = "Voice after the lips? Press Left.   Voice before the lips? Press Right.\nThen go back to your film to check it.\n" +
                    when {
                        WatcherService.automaticMode -> ""
                        !allowed -> "\nOne thing first: these numbers need automatic mode. Turn on USB debugging, then open Fix Audio once to set it up.\n"
                        else -> "\nThese numbers aren't being applied. Check that USB debugging is still on.\n"
                    }
                refreshers.forEach { it() }
                handler.postDelayed(this, 1000)
            }
        }
        everySecond.run()
        setContentView(ScrollView(this).apply { addView(list) })
        list.getChildAt(2)?.requestFocus()
    }

    // start fresh next time, with the last used app at the top
    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) finish()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    /** The saved timing, or what the TV already has for an HDMI input (each has its own value in the TV; apps share one). */
    private fun timing(key: String): Int = MainActivity.savedTimings(this)[key] ?: key.removePrefix("input:").toIntOrNull()?.let {
        try { Settings.System.getString(contentResolver, WatcherService.TIMING_SETTING + it)?.toIntOrNull() } catch (e: SecurityException) { null }
    } ?: 0
}
