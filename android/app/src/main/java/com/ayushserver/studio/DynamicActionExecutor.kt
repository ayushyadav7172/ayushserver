package com.ayushserver.studio

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.ContextThemeWrapper
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject

interface DynamicHostCallbacks {
    fun onSwitchTab(tabId: String)
    fun onSyncRequested()
    fun onStartServerRequested()
    fun onStopServerRequested()
    fun onRestartServerRequested()
    fun onRefreshDashboardRequested()
}

object DynamicActionExecutor {

    fun createStyledButton(context: Context, spec: UiButtonSpec): MaterialButton {
        val styleRes = when (spec.style.lowercase()) {
            "primary" -> R.style.Widget_AyushServer_Button_Primary
            "tonal" -> R.style.Widget_AyushServer_Button_Tonal
            "start" -> R.style.Widget_AyushServer_Button_Start
            "stop" -> R.style.Widget_AyushServer_Button_Stop
            "restart" -> R.style.Widget_AyushServer_Button_Restart
            "selected" -> R.style.Widget_AyushServer_Button_Selected
            else -> R.style.Widget_AyushServer_Button_Outlined
        }
        val wrapped = ContextThemeWrapper(context, styleRes)
        val attr = when (spec.style.lowercase()) {
            "primary", "start", "stop", "restart", "selected" -> com.google.android.material.R.attr.materialButtonStyle
            else -> com.google.android.material.R.attr.materialButtonOutlinedStyle
        }
        return MaterialButton(wrapped, null, attr).apply {
            text = spec.label
            isAllCaps = false
            when (spec.style.lowercase()) {
                "tonal" -> {
                    backgroundTintList = ContextCompat.getColorStateList(context, R.color.button_tonal_bg)
                    setTextColor(ContextCompat.getColor(context, R.color.button_tonal_fg))
                    strokeColor = ContextCompat.getColorStateList(context, R.color.stroke_subtle)
                    strokeWidth = (1 * context.resources.displayMetrics.density).toInt()
                }
                "start" -> {
                    backgroundTintList = ContextCompat.getColorStateList(context, R.color.button_start_bg)
                    setTextColor(ContextCompat.getColor(context, R.color.button_action_fg))
                    strokeColor = ContextCompat.getColorStateList(context, R.color.button_action_stroke)
                    strokeWidth = (1 * context.resources.displayMetrics.density).toInt()
                }
                "stop" -> {
                    backgroundTintList = ContextCompat.getColorStateList(context, R.color.button_stop_bg)
                    setTextColor(ContextCompat.getColor(context, R.color.button_action_fg))
                    strokeColor = ContextCompat.getColorStateList(context, R.color.button_action_stroke)
                    strokeWidth = (1 * context.resources.displayMetrics.density).toInt()
                }
                "restart" -> {
                    backgroundTintList = ContextCompat.getColorStateList(context, R.color.button_restart_bg)
                    setTextColor(ContextCompat.getColor(context, R.color.button_action_fg))
                    strokeColor = ContextCompat.getColorStateList(context, R.color.button_action_stroke)
                    strokeWidth = (1 * context.resources.displayMetrics.density).toInt()
                }
                "primary" -> {
                    backgroundTintList = ContextCompat.getColorStateList(context, R.color.button_primary_bg)
                    setTextColor(ContextCompat.getColor(context, R.color.button_primary_fg))
                }
            }
        }
    }

    fun execute(
        context: Context,
        scope: CoroutineScope,
        action: String,
        host: DynamicHostCallbacks
    ) {
        val raw = action.trim()
        if (raw.isBlank()) return

        when {
            raw.startsWith("open_tab:") -> {
                host.onSwitchTab(raw.removePrefix("open_tab:").trim())
            }
            raw == "sync_github" -> {
                host.onSyncRequested()
            }
            raw == "dashboard:refresh" -> {
                scope.launch {
                    try {
                        LocalStudioApiClient.ensureServerRunning(context)
                        host.onRefreshDashboardRequested()
                    } catch (e: Exception) {
                        Toast.makeText(context, e.message ?: "Failed to refresh", Toast.LENGTH_LONG).show()
                    }
                }
            }
            raw == "server:start" -> {
                host.onStartServerRequested()
            }
            raw == "server:stop" -> {
                host.onStopServerRequested()
            }
            raw == "server:restart" -> {
                host.onRestartServerRequested()
            }
            raw == "simpleserver:start" -> {
                scope.launch {
                    try {
                        LocalStudioApiClient.ensureServerRunning(context)
                        LocalStudioApiClient.requestJson("POST", "/api/simpleserver/start", JSONObject())
                        host.onRefreshDashboardRequested()
                        Toast.makeText(context, "Simple HTTP Server started", Toast.LENGTH_SHORT).show()
                    } catch (e: Exception) {
                        Toast.makeText(context, e.message ?: "Failed to start", Toast.LENGTH_LONG).show()
                    }
                }
            }
            raw == "simpleserver:stop" -> {
                scope.launch {
                    try {
                        LocalStudioApiClient.ensureServerRunning(context)
                        LocalStudioApiClient.requestJson("POST", "/api/simpleserver/stop", JSONObject())
                        host.onRefreshDashboardRequested()
                        Toast.makeText(context, "Simple HTTP Server stopped", Toast.LENGTH_SHORT).show()
                    } catch (e: Exception) {
                        Toast.makeText(context, e.message ?: "Failed to stop", Toast.LENGTH_LONG).show()
                    }
                }
            }
            raw.startsWith("open_screen:") -> {
                val target = raw.removePrefix("open_screen:").trim().lowercase()
                val cls = when (target) {
                    "logs" -> LogsActivity::class.java
                    "settings" -> SettingsActivity::class.java
                    "app_settings" -> AppSettingsActivity::class.java
                    "update_manager" -> UpdateManagerActivity::class.java
                    "more_apps" -> MoreAppsActivity::class.java
                    "simple_server" -> SimpleServerActivity::class.java
                    else -> null
                }
                if (cls != null) {
                    context.startActivity(Intent(context, cls))
                } else {
                    Toast.makeText(context, "Unknown screen: $target", Toast.LENGTH_SHORT).show()
                }
            }
            raw.startsWith("open_webview:") -> {
                val st = ServerStateBus.state.value
                if (st.status != ServerStatus.RUNNING) {
                    Toast.makeText(context, "Start the server first before opening the browser.", Toast.LENGTH_SHORT).show()
                    return
                }
                val suffix = raw.removePrefix("open_webview:").trim()
                val prefs = ServerPreferences(context)
                val base = prefs.getLocalServerUrl()
                val fullUrl = when {
                    suffix.startsWith("http://") || suffix.startsWith("https://") -> suffix
                    suffix.isBlank() || suffix == "/" -> base
                    suffix.startsWith("/") -> "$base$suffix"
                    else -> "$base/$suffix"
                }
                context.startActivity(
                    Intent(context, WebViewActivity::class.java).putExtra(WebViewActivity.EXTRA_URL, fullUrl)
                )
            }
            raw.startsWith("api_post:") -> {
                val ep = raw.removePrefix("api_post:").trim()
                scope.launch {
                    try {
                        LocalStudioApiClient.ensureServerRunning(context)
                        val res = LocalStudioApiClient.requestJson("POST", ep, JSONObject())
                        val msg = res.optString("message").ifBlank { "Done: $ep" }
                        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                        host.onRefreshDashboardRequested()
                    } catch (e: Exception) {
                        Toast.makeText(context, "Error: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
            raw.startsWith("copy_text:") -> {
                val text = raw.removePrefix("copy_text:")
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("AyushServer", text))
                Toast.makeText(context, "Copied!", Toast.LENGTH_SHORT).show()
            }
            raw.startsWith("open_url:") -> {
                val url = raw.removePrefix("open_url:").trim()
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                } catch (e: Exception) {
                    Toast.makeText(context, "Cannot open URL: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
