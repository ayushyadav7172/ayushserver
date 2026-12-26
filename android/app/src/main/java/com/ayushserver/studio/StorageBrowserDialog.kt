package com.ayushserver.studio

import android.content.Context
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import kotlin.math.roundToInt

object StorageBrowserDialog {

    fun show(
        context: Context,
        scope: CoroutineScope,
        title: String,
        allowedExtensions: Set<String>?,
        multiSelect: Boolean,
        onSelected: (List<StagedLocalFile>) -> Unit
    ) {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).roundToInt()

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(8))
        }

        val txtPath = TextView(context).apply {
            text = "/sdcard"
            textSize = 12f
            setTextColor(ContextCompat.getColor(context, R.color.accent_text))
            setPadding(0, 0, 0, dp(8))
        }
        root.addView(txtPath)

        val quickRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(8))
        }
        val listContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val scroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(360))
            addView(listContainer)
        }
        root.addView(quickRow)
        root.addView(scroll)

        val selectedMap = linkedMapOf<String, StagedLocalFile>()
        var currentDir = "/sdcard"
        var parentDir: String? = null
        var loadSeq = 0

        val dialogBuilder = MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setView(root)
            .setNegativeButton("Cancel", null)

        if (multiSelect) {
            dialogBuilder.setPositiveButton("Use Selected (0)") { _, _ ->
                if (selectedMap.isNotEmpty()) {
                    onSelected(selectedMap.values.toList())
                }
            }
        }

        val dialog = dialogBuilder.create()

        fun updatePositiveButton() {
            if (multiSelect) {
                dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)?.text =
                    "Use Selected (${selectedMap.size})"
            }
        }

        fun loadDir(targetPath: String) {
            val mySeq = ++loadSeq
            txtPath.text = "Loading $targetPath..."
            listContainer.removeAllViews()
            scope.launch {
                try {
                    LocalStudioApiClient.ensureServerRunning(context) { msg ->
                        if (mySeq == loadSeq && dialog.isShowing) txtPath.text = msg
                    }
                    val encoded = java.net.URLEncoder.encode(targetPath, "UTF-8")
                    val json = LocalStudioApiClient.requestJson("GET", "/api/browse?path=$encoded")
                    if (mySeq != loadSeq || !dialog.isShowing) return@launch
                    currentDir = json.optString("currentPath", targetPath)
                    parentDir = json.optString("parentPath", "").takeIf { it.isNotBlank() }
                    txtPath.text = currentDir

                    quickRow.removeAllViews()
                    if (parentDir != null) {
                        val upBtn = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                            text = "⬆ Up"
                            textSize = 11.5f
                            setOnClickListener { loadDir(parentDir!!) }
                        }
                        quickRow.addView(upBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)).apply { marginEnd = dp(6) })
                    }
                    for (shortcut in listOf("Storage" to "/sdcard", "Downloads" to "/sdcard/Download", "SAF" to "/saf")) {
                        val sBtn = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                            text = shortcut.first
                            textSize = 11.5f
                            setOnClickListener { loadDir(shortcut.second) }
                        }
                        quickRow.addView(sBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)).apply { marginEnd = dp(6) })
                    }

                    val items: JSONArray = json.optJSONArray("items") ?: JSONArray()
                    if (items.length() == 0) {
                        listContainer.addView(TextView(context).apply {
                            text = "Empty folder"
                            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                            setPadding(dp(8), dp(16), dp(8), dp(16))
                        })
                    }

                    for (i in 0 until items.length()) {
                        val item = items.optJSONObject(i) ?: continue
                        val name = item.optString("name", "")
                        val path = item.optString("path", "")
                        val isDir = item.optBoolean("isDirectory", false)
                        val size = item.optLong("size", 0L)
                        val sizeText = item.optString("sizeFormatted", LocalStudioApiClient.formatBytes(size))

                        if (!isDir && allowedExtensions != null) {
                            val ext = "." + name.substringAfterLast('.', "").lowercase()
                            if (ext !in allowedExtensions) continue
                        }

                        val rowBtn = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                            isAllCaps = false
                            textAlignment = android.view.View.TEXT_ALIGNMENT_TEXT_START
                            val isSelected = selectedMap.containsKey(path)
                            text = when {
                                isDir -> "📁  $name"
                                isSelected -> "✓  $name ($sizeText)"
                                else -> "📄  $name ($sizeText)"
                            }
                            setOnClickListener {
                                if (isDir) {
                                    loadDir(path)
                                } else {
                                    val entry = StagedLocalFile(path, name, size, copiedToTemp = false)
                                    if (multiSelect) {
                                        if (selectedMap.containsKey(path)) {
                                            selectedMap.remove(path)
                                            text = "📄  $name ($sizeText)"
                                        } else {
                                            selectedMap[path] = entry
                                            text = "✓  $name ($sizeText)"
                                        }
                                        updatePositiveButton()
                                    } else {
                                        dialog.dismiss()
                                        onSelected(listOf(entry))
                                    }
                                }
                            }
                        }
                        listContainer.addView(
                            rowBtn,
                            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                bottomMargin = dp(6)
                            }
                        )
                    }
                } catch (e: Exception) {
                    if (mySeq == loadSeq && dialog.isShowing) {
                        txtPath.text = "Browse error"
                        Toast.makeText(context, e.message ?: "Failed to browse storage", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        dialog.show()
        loadDir("/sdcard")
    }
}
