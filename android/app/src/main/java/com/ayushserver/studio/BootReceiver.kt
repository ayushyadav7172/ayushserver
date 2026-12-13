package com.ayushserver.studio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            val prefs = ServerPreferences(context)
            if (prefs.startOnBoot) {
                ServerStateBus.appendLog("[BootReceiver] Starting AyushServer after device boot...")
                NodeForegroundService.startServer(context)
            }
            if (prefs.simpleServerAutoStart) {
                SimpleServerStateBus.appendLog("[BootReceiver] Starting Simple HTTP Server after device boot...")
                SimpleServerService.startServer(context)
            }
        }
    }
}
