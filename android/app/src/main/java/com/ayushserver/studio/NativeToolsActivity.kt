package com.ayushserver.studio

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class NativeToolsActivity : AppCompatActivity() {

    private lateinit var rootContainer: LinearLayout
    private var txtSummary: TextView? = null
    private var txtRepoNote: TextView? = null
    private var listContainer: LinearLayout? = null
    private var btnSyncRepo: MaterialButton? = null

    private var repoStatuses: Map<String, ToolUpdateStatus> = emptyMap()
    private var repoMirror: String = ""

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(ContextCompat.getColor(this@NativeToolsActivity, R.color.bg_primary))
            isFillViewport = true
        }
        rootContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }
        scroll.addView(
            rootContainer,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        setContentView(scroll)

        buildShell()
        renderToolsList()
    }

    private fun buildShell() {
        rootContainer.removeAllViews()

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        }
        titleCol.addView(TextView(this).apply {
            text = "Native Tools & Engines"
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(this@NativeToolsActivity, R.color.text_primary))
        })
        txtSummary = TextView(this).apply {
            text = "Inspecting installed System & User tools..."
            textSize = 12.5f
            setTextColor(ContextCompat.getColor(this@NativeToolsActivity, R.color.text_secondary))
            setPadding(0, dp(3), 0, 0)
        }
        titleCol.addView(txtSummary)

        val btnBack = DynamicActionExecutor.createStyledButton(
            this,
            UiButtonSpec(label = "Close", style = "outlined")
        ).apply {
            textSize = 12f
            minWidth = 0
            minimumWidth = 0
            setOnClickListener { finish() }
        }
        headerRow.addView(titleCol)
        headerRow.addView(btnBack)
        rootContainer.addView(headerRow)

        val actionCard = makeCard()
        val actionInner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val actionHdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        actionHdr.addView(TextView(this).apply {
            text = "GitHub Sync & Termux Repo"
            textSize = 14.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(this@NativeToolsActivity, R.color.text_primary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        })
        btnSyncRepo = DynamicActionExecutor.createCompactActionButton(this, "Check Updates").apply {
            setOnClickListener { checkRepoAndManifest() }
        }
        actionHdr.addView(btnSyncRepo)
        actionInner.addView(actionHdr)

        txtRepoNote = TextView(this).apply {
            text = "System Tools come built inside the APK. User Tools are added after install via GitHub + Termux APT and can be completely deleted."
            textSize = 12f
            setTextColor(ContextCompat.getColor(this@NativeToolsActivity, R.color.text_secondary))
            setPadding(0, dp(6), 0, 0)
        }
        actionInner.addView(txtRepoNote)
        actionCard.addView(actionInner)
        rootContainer.addView(
            actionCard,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12)
            }
        )

        listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        rootContainer.addView(
            listContainer,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        )
    }

    private fun checkRepoAndManifest() {
        val btn = btnSyncRepo ?: return
        lifecycleScope.launch {
            DynamicActionExecutor.setActionPhase(this@NativeToolsActivity, btn, ActionButtonPhase.WORKING_BLUE, "Checking...")
            try {
                val projCheck = ProjectCodeUpdater.checkMainBranch(this@NativeToolsActivity)
                if (projCheck.changedRuntimeFiles.any { it.startsWith("app-ui/") }) {
                    ProjectCodeUpdater.syncFromMainBranch(this@NativeToolsActivity, projCheck) { msg, pct ->
                        runOnUiThread { txtRepoNote?.text = "[$pct%] $msg" }
                    }
                    TermuxAptUpdater.pruneRemovedToolsAfterSync(this@NativeToolsActivity)
                }
                val repoRes = TermuxAptUpdater.checkTermuxRepo(this@NativeToolsActivity)
                repoStatuses = repoRes.tools.associateBy { it.packageName }
                repoMirror = repoRes.mirrorUrl
                val updatesCount = repoRes.tools.count { it.updateAvailable }
                txtRepoNote?.text = "Synced manifest • Mirror: $repoMirror • $updatesCount update/install option(s) found."
                renderToolsList()
            } catch (e: Exception) {
                txtRepoNote?.text = "Check failed: ${e.message}"
                Toast.makeText(this@NativeToolsActivity, e.message ?: "Check failed", Toast.LENGTH_LONG).show()
            } finally {
                DynamicActionExecutor.setActionPhase(this@NativeToolsActivity, btn, ActionButtonPhase.IDLE, "Check Updates")
            }
        }
    }

    private fun renderToolsList() {
        val container = listContainer ?: return
        container.removeAllViews()

        val tools = TermuxAptUpdater.getAllNativeToolsInfo(this)
        val systemTools = tools.filter { it.isSystemTool }
        val userTools = tools.filter { !it.isSystemTool }

        val installedUserCount = userTools.count { it.isInstalled }
        txtSummary?.text = "${systemTools.size} System Tool(s) • $installedUserCount/${userTools.size} User Tool(s) installed"

        if (systemTools.isNotEmpty()) {
            container.addView(makeSectionTitle("System Tools (Bundled with APK)"))
            for (tool in systemTools) {
                container.addView(buildToolCard(tool), cardLp())
            }
        }

        container.addView(makeSectionTitle("User Tools (Added After Install)"))
        if (userTools.isEmpty()) {
            val emptyCard = makeCard()
            val inner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
            }
            inner.addView(TextView(this).apply {
                text = "No extra User Tools configured yet. Add any Termux package to app-ui/tools-manifest.json on GitHub and tap Sync."
                textSize = 12.5f
                setTextColor(ContextCompat.getColor(this@NativeToolsActivity, R.color.text_secondary))
            })
            emptyCard.addView(inner)
            container.addView(emptyCard, cardLp())
        } else {
            for (tool in userTools) {
                container.addView(buildToolCard(tool), cardLp())
            }
        }
    }

    private fun buildToolCard(tool: InstalledNativeToolInfo): View {
        val card = makeCard()
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }

        val hdrRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val leftCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        }

        val titleAndBadge = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleAndBadge.addView(TextView(this).apply {
            text = tool.displayName
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(this@NativeToolsActivity, R.color.text_primary))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(8)
            }
        })
        titleAndBadge.addView(makeTypeBadge(tool.isSystemTool))
        leftCol.addView(titleAndBadge)
        hdrRow.addView(leftCol)

        val remote = repoStatuses[tool.packageName]
        val actionBtn: MaterialButton? = when {
            !tool.isSystemTool && tool.isInstalled -> {
                DynamicActionExecutor.createCompactActionButton(this, "Delete").apply {
                    setOnClickListener { confirmAndDeleteUserTool(tool, this) }
                }
            }
            !tool.isSystemTool && !tool.isInstalled && tool.inManifest -> {
                DynamicActionExecutor.createCompactActionButton(this, "Install").apply {
                    setOnClickListener { installOrUpdateTool(tool, this, "Installing...") }
                }
            }
            tool.isSystemTool && remote?.updateAvailable == true -> {
                DynamicActionExecutor.createCompactActionButton(this, "Update").apply {
                    setOnClickListener { installOrUpdateTool(tool, this, "Updating...") }
                }
            }
            tool.isSystemTool && tool.hasAptOverride -> {
                DynamicActionExecutor.createCompactActionButton(this, "Revert APT").apply {
                    setOnClickListener { confirmAndRevertSystemApt(tool, this) }
                }
            }
            else -> null
        }

        if (actionBtn != null) {
            hdrRow.addView(actionBtn)
        } else {
            hdrRow.addView(TextView(this).apply {
                text = "Built-in"
                textSize = 11.5f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(this@NativeToolsActivity, R.color.status_green))
            })
        }

        inner.addView(hdrRow)

        val metaText = buildString {
            append("Package: ${tool.packageName}")
            if (tool.binaryNames.isNotEmpty()) {
                append("  •  Binaries: ${tool.binaryNames.joinToString(", ")}")
            }
            append("\nVersion: ${tool.installedVersion}  •  Source: ${tool.sourceLabel}")
            if (remote != null && remote.updateAvailable) {
                append("\nLatest Repo Version: ${remote.latestVersion}")
            }
            if (tool.userDiskBytes > 0L) {
                append("\nUser Storage Used: ${formatSizeBytes(tool.userDiskBytes)}")
            } else if (tool.isSystemTool) {
                append("\nStorage: Pre-installed inside APK (cannot be removed)")
            }
            if (!tool.inManifest) {
                append("\nNotice: Removed from GitHub manifest — tap Delete to clean up.")
            }
        }
        inner.addView(TextView(this).apply {
            text = metaText
            textSize = 12f
            setTextColor(ContextCompat.getColor(this@NativeToolsActivity, R.color.text_secondary))
            setPadding(0, dp(6), 0, 0)
        })

        card.addView(inner)
        return card
    }

    private fun installOrUpdateTool(tool: InstalledNativeToolInfo, btn: MaterialButton, workingLabel: String) {
        lifecycleScope.launch {
            DynamicActionExecutor.setActionPhase(this@NativeToolsActivity, btn, ActionButtonPhase.WORKING_GREEN, workingLabel)
            try {
                val wasRunning = SimpleServerStateBus.state.value.status == ServerStatus.RUNNING
                if (wasRunning) {
                    runOnUiThread { txtRepoNote?.text = "Stopping SHTTPS before updating tools..." }
                    SimpleServerService.stopServer(this@NativeToolsActivity)
                }
                TermuxAptUpdater.updateToolsFromTermuxRepo(
                    this@NativeToolsActivity,
                    listOf(tool.packageName)
                ) { msg, pct ->
                    runOnUiThread { txtRepoNote?.text = "[$pct%] $msg" }
                }
                Toast.makeText(this@NativeToolsActivity, "${tool.displayName} installed!", Toast.LENGTH_SHORT).show()
                if (wasRunning) {
                    SimpleServerService.startServer(this@NativeToolsActivity)
                }
                renderToolsList()
            } catch (e: Exception) {
                Toast.makeText(this@NativeToolsActivity, "Failed: ${e.message}", Toast.LENGTH_LONG).show()
                DynamicActionExecutor.setActionPhase(
                    this@NativeToolsActivity,
                    btn,
                    ActionButtonPhase.IDLE,
                    if (tool.isInstalled) "Update" else "Install"
                )
            }
        }
    }

    private fun confirmAndDeleteUserTool(tool: InstalledNativeToolInfo, btn: MaterialButton) {
        val sizeText = if (tool.userDiskBytes > 0L) " (~${formatSizeBytes(tool.userDiskBytes)})" else ""
        AlertDialog.Builder(this)
            .setTitle("Delete ${tool.displayName}?")
            .setMessage(
                "Completely delete '${tool.packageName}'$sizeText and its unused dependencies from device storage?"
            )
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                lifecycleScope.launch {
                    DynamicActionExecutor.setActionPhase(this@NativeToolsActivity, btn, ActionButtonPhase.WORKING_BLUE, "Deleting...")
                    try {
                        val wasRunning = SimpleServerStateBus.state.value.status == ServerStatus.RUNNING
                        if (wasRunning) {
                            SimpleServerService.stopServer(this@NativeToolsActivity)
                        }
                        val count = TermuxAptUpdater.uninstallTool(this@NativeToolsActivity, tool.packageName)
                        Toast.makeText(
                            this@NativeToolsActivity,
                            "Deleted ${tool.displayName} ($count files removed)",
                            Toast.LENGTH_LONG
                        ).show()
                        if (wasRunning) {
                            SimpleServerService.startServer(this@NativeToolsActivity)
                        }
                        renderToolsList()
                    } catch (e: Exception) {
                        Toast.makeText(this@NativeToolsActivity, "Delete failed: ${e.message}", Toast.LENGTH_LONG).show()
                        DynamicActionExecutor.setActionPhase(this@NativeToolsActivity, btn, ActionButtonPhase.IDLE, "Delete")
                    }
                }
            }
            .show()
    }

    private fun confirmAndRevertSystemApt(tool: InstalledNativeToolInfo, btn: MaterialButton) {
        AlertDialog.Builder(this)
            .setTitle("Revert APT Update for ${tool.displayName}?")
            .setMessage(
                "${tool.displayName} is a System Tool built into the APK. This will remove the downloaded APT update and revert to the APK's bundled version (${tool.bundledVersion})."
            )
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Revert") { _, _ ->
                lifecycleScope.launch {
                    DynamicActionExecutor.setActionPhase(this@NativeToolsActivity, btn, ActionButtonPhase.WORKING_BLUE, "Reverting...")
                    try {
                        val wasRunning = SimpleServerStateBus.state.value.status == ServerStatus.RUNNING
                        if (wasRunning) {
                            SimpleServerService.stopServer(this@NativeToolsActivity)
                        }
                        TermuxAptUpdater.uninstallTool(this@NativeToolsActivity, tool.packageName)
                        Toast.makeText(this@NativeToolsActivity, "Reverted ${tool.displayName} to Bundled APK", Toast.LENGTH_SHORT).show()
                        if (wasRunning) {
                            SimpleServerService.startServer(this@NativeToolsActivity)
                        }
                        renderToolsList()
                    } catch (e: Exception) {
                        Toast.makeText(this@NativeToolsActivity, "Revert failed: ${e.message}", Toast.LENGTH_LONG).show()
                        DynamicActionExecutor.setActionPhase(this@NativeToolsActivity, btn, ActionButtonPhase.IDLE, "Revert APT")
                    }
                }
            }
            .show()
    }

    private fun makeTypeBadge(isSystem: Boolean): TextView {
        val bgColor = ContextCompat.getColor(this, if (isSystem) R.color.action_restart_blue else R.color.selected_bg)
        val fgColor = if (isSystem) Color.WHITE else ContextCompat.getColor(this, R.color.selected_fg)
        val badgeBg = GradientDrawable().apply {
            setColor(bgColor)
            cornerRadius = dp(6).toFloat()
        }
        return TextView(this).apply {
            text = if (isSystem) "SYSTEM TOOL" else "USER TOOL"
            textSize = 10f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(fgColor)
            background = badgeBg
            setPadding(dp(7), dp(2), dp(7), dp(2))
        }
    }

    private fun makeSectionTitle(title: String): TextView = TextView(this).apply {
        text = title
        textSize = 14f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(ContextCompat.getColor(this@NativeToolsActivity, R.color.accent_text))
        setPadding(dp(2), dp(14), dp(2), dp(2))
    }

    private fun formatSizeBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format("%.1f KB", kb)
        val mb = kb / 1024.0
        return if (mb < 1024.0) String.format("%.2f MB", mb) else String.format("%.2f GB", mb / 1024.0)
    }

    private fun makeCard(): MaterialCardView = MaterialCardView(this).apply {
        setCardBackgroundColor(ContextCompat.getColor(this@NativeToolsActivity, R.color.bg_card))
        strokeColor = ContextCompat.getColor(this@NativeToolsActivity, R.color.stroke_subtle)
        strokeWidth = dp(1)
        radius = dp(14).toFloat()
    }

    private fun cardLp(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        }
}
