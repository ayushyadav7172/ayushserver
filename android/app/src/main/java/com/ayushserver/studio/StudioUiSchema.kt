package com.ayushserver.studio

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class UiNavTab(
    val id: String,
    val title: String,
    val enabled: Boolean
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
    val items: List<UiPresetItem> = emptyList()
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
    val fields: List<UiFieldSpec>
)

data class UiCustomCommandPreset(
    val label: String,
    val command: String
)

data class UiMediaStudioSchema(
    val title: String,
    val subtitle: String,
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
    val tools: List<UiToolSpec>
)

data class UiDashboardSchema(
    val title: String,
    val subtitle: String,
    val showSimpleServerCard: Boolean,
    val showCleanupCard: Boolean,
    val showBackupCard: Boolean,
    val showJobsCard: Boolean,
    val showToolsCard: Boolean
)

data class StudioUiSchema(
    val schemaVersion: Int,
    val uiVersion: String,
    val appTitle: String,
    val appSubtitle: String,
    val announcement: String,
    val sourceLabel: String,
    val navigation: List<UiNavTab>,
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
                        enabled = o.optBoolean("enabled", true)
                    )
                )
            }
        }
        if (navList.isEmpty()) {
            navList.addAll(
                listOf(
                    UiNavTab("home", "Home", true),
                    UiNavTab("media", "Media", true),
                    UiNavTab("pdf", "PDF", true),
                    UiNavTab("image", "Image", true),
                    UiNavTab("dashboard", "Dashboard", true)
                )
            )
        }

        val mediaObj = root.optJSONObject("mediaStudio") ?: JSONObject()
        val quickPresets = parseQuickPresets(mediaObj.optJSONArray("quickPresets"))
        val operations = parseOperations(mediaObj.optJSONArray("operations"))
        val customCmds = parseCustomCommands(mediaObj.optJSONArray("customCommands"))

        val pdfObj = root.optJSONObject("pdfStudio") ?: JSONObject()
        val imageObj = root.optJSONObject("imageStudio") ?: JSONObject()
        val dashObj = root.optJSONObject("dashboard") ?: JSONObject()

        return StudioUiSchema(
            schemaVersion = root.optInt("schemaVersion", 1),
            uiVersion = root.optString("uiVersion", BuildConfig.VERSION_NAME),
            appTitle = root.optString("appTitle", "AyushServer Studio"),
            appSubtitle = root.optString("appSubtitle", "Native Media • PDF • Image • Dynamic GitHub Sync"),
            announcement = root.optString("announcement", "").trim(),
            sourceLabel = sourceLabel,
            navigation = navList,
            mediaStudio = UiMediaStudioSchema(
                title = mediaObj.optString("title", "Media Studio (FFmpeg)"),
                subtitle = mediaObj.optString("subtitle", "Convert, compress, trim, or extract audio natively."),
                quickPresets = quickPresets,
                operations = operations,
                customCommands = customCmds
            ),
            pdfStudio = UiToolStudioSchema(
                title = pdfObj.optString("title", "PDF & Docs Studio"),
                subtitle = pdfObj.optString("subtitle", "Local qpdf, Ghostscript, Poppler & pdf-lib."),
                tools = parseTools(pdfObj.optJSONArray("tools"))
            ),
            imageStudio = UiToolStudioSchema(
                title = imageObj.optString("title", "Image Studio (Sharp)"),
                subtitle = imageObj.optString("subtitle", "Convert, compress, resize & watermark images."),
                tools = parseTools(imageObj.optJSONArray("tools"))
            ),
            dashboard = UiDashboardSchema(
                title = dashObj.optString("title", "Dashboard & Control Center"),
                subtitle = dashObj.optString("subtitle", "Queue, cleanup, backups, Simple HTTP Server & sync."),
                showSimpleServerCard = dashObj.optBoolean("showSimpleServerCard", true),
                showCleanupCard = dashObj.optBoolean("showCleanupCard", true),
                showBackupCard = dashObj.optBoolean("showBackupCard", true),
                showJobsCard = dashObj.optBoolean("showJobsCard", true),
                showToolsCard = dashObj.optBoolean("showToolsCard", true)
            )
        )
    }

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
                    items = items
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
      "schemaVersion": 1,
      "uiVersion": "1.8.2-dev1",
      "appTitle": "AyushServer Studio",
      "appSubtitle": "Native Media • PDF • Image • Dynamic GitHub Sync",
      "navigation": [
        {"id":"home","title":"Home","enabled":true},
        {"id":"media","title":"Media","enabled":true},
        {"id":"pdf","title":"PDF","enabled":true},
        {"id":"image","title":"Image","enabled":true},
        {"id":"dashboard","title":"Dashboard","enabled":true}
      ],
      "mediaStudio": {"title":"Media Studio (FFmpeg)","subtitle":"Sync from GitHub to load all dynamic presets.","quickPresets":[],"operations":[],"customCommands":[]},
      "pdfStudio": {"title":"PDF & Docs Studio","subtitle":"Sync from GitHub to load all PDF tools.","tools":[]},
      "imageStudio": {"title":"Image Studio (Sharp)","subtitle":"Sync from GitHub to load all Image tools.","tools":[]},
      "dashboard": {"title":"Dashboard","subtitle":"Control center"}
    }
    """
}
