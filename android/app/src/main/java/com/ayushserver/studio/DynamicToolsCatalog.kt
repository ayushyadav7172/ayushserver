package com.ayushserver.studio

import android.content.Context
import org.json.JSONObject
import java.io.File

data class DynamicToolBinary(
    val name: String,
    val shortName: String,
    val usrRelPath: String,
    val bundledSo: String,
    val envVar: String = "",
    val smokeArg: String = ""
)

data class DynamicToolSpec(
    val packageName: String,
    val displayName: String,
    val required: Boolean,
    val includeInFullApk: Boolean,
    val bundledVersion: String,
    val binaries: List<DynamicToolBinary>
)

object DynamicToolsCatalog {

    private const val REL_MANIFEST_PATH = "app-ui/tools-manifest.json"

    fun loadTools(context: Context? = null): List<DynamicToolSpec> {
        if (context != null) {
            val syncedFile = File(File(context.filesDir, "server"), REL_MANIFEST_PATH)
            if (syncedFile.exists() && syncedFile.isFile) {
                try {
                    val parsed = parseTools(syncedFile.readText())
                    if (parsed.isNotEmpty()) return parsed
                } catch (_: Exception) {
                }
            }
            try {
                val assetText = context.assets.open(REL_MANIFEST_PATH).bufferedReader().use { it.readText() }
                val parsed = parseTools(assetText)
                if (parsed.isNotEmpty()) return parsed
            } catch (_: Exception) {
            }
        }
        return parseTools(FALLBACK_TOOLS_MANIFEST_JSON)
    }

    fun parseTools(rawJson: String): List<DynamicToolSpec> {
        val root = JSONObject(rawJson)
        val arr = root.optJSONArray("tools") ?: return emptyList()
        val list = mutableListOf<DynamicToolSpec>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val pkg = obj.optString("packageName", "").trim()
            if (pkg.isBlank()) continue
            val binsArr = obj.optJSONArray("binaries")
            val bins = mutableListOf<DynamicToolBinary>()
            if (binsArr != null) {
                for (j in 0 until binsArr.length()) {
                    val b = binsArr.optJSONObject(j) ?: continue
                    val name = b.optString("name", "").trim()
                    val usrRel = b.optString("usrRelPath", "").trim().ifBlank {
                        if (name.isNotBlank()) "bin/$name" else ""
                    }
                    if (usrRel.isBlank()) continue
                    bins.add(
                        DynamicToolBinary(
                            name = name.ifBlank { usrRel.substringAfterLast('/') },
                            shortName = b.optString("shortName", name.ifBlank { usrRel.substringAfterLast('/') }),
                            usrRelPath = usrRel,
                            bundledSo = b.optString("bundledSo", "").trim(),
                            envVar = b.optString("envVar", "").trim(),
                            smokeArg = b.optString("smokeArg", "").trim()
                        )
                    )
                }
            }
            if (bins.isEmpty()) continue
            list.add(
                DynamicToolSpec(
                    packageName = pkg,
                    displayName = obj.optString("displayName", pkg).ifBlank { pkg },
                    required = obj.optBoolean("required", false),
                    includeInFullApk = obj.optBoolean("includeInFullApk", false),
                    bundledVersion = obj.optString("bundledVersion", "1.0.0"),
                    binaries = bins
                )
            )
        }
        return list
    }

    private const val FALLBACK_TOOLS_MANIFEST_JSON = """
    {
      "schemaVersion": 1,
      "tools": [
        {
          "packageName": "nodejs-lts",
          "displayName": "Node.js Runtime",
          "required": true,
          "includeInFullApk": true,
          "bundledVersion": "24.22.3",
          "binaries": [
            { "name": "node", "shortName": "Node.js", "usrRelPath": "bin/node", "bundledSo": "libayush_node.so", "envVar": "", "smokeArg": "-v" }
          ]
        },
        {
          "packageName": "ffmpeg",
          "displayName": "FFmpeg + FFprobe",
          "required": false,
          "includeInFullApk": true,
          "bundledVersion": "9.1",
          "binaries": [
            { "name": "ffmpeg", "shortName": "FFmpeg", "usrRelPath": "bin/ffmpeg", "bundledSo": "libayush_ffmpeg.so", "envVar": "AYUSHSERVER_BIN_FFMPEG", "smokeArg": "-version" },
            { "name": "ffprobe", "shortName": "FFprobe", "usrRelPath": "bin/ffprobe", "bundledSo": "libayush_ffprobe.so", "envVar": "AYUSHSERVER_BIN_FFPROBE", "smokeArg": "-version" }
          ]
        },
        {
          "packageName": "qpdf",
          "displayName": "qpdf",
          "required": false,
          "includeInFullApk": true,
          "bundledVersion": "12.4.4",
          "binaries": [
            { "name": "qpdf", "shortName": "qpdf", "usrRelPath": "bin/qpdf", "bundledSo": "libayush_qpdf.so", "envVar": "AYUSHSERVER_BIN_QPDF", "smokeArg": "--version" }
          ]
        },
        {
          "packageName": "ghostscript",
          "displayName": "Ghostscript",
          "required": false,
          "includeInFullApk": true,
          "bundledVersion": "10.08.1",
          "binaries": [
            { "name": "gs", "shortName": "Ghostscript", "usrRelPath": "bin/gs", "bundledSo": "libayush_gs.so", "envVar": "AYUSHSERVER_BIN_GS", "smokeArg": "--version" }
          ]
        },
        {
          "packageName": "poppler",
          "displayName": "Poppler (pdftoppm/pdfinfo)",
          "required": false,
          "includeInFullApk": true,
          "bundledVersion": "26.11.0",
          "binaries": [
            { "name": "pdftoppm", "shortName": "pdftoppm", "usrRelPath": "bin/pdftoppm", "bundledSo": "libayush_pdftoppm.so", "envVar": "AYUSHSERVER_BIN_PDFTOPPM", "smokeArg": "-v" },
            { "name": "pdfinfo", "shortName": "pdfinfo", "usrRelPath": "bin/pdfinfo", "bundledSo": "libayush_pdfinfo.so", "envVar": "AYUSHSERVER_BIN_PDFINFO", "smokeArg": "-v" }
          ]
        }
      ]
    }
    """
}
