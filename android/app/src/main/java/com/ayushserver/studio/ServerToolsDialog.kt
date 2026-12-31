package com.ayushserver.studio

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.text.format.Formatter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.phlox.server.TrafficMonitor
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.lifecycle.lifecycleScope

internal object ServerToolsDialog {
    fun show(a: MainActivity) {
        val p = ServerPreferences(a)
        val labels = arrayOf(
            "Connected devices",
            "Battery protection · " + if (p.batteryProtection) "On" else "Off",
            "Auto-stop timer · " + if (p.autoStopMinutes > 0) "${p.autoStopMinutes} min" else "Off",
            "Backup settings",
            "Restore settings",
            "Rollback last GitHub sync",
            "Clear media metadata cache"
        )
        AlertDialog.Builder(a).setTitle("Server tools").setItems(labels) { _, i ->
            when (i) {
                0 -> devices(a)
                1 -> battery(a)
                2 -> timer(a)
                3 -> a.launchSettingsBackup()
                4 -> a.launchSettingsRestore()
                5 -> a.confirmRuntimeRollback()
                6 -> AlertDialog.Builder(a).setTitle("Clear media cache?")
                    .setMessage("Clears cached media details and converted subtitles, not your files or videos.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Clear") { _, _ ->
                        a.lifecycleScope.launch {
                            withContext(Dispatchers.IO) { ShttpsMediaRouter.clearMediaCache(a.applicationContext) }
                            Toast.makeText(a, "Media cache cleared", Toast.LENGTH_SHORT).show()
                        }
                    }.show()
            }
        }.setNegativeButton("Close", null).show()
    }

    private fun content(a: MainActivity): LinearLayout = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        val d = (20 * resources.displayMetrics.density).toInt()
        setPadding(d, d / 2, d, d)
    }
    private fun number(a: MainActivity, value: Int): EditText = EditText(a).apply {
        inputType = InputType.TYPE_CLASS_NUMBER
        setText(value.toString())
        selectAll()
    }
    private fun label(a: MainActivity, text: String) = TextView(a).apply { this.text = text; textSize=15f }

    private fun battery(a: MainActivity) {
        val p = ServerPreferences(a)
        val body=content(a)
        val enabled=Switch(a).apply { text="Enable protection"; isChecked=p.batteryProtection }
        val min=number(a,p.batteryMinimumPercent)
        val max=number(a,p.batteryMaximumTemp)
        body.addView(enabled)
        body.addView(label(a,"Stop if unplugged battery reaches (%) · 5–50"))
        body.addView(min)
        body.addView(label(a,"Stop at battery temperature (°C) · 35–55"))
        body.addView(max)
        body.addView(label(a,"Protection can interrupt active playback or downloads. Checks every 30 seconds while running."))
        val dialog=AlertDialog.Builder(a).setTitle("Battery protection").setView(body)
            .setNegativeButton("Cancel",null).setPositiveButton("Save",null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val b=min.text.toString().toIntOrNull()
                val t=max.text.toString().toIntOrNull()
                if(b==null || b !in 5..50 || t==null || t !in 35..55) {
                    Toast.makeText(a,"Enter valid battery limits",Toast.LENGTH_SHORT).show()
                } else {
                    p.batteryProtection=enabled.isChecked; p.batteryMinimumPercent=b; p.batteryMaximumTemp=t
                    SimpleServerService.refreshPolicy(a); dialog.dismiss()
                }
            }
        }
        dialog.show()
    }

    private fun timer(a: MainActivity) {
        val p=ServerPreferences(a)
        val body=content(a)
        val minutes=number(a,p.autoStopMinutes)
        val deadline=SimpleServerService.autoStopAtElapsed
        if(deadline>0) body.addView(label(a,"Remaining: ${((deadline-SystemClock.elapsedRealtime()).coerceAtLeast(0)+59_999)/60_000} min"))
        body.addView(label(a,"Minutes from server start or saving this timer (0 = Off, max 1440)"))
        body.addView(minutes)
        body.addView(label(a,"Stopping the server may interrupt transfers. The timer restarts with each server restart."))
        val dialog=AlertDialog.Builder(a).setTitle("Auto-stop timer").setView(body)
            .setNegativeButton("Cancel",null).setPositiveButton("Save",null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val n=minutes.text.toString().toIntOrNull()
                if(n==null || n !in 0..1440) Toast.makeText(a,"Enter 0–1440 minutes",Toast.LENGTH_SHORT).show()
                else { p.autoStopMinutes=n; SimpleServerService.refreshPolicy(a); dialog.dismiss() }
            }
        }
        dialog.show()
    }

    fun devices(a: MainActivity) {
        val body=content(a)
        val details=label(a, "").apply { setTextIsSelectable(true) }
        body.addView(label(a,"HTTP outbound bytes written during this server session, grouped by IP. Refreshes only while this dialog is open."))
        body.addView(details)
        val scroll=ScrollView(a).apply { addView(body) }
        val dialog=AlertDialog.Builder(a).setTitle("Connected devices").setView(scroll).setPositiveButton("Close",null).create()
        val handler=Handler(Looper.getMainLooper())
        val update=object: Runnable {
            override fun run() {
                if(!dialog.isShowing) return
                val rows=TrafficMonitor.INSTANCE.snapshot()
                details.text=if(rows.isEmpty()) "\nNo recent HTTP clients." else rows.joinToString("\n\n") { row ->
                    val total=Formatter.formatFileSize(a,row.bytes)
                    val speed=Formatter.formatFileSize(a,row.bytesPerSecond)+"/s"
                    val state=if(row.active>0) "${row.active} active" else "Idle"
                    "${row.ip} · $state\nSent: $total · $speed · ${row.requests} requests\n${row.path}\nLast seen: "+
                        java.text.DateFormat.getTimeInstance().format(java.util.Date(row.lastSeen))
                }
                handler.postDelayed(this,2000)
            }
        }
        dialog.setOnDismissListener { handler.removeCallbacks(update) }
        dialog.show()
        update.run()
    }
}
