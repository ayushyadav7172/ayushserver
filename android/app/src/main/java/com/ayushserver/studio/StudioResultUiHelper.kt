package com.ayushserver.studio

import android.content.Context
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.roundToInt

data class OutputFileEntry(
    val name: String,
    val path: String,
    val sizeFormatted: String,
    val extraNote: String = ""
)

object StudioResultUiHelper {

    fun renderOutputCard(
        context: Context,
        scope: CoroutineScope,
        container: ViewGroup,
        title: String,
        summaryLine: String,
        outputs: List<OutputFileEntry>,
        zipEndpoint: String? = null
    ) {
        container.removeAllViews()
        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).roundToInt()

        val card = MaterialCardView(context).apply {
            setCardBackgroundColor(ContextCompat.getColor(context, R.color.bg_card))
            strokeColor = ContextCompat.getColor(context, R.color.status_green)
            strokeWidth = dp(1)
            radius = dp(14).toFloat()
        }

        val inner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }

        inner.addView(TextView(context).apply {
            text = title
            textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.status_green))
        })

        if (summaryLine.isNotBlank()) {
            inner.addView(TextView(context).apply {
                text = summaryLine
                textSize = 12.5f
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                setPadding(0, dp(4), 0, dp(8))
            })
        }

        if (outputs.size > 1) {
            val batchRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 0, 0, dp(8))
            }
            val btnSaveAll = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonStyle).apply {
                text = "Save All (${outputs.size})"
                textSize = 12f
                setOnClickListener {
                    isEnabled = false
                    scope.launch {
                        var saved = 0
                        for (entry in outputs) {
                            try {
                                LocalStudioApiClient.saveFileToDownloads(context, File(entry.path))
                                saved++
                            } catch (_: Exception) {
                            }
                        }
                        isEnabled = true
                        Toast.makeText(
                            context,
                            "Saved $saved/${outputs.size} file(s) to Downloads/AyushServer",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
            batchRow.addView(btnSaveAll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })

            if (!zipEndpoint.isNullOrBlank()) {
                val btnZip = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = "Save ZIP"
                    textSize = 12f
                    setOnClickListener {
                        isEnabled = false
                        scope.launch {
                            try {
                                val arr = JSONArray()
                                outputs.forEach { arr.put(it.path) }
                                val zipFile = File(context.cacheDir, "ayush_batch_${System.currentTimeMillis()}.zip")
                                LocalStudioApiClient.postJsonDownloadBytes(
                                    zipEndpoint,
                                    JSONObject().put("paths", arr),
                                    zipFile
                                )
                                val savedPath = LocalStudioApiClient.saveFileToDownloads(context, zipFile)
                                zipFile.delete()
                                Toast.makeText(context, "Saved $savedPath", Toast.LENGTH_LONG).show()
                            } catch (e: Exception) {
                                Toast.makeText(context, "ZIP error: ${e.message}", Toast.LENGTH_LONG).show()
                            } finally {
                                isEnabled = true
                            }
                        }
                    }
                }
                batchRow.addView(btnZip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            inner.addView(batchRow)
        }

        for (entry in outputs) {
            val itemBox = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = ContextCompat.getDrawable(context, R.drawable.bg_surface_rounded)
                setPadding(dp(10), dp(8), dp(10), dp(8))
            }

            itemBox.addView(TextView(context).apply {
                text = "${entry.name} (${entry.sizeFormatted})"
                textSize = 13f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            })
            itemBox.addView(TextView(context).apply {
                text = "Saved: ${entry.path}"
                textSize = 11f
                setTextColor(ContextCompat.getColor(context, R.color.accent_text))
                setPadding(0, dp(2), 0, 0)
            })
            if (entry.extraNote.isNotBlank()) {
                itemBox.addView(TextView(context).apply {
                    text = entry.extraNote
                    textSize = 11.5f
                    setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                    setPadding(0, dp(2), 0, 0)
                })
            }

            val btnRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(6), 0, 0)
            }

            val file = File(entry.path)
            val btnSave = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonStyle).apply {
                text = "Downloads"
                textSize = 11.5f
                setOnClickListener {
                    isEnabled = false
                    scope.launch {
                        try {
                            val saved = LocalStudioApiClient.saveFileToDownloads(context, file)
                            Toast.makeText(context, "Saved to $saved", Toast.LENGTH_LONG).show()
                        } catch (e: Exception) {
                            Toast.makeText(context, "Save failed: ${e.message}", Toast.LENGTH_LONG).show()
                        } finally {
                            isEnabled = true
                        }
                    }
                }
            }
            val btnOpen = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "Open"
                textSize = 11.5f
                setOnClickListener {
                    try {
                        LocalStudioApiClient.openFile(context, file)
                    } catch (e: Exception) {
                        Toast.makeText(context, "No app to open file: ${e.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            val btnShare = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "Share"
                textSize = 11.5f
                setOnClickListener {
                    try {
                        LocalStudioApiClient.shareFile(context, file)
                    } catch (e: Exception) {
                        Toast.makeText(context, "Share error: ${e.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            }

            btnRow.addView(btnSave, LinearLayout.LayoutParams(0, dp(36), 1.2f).apply { marginEnd = dp(4) })
            btnRow.addView(btnOpen, LinearLayout.LayoutParams(0, dp(36), 1f).apply { marginEnd = dp(4) })
            btnRow.addView(btnShare, LinearLayout.LayoutParams(0, dp(36), 1f))
            itemBox.addView(btnRow)

            inner.addView(
                itemBox,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(6)
                }
            )
        }

        card.addView(inner)
        container.addView(
            card,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12)
            }
        )
    }
}
