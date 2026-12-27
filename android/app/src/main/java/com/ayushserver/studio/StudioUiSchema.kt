package com.ayushserver.studio

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class UiThemeSchema(
    val showParticles: Boolean = true,
    val cardCornerRadiusDp: Float = 14f,
    val accentColor: String = "",
    val switchOnColor: String = "#16A34A",
    val switchOffColor: String = "#DC2626"
)

data class UiHeaderSchema(
    val showSyncButton: Boolean = true,
    val syncButtonText: String = "Sync UI",
    val autoCheckSyncOnLaunch: Boolean = true
)

data class UiNavTab(
    val id: String,
    val title: String,
    val enabled: Boolean,
    val icon: String = ""
)

data class UiButtonSpec(
    val id: String = "",
    val label: String,
    val style: String = "outlined", // primary, tonal, outlined, start, stop, restart
    val action: String = "",
    val weight: Float = 1f,
    val visible: Boolean = true
)

data class UiDynamicBlock(
    val id: String,
    val type: String, // server_status, server_actions, button_row, info_banner, sync_card, runtime_card, api_card, jobs, simpleserver, cleanup, backup, tools
    val title: String = "",
    val subtitle: String = "",
    val endpoint: String = "",
    val visible: Boolean = true,
    val buttons: List<UiButtonSpec> = emptyList(),
    val config: Map<String, Any?> = emptyMap()
)

data class UiSelectOption(
    val value: String,
    val label: String
)

data class UiPresetItem(
    val label: String,
    val sets: Map<String, Any?>
)

data class UiFieldSpec(
    val key: String,
    val label: String,
    val type: String,
    val defaultValue: Any?,
    val hint: String = "",
    val options: List<UiSelectOption> = emptyList(),
    val min: Float = 0f,
    val max: Float = 100f,
    val step: Float = 1f,
    val scaleDivide: Float = 1f,
    val items: List<UiPresetItem> = emptyList(),
    val showIf: Map<String, List<String>> = emptyMap(),
    val children: List<UiFieldSpec> = emptyList()
)

data class UiMediaQuickPreset(
    val id: String,
    val label: String,
    val badge: String,
    val description: String,
    val values: Map<String, Any?>
)

data class UiMediaOperation(
    val id: String,
    val title: String,
    val tag: String,
    val enabledByDefault: Boolean,
    val commandTemplate: String = "",
    val fields: List<UiFieldSpec>
)

data class UiCustomCommandPreset(
    val label: String,
    val command: String
)

data class UiMediaStudioSchema(
    val title: String,
    val subtitle: String,
    val selectTitle: String = "1. Select Video or Audio",
    val pickLabel: String = "Pick File",
    val browseLabel: String = "Browse Storage",
    val presetsTitle: String = "Quick Presets",
    val runLabel: String = "Run Media Operations",
    val showCustomCommand: Boolean = true,
    val customCommandTitle: String = "Advanced: Custom FFmpeg Command",
    val quickPresets: List<UiMediaQuickPreset>,
    val operations: List<UiMediaOperation>,
    val customCommands: List<UiCustomCommandPreset>
)

data class UiToolSpec(
    val id: String,
    val shortTitle: String,
    val title: String,
    val description: String,
    val tag: String,
    val endpoint: String,
    val operation: String,
    val fileMode: String,
    val submitLabel: String,
    val fields: List<UiFieldSpec>
)

data class UiToolStudioSchema(
    val title: String,
    val subtitle: String,
    val pickLabel: String = "Pick File(s)",
    val browseLabel: String = "Browse Storage",
    val clearLabel: String = "Clear",
    val showClearButton: Boolean = true,
    val tools: List<UiToolSpec>
)

data class UiHomeSchema(
    val blocks: List<UiDynamicBlock>
)

data class UiDashboardSchema(
    val title: String,
    val subtitle: String,
    val showRefreshButton: Boolean,
    val showSyncButton: Boolean,
    val showSimpleServerCard: Boolean,
    val showCleanupCard: Boolean,
    val showBackupCard: Boolean,
    val showJobsCard: Boolean,
    val showToolsCard: Boolean,
    val blocks: List<UiDynamicBlock> = emptyList()
)

data class StudioUiSchema(
    val schemaVersion: Int,
    val uiVersion: String,
    val appTitle: String,
    val appSubtitle: String,
    val announcement: String,
    val sourceLabel: String,
    val theme: UiThemeSchema,
    val header: UiHeaderSchema,
    val navigation: List<UiNavTab>,
    val home: UiHomeSchema,
    val mediaStudio: UiMediaStudioSchema,
    val pdfStudio: UiToolStudioSchema,
    val imageStudio: UiToolStudioSchema,
    val dashboard: UiDashboardSchema
)

object StudioUiRepository {

    private const val REL_SCHEMA_PATH = "app-ui/studio-ui.json"

    fun loadSchema(context: Context): StudioUiSchema {
        val syncedFile = File(File(context.filesDir, "server"), REL_SCHEMA_PATH)
        if (syncedFile.exists() && syncedFile.isFile) {
            try {
                return parseSchema(syncedFile.readText(), sourceLabel = "Synced (GitHub)")
            } catch (_: Exception) {
            }
        }
        try {
            val assetText = context.assets.open(REL_SCHEMA_PATH).bufferedReader().use { it.readText() }
            return parseSchema(assetText, sourceLabel = "Bundled APK")
        } catch (_: Exception) {
        }
        return parseSchema(FALLBACK_SCHEMA_JSON, sourceLabel = "Built-in Fallback")
    }

    fun parseSchema(rawJson: String, sourceLabel: String = "JSON"): StudioUiSchema {
        val root = JSONObject(rawJson)

        val themeObj = root.optJSONObject("theme") ?: JSONObject()
        val themeSchema = UiThemeSchema(
            showParticles = themeObj.optBoolean("showParticles", true),
            cardCornerRadiusDp = themeObj.optDouble("cardCornerRadiusDp", 14.0).toFloat().coerceIn(4f, 28f),
            accentColor = themeObj.optString("accentColor", "").trim(),
            switchOnColor = themeObj.optString("switchOnColor", "#16A34A").trim().ifBlank { "#16A34A" },
            switchOffColor = themeObj.optString("switchOffColor", "#DC2626").trim().ifBlank { "#DC2626" }
        )

        val headerObj = root.optJSONObject("header") ?: JSONObject()
        val headerSchema = UiHeaderSchema(
            showSyncButton = headerObj.optBoolean("showSyncButton", true),
            syncButtonText = headerObj.optString("syncButtonText", "Sync UI"),
            autoCheckSyncOnLaunch = headerObj.optBoolean("autoCheckSyncOnLaunch", true)
        )

        val navArr = root.optJSONArray("navigation") ?: JSONArray()
        val navList = mutableListOf<UiNavTab>()
        for (i in 0 until navArr.length()) {
            val o = navArr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id.isNotBlank()) {
                navList.add(
                    UiNavTab(
                        id = id,
                        title = o.optString("title", id.replaceFirstChar { it.uppercase() }),
                        enabled = o.optBoolean("enabled", true),
                        icon = o.optString("icon", id)
                    )
                )
            }
        }
        if (navList.isEmpty()) {
            navList.addAll(
                listOf(
                    UiNavTab("home", "Home", true, "home"),
                    UiNavTab("logs", "Logs", true, "logs"),
                    UiNavTab("dashboard", "Settings", true, "settings")
                )
            )
        }

        val homeObj = root.optJSONObject("home") ?: JSONObject()
        val homeBlocks = parseBlocks(homeObj.optJSONArray("blocks")).ifEmpty { defaultHomeBlocks() }

        val mediaObj = root.optJSONObject("mediaStudio") ?: JSONObject()
        val quickPresets = parseQuickPresets(mediaObj.optJSONArray("quickPresets"))
        val operations = parseOperations(mediaObj.optJSONArray("operations"))
        val customCmds = parseCustomCommands(mediaObj.optJSONArray("customCommands"))

        val pdfObj = root.optJSONObject("pdfStudio") ?: JSONObject()
        val imageObj = root.optJSONObject("imageStudio") ?: JSONObject()
        val dashObj = root.optJSONObject("dashboard") ?: JSONObject()

        val showRefresh = dashObj.optBoolean("showRefreshButton", false)
        val showSyncBtn = dashObj.optBoolean("showSyncButton", false)
        val showSimple = dashObj.optBoolean("showSimpleServerCard", true)
        val showCleanup = dashObj.optBoolean("showCleanupCard", true)
        val showBackup = dashObj.optBoolean("showBackupCard", true)
        val showJobs = dashObj.optBoolean("showJobsCard", true)
        val showTools = dashObj.optBoolean("showToolsCard", true)
        val dashBlocks = parseBlocks(dashObj.optJSONArray("blocks")).ifEmpty {
            defaultDashboardBlocks(showJobs, showSimple, showCleanup, showBackup, showTools)
        }

        return StudioUiSchema(
            schemaVersion = root.optInt("schemaVersion", 2),
            uiVersion = root.optString("uiVersion", BuildConfig.VERSION_NAME),
            appTitle = root.optString("appTitle", "AyushServer Studio"),
            appSubtitle = root.optString("appSubtitle", "Native Media • PDF • Image • Dynamic GitHub Sync"),
            announcement = root.optString("announcement", "").trim(),
            sourceLabel = sourceLabel,
            theme = themeSchema,
            header = headerSchema,
            navigation = navList,
            home = UiHomeSchema(blocks = homeBlocks),
            mediaStudio = UiMediaStudioSchema(
                title = mediaObj.optString("title", "Media Studio (FFmpeg)"),
                subtitle = mediaObj.optString("subtitle", "Convert, compress, trim, or extract audio natively."),
                selectTitle = mediaObj.optString("selectTitle", "1. Select Video or Audio"),
                pickLabel = mediaObj.optString("pickLabel", "Pick File"),
                browseLabel = mediaObj.optString("browseLabel", "Browse Storage"),
                presetsTitle = mediaObj.optString("presetsTitle", "Quick Presets"),
                runLabel = mediaObj.optString("runLabel", "Run Media Operations"),
                showCustomCommand = mediaObj.optBoolean("showCustomCommand", true),
                customCommandTitle = mediaObj.optString("customCommandTitle", "Advanced: Custom FFmpeg Command"),
                quickPresets = quickPresets,
                operations = operations,
                customCommands = customCmds
            ),
            pdfStudio = UiToolStudioSchema(
                title = pdfObj.optString("title", "PDF & Docs Studio"),
                subtitle = pdfObj.optString("subtitle", "Local qpdf, Ghostscript, Poppler & pdf-lib."),
                pickLabel = pdfObj.optString("pickLabel", "Pick File(s)"),
                browseLabel = pdfObj.optString("browseLabel", "Browse Storage"),
                clearLabel = pdfObj.optString("clearLabel", "Clear"),
                showClearButton = pdfObj.optBoolean("showClearButton", true),
                tools = parseTools(pdfObj.optJSONArray("tools"))
            ),
            imageStudio = UiToolStudioSchema(
                title = imageObj.optString("title", "Image Studio (Sharp)"),
                subtitle = imageObj.optString("subtitle", "Convert, compress, resize & watermark images."),
                pickLabel = imageObj.optString("pickLabel", "Pick File(s)"),
                browseLabel = imageObj.optString("browseLabel", "Browse Storage"),
                clearLabel = imageObj.optString("clearLabel", "Clear"),
                showClearButton = imageObj.optBoolean("showClearButton", true),
                tools = parseTools(imageObj.optJSONArray("tools"))
            ),
            dashboard = UiDashboardSchema(
                title = dashObj.optString("title", "Dashboard & Control Center"),
                subtitle = dashObj.optString("subtitle", "Queue, cleanup, backups, Simple HTTP Server & sync."),
                showRefreshButton = showRefresh,
                showSyncButton = showSyncBtn,
                showSimpleServerCard = showSimple,
                showCleanupCard = showCleanup,
                showBackupCard = showBackup,
                showJobsCard = showJobs,
                showToolsCard = showTools,
                blocks = dashBlocks
            )
        )
    }

    private fun parseBlocks(arr: JSONArray?): List<UiDynamicBlock> {
        if (arr == null) return emptyList()
        val list = mutableListOf<UiDynamicBlock>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val type = o.optString("type", "")
            if (type.isBlank()) continue
            val btnsArr = o.optJSONArray("buttons")
            val btns = mutableListOf<UiButtonSpec>()
            if (btnsArr != null) {
                for (j in 0 until btnsArr.length()) {
                    val b = btnsArr.optJSONObject(j) ?: continue
                    btns.add(
                        UiButtonSpec(
                            id = b.optString("id", ""),
                            label = b.optString("label", "Button"),
                            style = b.optString("style", "outlined"),
                            action = b.optString("action", ""),
                            weight = b.optDouble("weight", 1.0).toFloat().coerceAtLeast(0.2f),
                            visible = b.optBoolean("visible", true)
                        )
                    )
                }
            }
            list.add(
                UiDynamicBlock(
                    id = o.optString("id", "block_$i"),
                    type = type,
                    title = o.optString("title", ""),
                    subtitle = o.optString("subtitle", ""),
                    endpoint = o.optString("endpoint", ""),
                    visible = o.optBoolean("visible", true),
                    buttons = btns,
                    config = jsonObjectToMap(o.optJSONObject("config"))
                )
            )
        }
        return list
    }

    private fun defaultHomeBlocks(): List<UiDynamicBlock> = listOf(
        UiDynamicBlock(id = "server_status", type = "server_status", title = "Server Status"),
        UiDynamicBlock(
            id = "server_actions",
            type = "server_actions",
            buttons = listOf(
                UiButtonSpec(id = "start", label = "Start", style = "start", action = "server:start"),
                UiButtonSpec(id = "stop", label = "Stop", style = "stop", action = "server:stop"),
                UiButtonSpec(id = "restart", label = "Restart", style = "restart", action = "server:restart")
            )
        ),
        UiDynamicBlock(
            id = "home_row_1",
            type = "button_row",
            buttons = listOf(
                UiButtonSpec(id = "logs", label = "Server Logs", style = "outlined", action = "open_screen:logs"),
                UiButtonSpec(id = "settings", label = "Settings", style = "outlined", action = "open_screen:app_settings")
            )
        ),
        UiDynamicBlock(
            id = "home_row_2",
            type = "button_row",
            buttons = listOf(
                UiButtonSpec(id = "more_apps", label = "More Apps", style = "tonal", action = "open_screen:more_apps"),
                UiButtonSpec(id = "web_fallback", label = "Web Fallback", style = "outlined", action = "open_webview:/")
            )
        ),
        UiDynamicBlock(id = "sync_card", type = "sync_card", title = "Dynamic UI & GitHub Live Sync"),
        UiDynamicBlock(id = "runtime_card", type = "runtime_card", title = "Embedded Runtime & Storage")
    )

    private fun defaultDashboardBlocks(
        showJobs: Boolean,
        showSimple: Boolean,
        showCleanup: Boolean,
        showBackup: Boolean,
        showTools: Boolean
    ): List<UiDynamicBlock> = listOf(
        UiDynamicBlock(id = "jobs", type = "jobs", title = "Queue & Recent Jobs", visible = showJobs),
        UiDynamicBlock(id = "simpleserver", type = "simpleserver", title = "Simple HTTP Server (SHTTPS)", visible = showSimple),
        UiDynamicBlock(id = "cleanup", type = "cleanup", title = "Storage Cleanup", visible = showCleanup),
        UiDynamicBlock(id = "backup", type = "backup", title = "SQLite Database Backups", visible = showBackup),
        UiDynamicBlock(id = "tools", type = "tools", title = "System & Engines", visible = showTools)
    )

    private fun parseQuickPresets(arr: JSONArray?): List<UiMediaQuickPreset> {
        if (arr == null) return emptyList()
        val list = mutableListOf<UiMediaQuickPreset>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val valuesObj = o.optJSONObject("values")
            list.add(
                UiMediaQuickPreset(
                    id = o.optString("id", "preset_$i"),
                    label = o.optString("label", "Preset"),
                    badge = o.optString("badge", ""),
                    description = o.optString("description", ""),
                    values = jsonObjectToMap(valuesObj)
                )
            )
        }
        return list
    }

    private fun parseOperations(arr: JSONArray?): List<UiMediaOperation> {
        if (arr == null) return emptyList()
        val list = mutableListOf<UiMediaOperation>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            list.add(
                UiMediaOperation(
                    id = o.optString("id", "op_$i"),
                    title = o.optString("title", "Operation"),
                    tag = o.optString("tag", ""),
                    enabledByDefault = o.optBoolean("enabledByDefault", false),
                    commandTemplate = o.optString("commandTemplate", ""),
                    fields = parseFields(o.optJSONArray("fields"))
                )
            )
        }
        return list
    }

    private fun parseCustomCommands(arr: JSONArray?): List<UiCustomCommandPreset> {
        if (arr == null) return emptyList()
        val list = mutableListOf<UiCustomCommandPreset>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val cmd = o.optString("command", "")
            if (cmd.isNotBlank()) {
                list.add(UiCustomCommandPreset(o.optString("label", "Template"), cmd))
            }
        }
        return list
    }

    private fun parseTools(arr: JSONArray?): List<UiToolSpec> {
        if (arr == null) return emptyList()
        val list = mutableListOf<UiToolSpec>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            list.add(
                UiToolSpec(
                    id = o.optString("id", "tool_$i"),
                    shortTitle = o.optString("shortTitle", o.optString("title", "Tool")),
                    title = o.optString("title", "Tool"),
                    description = o.optString("description", ""),
                    tag = o.optString("tag", ""),
                    endpoint = o.optString("endpoint", ""),
                    operation = o.optString("operation", ""),
                    fileMode = o.optString("fileMode", "single_pdf"),
                    submitLabel = o.optString("submitLabel", "Run"),
                    fields = parseFields(o.optJSONArray("fields"))
                )
            )
        }
        return list
    }

    private fun parseFields(arr: JSONArray?): List<UiFieldSpec> {
        if (arr == null) return emptyList()
        val list = mutableListOf<UiFieldSpec>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val optsArr = o.optJSONArray("options")
            val opts = mutableListOf<UiSelectOption>()
            if (optsArr != null) {
                for (j in 0 until optsArr.length()) {
                    val optObj = optsArr.optJSONObject(j) ?: continue
                    opts.add(
                        UiSelectOption(
                            value = optObj.optString("value", ""),
                            label = optObj.optString("label", optObj.optString("value", ""))
                        )
                    )
                }
            }
            val itemsArr = o.optJSONArray("items")
            val items = mutableListOf<UiPresetItem>()
            if (itemsArr != null) {
                for (j in 0 until itemsArr.length()) {
                    val itemObj = itemsArr.optJSONObject(j) ?: continue
                    items.add(
                        UiPresetItem(
                            label = itemObj.optString("label", ""),
                            sets = jsonObjectToMap(itemObj.optJSONObject("sets"))
                        )
                    )
                }
            }

            val showIfObj = o.optJSONObject("showIf")
            val showIfMap = linkedMapOf<String, List<String>>()
            if (showIfObj != null) {
                val keys = showIfObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = showIfObj.opt(k)
                    val allowed = mutableListOf<String>()
                    if (v is JSONArray) {
                        for (j in 0 until v.length()) {
                            allowed.add(v.opt(j)?.toString() ?: "")
                        }
                    } else if (v != null && v != JSONObject.NULL) {
                        allowed.add(v.toString())
                    }
                    if (allowed.isNotEmpty()) {
                        showIfMap[k] = allowed
                    }
                }
            }

            val defVal: Any? = if (o.has("default") && !o.isNull("default")) o.get("default") else null
            list.add(
                UiFieldSpec(
                    key = o.optString("key", "field_$i"),
                    label = o.optString("label", o.optString("key", "")),
                    type = o.optString("type", "text"),
                    defaultValue = defVal,
                    hint = o.optString("hint", ""),
                    options = opts,
                    min = o.optDouble("min", 0.0).toFloat(),
                    max = o.optDouble("max", 100.0).toFloat(),
                    step = o.optDouble("step", 1.0).toFloat().coerceAtLeast(1f),
                    scaleDivide = o.optDouble("scaleDivide", 1.0).toFloat().let { if (it <= 0f) 1f else it },
                    items = items,
                    showIf = showIfMap,
                    children = parseFields(o.optJSONArray("fields"))
                )
            )
        }
        return list
    }

    private fun jsonObjectToMap(obj: JSONObject?): Map<String, Any?> {
        if (obj == null) return emptyMap()
        val map = linkedMapOf<String, Any?>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            map[k] = if (obj.isNull(k)) null else obj.get(k)
        }
        return map
    }

    private const val FALLBACK_SCHEMA_JSON = """
    {
      "schemaVersion": 2,
      "uiVersion": "1.9.0-dev3",
      "appTitle": "AyushServer SHTTPS",
      "appSubtitle": "Simple HTTP Server (:5000) • Media Player",
      "theme": {"showParticles":true,"cardCornerRadiusDp":14,"switchOnColor":"#16A34A","switchOffColor":"#DC2626"},
      "header": {"showSyncButton":false,"syncButtonText":"Sync UI","autoCheckSyncOnLaunch":false},
      "navigation": [
        {"id":"home","title":"Home","enabled":true,"icon":"home"},
        {"id":"logs","title":"Logs","enabled":true,"icon":"logs"},
        {"id":"dashboard","title":"Settings","enabled":true,"icon":"settings"}
      ],
      "home": {"blocks": []},
      "mediaStudio": {"title":"Media","subtitle":"","quickPresets":[],"operations":[],"customCommands":[]},
      "pdfStudio": {"title":"PDF","subtitle":"","tools":[]},
      "imageStudio": {"title":"Image","subtitle":"","tools":[]},
      "dashboard": {"title":"Settings & Tools","subtitle":"FFmpeg engine, app updates, theme, live player sync & storage.","blocks":[]}
    }
    """
}
