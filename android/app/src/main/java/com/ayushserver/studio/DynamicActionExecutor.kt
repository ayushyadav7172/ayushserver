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

enum class ActionButtonPhase { IDLE, IDLE_GREEN, WORKING_BLUE, WORKING_GREEN }

object DynamicActionExecutor {

    fun setActionPhase(
        context: Context,
        button: MaterialButton,
        phase: ActionButtonPhase,
        label: String? = null
    ) {
        val density = context.resources.displayMetrics.density
        val bgRes = when (phase) {
            ActionButtonPhase.IDLE -> R.color.action_stop_red
            ActionButtonPhase.IDLE_GREEN -> R.color.action_start_green
            ActionButtonPhase.WORKING_BLUE -> R.color.action_restart_blue
            ActionButtonPhase.WORKING_GREEN -> R.color.action_start_green
        }
        val strokeRes = when (phase) {
            ActionButtonPhase.IDLE -> R.color.action_idle_red_stroke
            else -> R.color.button_action_stroke
        }
        button.isEnabled = true
        button.isClickable = (phase == ActionButtonPhase.IDLE || phase == ActionButtonPhase.IDLE_GREEN)
        button.alpha = 1f
        button.insetTop = 0
        button.insetBottom = 0
        button.backgroundTintList = ContextCompat.getColorStateList(context, bgRes)
        button.setTextColor(android.graphics.Color.WHITE)
        button.strokeColor = ContextCompat.getColorStateList(context, strokeRes)
        button.strokeWidth = (1 * density).toInt()
        if (label != null) button.text = label
    }

    fun createCompactActionButton(
        context: Context,
        idleLabel: String,
        idleGreen: Boolean = false
    ): MaterialButton {
        val density = context.resources.displayMetrics.density
        val wrapped = ContextThemeWrapper(context, R.style.Widget_AyushServer_Button_ServerAction)
        return MaterialButton(wrapped, null, com.google.android.material.R.attr.materialButtonStyle).apply {
            text = idleLabel
            textSize = 12f
            isAllCaps = false
            isSingleLine = true
            minWidth = 0
            minimumWidth = 0
            minHeight = (36 * density).toInt()
            minimumHeight = (36 * density).toInt()
            setPadding((12 * density).toInt(), (4 * density).toInt(), (12 * density).toInt(), (4 * density).toInt())
            setActionPhase(
                context,
                this,
                if (idleGreen) ActionButtonPhase.IDLE_GREEN else ActionButtonPhase.IDLE,
                idleLabel
            )
        }
    }

    fun createStyledButton(context: Context, spec: UiButtonSpec): MaterialButton {
        val styleRes = when (spec.style.lowercase()) {
            "primary" -> R.style.Widget_AyushServer_Button_Primary
            "tonal" -> R.style.Widget_AyushServer_Button_Tonal
            "start", "action_green" -> R.style.Widget_AyushServer_Button_Start
            "stop", "action_red" -> R.style.Widget_AyushServer_Button_Stop
            "restart" -> R.style.Widget_AyushServer_Button_Restart
            "selected" -> R.style.Widget_AyushServer_Button_Selected
            else -> R.style.Widget_AyushServer_Button_Outlined
        }
        val wrapped = ContextThemeWrapper(context, styleRes)
        val attr = when (spec.style.lowercase()) {
            "primary", "start", "action_green", "stop", "action_red", "restart", "selected" -> com.google.android.material.R.attr.materialButtonStyle
            else -> com.google.android.material.R.attr.materialButtonOutlinedStyle
        }
        return MaterialButton(wrapped, null, attr).apply {
            text = spec.label
            isAllCaps = false
            when (spec.style.lowercase()) {
                "tonal" -> {
                    backgroundTintList = ContextCompat.getColorStateList(context, R.color.button_tonal_bg)
                    setTextColor(ContextCompat.getColorStateList(context, R.color.button_tonal_fg))
                    strokeColor = ContextCompat.getColorStateList(context, R.color.stroke_subtle)
                    strokeWidth = (1.2f * context.resources.displayMetrics.density).toInt()
                }
                "outlined" -> {
                    backgroundTintList = ContextCompat.getColorStateList(context, R.color.bg_elevated)
                    setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                    strokeColor = ContextCompat.getColorStateList(context, R.color.stroke_subtle)
                    strokeWidth = (1.2f * context.resources.displayMetrics.density).toInt()
                }
                "start" -> {
                    backgroundTintList = ContextCompat.getColorStateList(context, R.color.button_start_bg)
                    setTextColor(ContextCompat.getColorStateList(context, R.color.button_action_fg))
                    strokeColor = ContextCompat.getColorStateList(context, R.color.button_action_stroke)
                    strokeWidth = (1 * context.resources.displayMetrics.density).toInt()
                }
                "stop", "action_red" -> {
                    setActionPhase(context, this, ActionButtonPhase.IDLE, spec.label)
                }
                "action_green" -> {
                    setActionPhase(context, this, ActionButtonPhase.IDLE_GREEN, spec.label)
                }
                "restart" -> {
                    backgroundTintList = ContextCompat.getColorStateList(context, R.color.button_restart_bg)
                    setTextColor(ContextCompat.getColorStateList(context, R.color.button_action_fg))
                    strokeColor = ContextCompat.getColorStateList(context, R.color.button_action_stroke)
                    strokeWidth = (1 * context.resources.displayMetrics.density).toInt()
                }
                "primary" -> {
                    backgroundTintList = ContextCompat.getColorStateList(context, R.color.button_primary_bg)
                    setTextColor(ContextCompat.getColorStateList(context, R.color.button_primary_fg))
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
            raw.startsWith("open_about") -> {
                AppSettingsActivity.showAboutDialog(context)
            }
            raw.startsWith("open_screen:") -> {
                val target = raw.removePrefix("open_screen:").trim().lowercase()
                val cls = when (target) {
                    "logs" -> LogsActivity::class.java
                    "settings" -> SettingsActivity::class.java
                    "app_settings" -> AppSettingsActivity::class.java
                    "update_manager" -> UpdateManagerActivity::class.java
                    "native_tools" -> NativeToolsActivity::class.java
                    "live_analytics", "analytics" -> LiveAnalyticsActivity::class.java
                    "more_apps" -> MoreAppsActivity::class.java
                    "simple_server" -> SimpleServerActivity::class.java
                    "about" -> {
                        AppSettingsActivity.showAboutDialog(context)
                        return
                    }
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
