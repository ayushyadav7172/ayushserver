package com.ayushserver.studio

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else List(length()) { getJSONObject(it) }

internal object LiveConfig {
    const val path = "app-ui/studio-ui.json"
    private const val maxSize = 384 * 1024
    val types = setOf("column","row","card","text","button","image","divider","progress",
        "switch","check","slider","input","select","radio","expand","grid","metric","chart","table","search")
    private val color = Regex("#([0-9a-fA-F]{6}|[0-9a-fA-F]{8})")
    private val validId = Regex("[A-Za-z][A-Za-z0-9_-]{0,63}")
    fun validate(raw: String, version: Int): JSONObject {
        require(raw.length <= maxSize) { "UI configuration too large" }
        val root = JSONObject(raw)
        require(root.optInt("minVersionCode", 0) <= version) { "Update the APK before syncing this UI" }
        require(root.optInt("schemaVersion", 2) == 2) { "Unsupported UI schema" }
        val live = root.optJSONObject("live") ?: JSONObject()
        require(!root.has("live") || root.optJSONObject("live") != null)
        val pages = live.optJSONObject("pages") ?: JSONObject()
        val ids = root.optJSONArray("navigation").objects().filter { it.optBoolean("enabled",true) }.map { it.getString("id") }
        require(ids.size in 1..5 && ids.distinct().size == ids.size && "home" in ids) { "Keep Home and up to four other tabs" }
        require(ids.all { it in setOf("home","logs","dashboard","settings") || pages.has(it) })
        require(!("settings" in ids && "dashboard" in ids))
        var count = 0
        fun check(o: JSONObject, depth: Int, component: Boolean = false) {
            require(depth <= 12 && ++count <= 600) { "UI is too complex" }
            if (component) require(o.getString("type") in types) { "Unknown component: ${o.optString("type")}" }
            for (k in o.keys()) {
                val v = o.get(k)
                if (k.endsWith("Color") || k in listOf("background","foreground","pressed","disabled","stroke","gradientEnd")) {
                    require(v is String && color.matches(v)) { "Invalid color: $k" }
                }
                if (k == "children") o.getJSONArray(k).objects().forEach { check(it,depth+1,true) }
                else if (v is JSONObject) check(v,depth+1)
                else if (v is JSONArray) {
                    require(v.length() <= 120)
                    for (i in 0 until v.length()) v.optJSONObject(i)?.let { check(it,depth+1) }
                }
            }
        }
        for (id in pages.keys()) {
            require(validId.matches(id) && id !in setOf("home","logs","dashboard","settings"))
            pages.getJSONObject(id).getJSONArray("children")
        }
        for (key in listOf("pages","views","light","dark","translations","defaults")) {
            require(!live.has(key) || live.optJSONObject(key) != null)
        }
        check(live,0)
        root.optJSONObject("theme")?.let { check(it,0) }
        StudioUiRepository.parseSchema(raw,"Validation")
        return root
    }

    private fun prefs(c: Context) = c.getSharedPreferences("live_ui_${BuildConfig.VERSION_CODE}", Context.MODE_PRIVATE)
    fun bundled(c: Context) = c.assets.open(path).bufferedReader().use { it.readText() }
    fun source(c: Context): Pair<String,String> {
        val p = prefs(c)
        val override = p.getString("override",null)
        val f = File(c.filesDir,"server/$path")
        val raw = override ?: runCatching { if (f.isFile && f.length() <= maxSize) f.readText() else null }.getOrNull()
        if (raw != null && runCatching { validate(raw,BuildConfig.VERSION_CODE) }.isSuccess)
            return raw to if (override != null) "Local UI" else "GitHub"
        return bundled(c) to "Bundled APK"
    }
    fun snapshots(c: Context) = JSONArray(prefs(c).getString("history","[]") ?: "[]").objects()
    fun use(c: Context, raw: String?) {
        raw?.let { validate(it, BuildConfig.VERSION_CODE) }
        prefs(c).edit().putString("override",raw).apply()
    }
    fun synced(c: Context, previous: String, sha: String, bytes: Long) {
        val records = JSONArray()
        val stamp = System.currentTimeMillis()
        records.put(JSONObject().put("raw",previous).put("time",stamp).put("sha",sha.take(7)).put("bytes",bytes))
        snapshots(c).take(3).forEach { records.put(it) }
        prefs(c).edit().remove("override").putString("history",records.toString()).apply()
    }
}
