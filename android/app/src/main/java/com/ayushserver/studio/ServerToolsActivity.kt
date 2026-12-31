package com.ayushserver.studio

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.phlox.server.TrafficMonitor
import com.phlox.simpleserver.SHTTPSApp
import com.phlox.simpleserver.utils.FolderSourcePolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Dedicated full-screen pages for native server controls; no menu/dialog overlays. */
class ServerToolsActivity : AppCompatActivity() {
    companion object { const val EXTRA_PAGE = "server_tools_page" }

    private val prefs by lazy { ServerPreferences(this) }
    private val syncOptions by lazy { getSharedPreferences("sync_options", MODE_PRIVATE) }
    private val names = DeviceNameResolver()
    private val handler = Handler(Looper.getMainLooper())
    private val history = ArrayDeque<String>()
    private var page = "menu"
    private var busy = false
    private var changed = false
    private var deviceCards: LinearLayout? = null
    private var pendingRestore: SettingsBackup.Values? = null
    private var checkedUpdate: ProjectCheckResult? = null
    private lateinit var body: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var status: TextView

    private val night get() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    private val bg get() = if (night) Color.BLACK else Color.parseColor("#F3F6F8")
    private val surface get() = if (night) Color.parseColor("#141B20") else Color.WHITE
    private val foreground get() = if (night) Color.parseColor("#FAFAFA") else Color.parseColor("#101D29")
    private val secondary get() = if (night) Color.parseColor("#CED6DE") else Color.parseColor("#37495B")
    private val border get() = if (night) Color.parseColor("#53636A") else Color.parseColor("#C4CFD8")
    private val accent get() = if (night) Color.parseColor("#7DEAD1") else Color.parseColor("#006452")
    private val accentFg get() = if (night) Color.parseColor("#00281F") else Color.WHITE

    private val backupPicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && uri != null) {
            if (FolderSourcePolicy.isGoogleDrive(this, uri)) { message("Choose a local backup location.", true); return@registerForActivityResult }
            execute("Saving backup…") { withContext(Dispatchers.IO) { SettingsBackup.export(applicationContext, uri) }; message("Settings backup saved.") }
        }
    }
    private val restorePicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && uri != null) {
            if (FolderSourcePolicy.isGoogleDrive(this, uri)) { message("Choose a local backup file.", true); return@registerForActivityResult }
            execute("Reading backup…") {
                pendingRestore = withContext(Dispatchers.IO) { SettingsBackup.read(applicationContext, uri) }
                render()
                message("Review the saved settings below, then tap Restore settings.")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = savedInstanceState?.getString("page") ?: intent.getStringExtra(EXTRA_PAGE) ?: "menu"
        if (page !in setOf("menu","devices","battery","timer","backup","restore","rollback","cache","history","sync_preview")) page = "menu"
        savedInstanceState?.getStringArray("stack")?.let { history.addAll(it) }
        changed = savedInstanceState?.getBoolean("changed") ?: false
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { back() }
        })
        render()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("page",page)
        outState.putStringArray("stack",history.toTypedArray())
        outState.putBoolean("changed",changed)
    }
    override fun onPostResume() { super.onPostResume(); startDeviceRefresh() }
    override fun onPause() { handler.removeCallbacks(deviceRefresh); super.onPause() }
    override fun onDestroy() { handler.removeCallbacks(deviceRefresh); names.close(); super.onDestroy() }

    private fun dp(n: Int) = (n * resources.displayMetrics.density + .5f).toInt()
    private fun open(id: String) {
        if (busy) return
        history.addLast(page); page=id; render()
    }
    private fun back() {
        if (busy) { message("Please wait for the current operation."); return }
        if (history.isNotEmpty()) { page=history.removeLast(); render() }
        else { if(changed) setResult(Activity.RESULT_OK); finish() }
    }
    private fun markChanged() { changed=true; setResult(Activity.RESULT_OK) }
    private fun text(value:String, size:Float=15f, bold:Boolean=false, color:Int=foreground) = TextView(this).apply {
        this.text=value; textSize=size; setTextColor(color)
        if(bold) setTypeface(typeface,Typeface.BOLD)
        setLineSpacing(dp(2).toFloat(),1f)
    }
    private fun add(parent:LinearLayout, view:View, margin:Int=10) {
        parent.addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin=dp(margin)
        })
    }
    private fun description(value:String) = add(body,text(value,14f,color=secondary),6)
    private fun shape(fill:Int, stroke:Int=border, radius:Int=16) = GradientDrawable().apply {
        setColor(fill); cornerRadius=dp(radius).toFloat(); setStroke(dp(1),stroke)
    }
    private fun button(label:String, primary:Boolean=false, enabled:Boolean=true, action:()->Unit): MaterialButton {
        return MaterialButton(this).apply {
            text=label; isAllCaps=false; textSize=15f; setTypeface(typeface,Typeface.BOLD)
            gravity=Gravity.CENTER; isSingleLine=false; minHeight=dp(52); minimumHeight=dp(52)
            insetTop=0; insetBottom=0; cornerRadius=dp(12)
            val fill = if(primary) accent else surface
            val fg = if(primary) accentFg else foreground
            backgroundTintList=ColorStateList.valueOf(fill)
            setTextColor(fg); strokeColor=ColorStateList.valueOf(if(primary) fill else border)
            strokeWidth=dp(1); rippleColor=ColorStateList.valueOf(if(night) 0x33FFFFFF else 0x22000000)
            isEnabled=enabled; alpha=if(enabled) 1f else .48f
            setOnClickListener { if(!busy) action() }
        }
    }
    private fun action(label:String, primary:Boolean=false, enabled:Boolean=true, run:()->Unit) =
        add(body,button(label,primary,enabled,run),12)
    private fun card(parent:LinearLayout):LinearLayout = LinearLayout(this).apply {
        orientation=LinearLayout.VERTICAL; background=shape(surface); setPadding(dp(16),dp(12),dp(16),dp(14))
        add(parent,this,10)
    }
    private fun number(value:Int) = EditText(this).apply {
        inputType=InputType.TYPE_CLASS_NUMBER; setSingleLine(true); setText(value.toString())
        setTextColor(foreground); textSize=18f; background=shape(surface); setPadding(dp(14),dp(12),dp(14),dp(12))
    }
    private fun titleFor()=when(page) {
        "devices"->"Connected devices"; "battery"->"Battery protection"; "timer"->"Auto-stop timer"
        "backup"->"Backup settings"; "restore"->"Restore settings"; "rollback"->"Sync rollback"
        "cache"->"Media cache"; "history"->"UI history and recovery"; "sync_preview"->"Check GitHub changes"
        else->"Server tools"
    }
    private fun render() {
        handler.removeCallbacks(deviceRefresh); deviceCards=null
        window.statusBarColor=bg; window.navigationBarColor=bg
        window.decorView.systemUiVisibility=if(night) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val root=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setBackgroundColor(bg) }
        val toolbar=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL; setPadding(dp(16),dp(8),dp(16),dp(10)) }
        toolbar.addView(button("← Back") { back() },LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,ViewGroup.LayoutParams.WRAP_CONTENT))
        val heading=text(titleFor(),21f,true).apply { setPadding(dp(14),0,0,0) }
        toolbar.addView(heading,LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1f))
        root.addView(toolbar)
        val line=View(this).apply { setBackgroundColor(border) }
        root.addView(line,LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,dp(1)))
        scroll=ScrollView(this).apply { isFillViewport=true }
        body=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(16),dp(10),dp(16),dp(24)) }
        scroll.addView(body); root.addView(scroll,LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,0,1f))
        status=text("",14f,color=accent).apply { visibility=View.GONE; setPadding(dp(16),dp(8),dp(16),dp(12)) }
        root.addView(status)
        setContentView(root)
        when(page) {
            "devices"->renderDevices()
            "battery"->renderBattery()
            "timer"->renderTimer()
            "backup"->renderBackup()
            "restore"->renderRestore()
            "rollback"->renderRollback()
            "cache"->renderCache()
            "history"->renderHistory()
            "sync_preview"->renderSyncPreview()
            else->renderMenu()
        }
    }
    private fun message(value:String,error:Boolean=false) {
        status.text=value; status.setTextColor(if(error) if(night) Color.parseColor("#FF9AA7") else Color.parseColor("#A12637") else accent)
        status.visibility=View.VISIBLE
    }
    private fun execute(label:String, work:suspend ()->Unit) {
        if(busy) return
        busy=true; message(label)
        lifecycleScope.launch {
            try { work() }
            catch(e:Exception) { message(e.message ?: "Operation failed",true) }
            finally { busy=false }
        }
    }
    private fun renderMenu() {
        action("Connected devices") { open("devices") }
        action("Battery protection · "+if(prefs.batteryProtection) "On" else "Off") { open("battery") }
        action("Auto-stop timer · "+if(prefs.autoStopMinutes>0) "${prefs.autoStopMinutes} min" else "Off") { open("timer") }
        action("Backup settings") { open("backup") }
        action("Restore settings") { open("restore") }
        action("Rollback last GitHub sync") { open("rollback") }
        action("Clear media metadata cache") { open("cache") }
    }

    private val deviceRefresh=object:Runnable {
        override fun run() {
            if(page!="devices" || isFinishing || !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
            updateDevices()
            handler.postDelayed(this,2000)
        }
    }
    private fun startDeviceRefresh() {
        handler.removeCallbacks(deviceRefresh)
        if(page=="devices") {
            handler.postDelayed(deviceRefresh,2000)
        }
    }
    private fun renderDevices() {
        description("Recent HTTP clients · outgoing transfers only. Device names depend on network hostname or browser information.")
        deviceCards=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        add(body,deviceCards!!,8)
        updateDevices(); startDeviceRefresh()
    }
    private fun updateDevices() {
        val parent=deviceCards ?: return
        val y=scroll.scrollY; parent.removeAllViews()
        val rows=TrafficMonitor.INSTANCE.snapshot()
        if(rows.isEmpty()) {
            val box=card(parent); add(box,text("No recent HTTP clients",17f,true),0)
            add(box,text("Connect a device to the running server and open a file or the WebUI.",14f,color=secondary),8)
        } else {
            for(row in rows) {
                val (name,source)=names.label(row.ip,row.deviceHint)
                val box=card(parent)
                add(box,text(name,19f,true),0)
                add(box,text(source,12f,color=secondary),3)
                add(box,text("IP address: ${row.ip}",15f,true),10)
                add(box,text(if(row.active>0) "${row.active} active request(s)" else "Idle",14f,color=accent),3)
                add(box,text("Sent: ${Formatter.formatFileSize(this,row.bytes)}   ·   ${Formatter.formatFileSize(this,row.bytesPerSecond)}/s",14f),8)
                add(box,text("${row.requests} requests · Last seen ${java.text.DateFormat.getTimeInstance().format(java.util.Date(row.lastSeen))}",13f,color=secondary),3)
                if(row.path.isNotBlank()) add(box,text(row.path,12f,color=secondary),4)
            }
        }
        scroll.post { scroll.scrollTo(0,y) }
    }
    private fun renderBattery() {
        val enabled=MaterialSwitch(this).apply {
            text="Enable protection"; isChecked=prefs.batteryProtection; setTextColor(foreground); textSize=16f
            thumbTintList=ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked),intArrayOf()),intArrayOf(accentFg,foreground))
            trackTintList=ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked),intArrayOf()),intArrayOf(accent,border))
        }
        val min=number(prefs.batteryMinimumPercent); val max=number(prefs.batteryMaximumTemp)
        add(body,enabled); description("Stop if unplugged battery reaches (%) · 5–50"); add(body,min,4)
        description("Stop at battery temperature (°C) · 35–55"); add(body,max,4)
        description("Checks every 30 seconds while running. Protection can interrupt active playback or downloads.")
        action("Save protection",true) {
            val b=min.text.toString().toIntOrNull(); val t=max.text.toString().toIntOrNull()
            if(b==null || b !in 5..50 || t==null || t !in 35..55) message("Enter valid battery limits.",true)
            else { prefs.batteryProtection=enabled.isChecked; prefs.batteryMinimumPercent=b; prefs.batteryMaximumTemp=t; SimpleServerService.refreshPolicy(this); markChanged(); message("Protection settings saved.") }
        }
    }
    private fun renderTimer() {
        val deadline=SimpleServerService.autoStopAtElapsed
        if(deadline>0) add(body,text("Remaining: ${((deadline-SystemClock.elapsedRealtime()).coerceAtLeast(0)+59_999)/60_000} min",20f,true),4)
        val minutes=number(prefs.autoStopMinutes)
        description("Minutes from server start or saving this timer (0 = Off, max 1440)"); add(body,minutes,4)
        description("The timer restarts with each server restart. Stopping may interrupt active transfers.")
        action("Save timer",true) {
            val n=minutes.text.toString().toIntOrNull()
            if(n==null || n !in 0..1440) message("Enter 0–1440 minutes.",true)
            else { prefs.autoStopMinutes=n; SimpleServerService.refreshPolicy(this); markChanged(); render(); message("Timer saved.") }
        }
    }
    private fun renderBackup() {
        description("Save portable app and server preferences as a JSON file. Passwords, account credentials, folder access grants and personal files are not exported.")
        action("Choose backup location",true) {
            runCatching { backupPicker.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                type="application/json"; addCategory(Intent.CATEGORY_OPENABLE); putExtra(Intent.EXTRA_LOCAL_ONLY,true); putExtra(Intent.EXTRA_TITLE,"AyushServer-settings.json")
            }) }.onFailure { message("No backup file picker available.",true) }
        }
    }
    private fun renderRestore() {
        description("Select a local AyushServer settings backup. Review it before applying.")
        action("Choose backup file",true) {
            runCatching { restorePicker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                type="application/json"; addCategory(Intent.CATEGORY_OPENABLE); putExtra(Intent.EXTRA_LOCAL_ONLY,true)
            }) }.onFailure { message("No restore file picker available.",true) }
        }
        pendingRestore?.let { v ->
            val box=card(body)
            add(box,text("Port: ${v.port}\nTheme: ${v.theme}\nBattery protection: ${if(v.batteryProtection) "On" else "Off"}\nAuto-stop: ${v.autoStopMinutes} min"),0)
            description("Existing login, shared folder, LAN and file-access permissions stay unchanged. A running server will restart.")
            action("Restore settings",true) {
                val old=prefs.themeMode; SettingsBackup.apply(this,v); markChanged(); pendingRestore=null
                if(SimpleServerStateBus.state.value.status==ServerStatus.RUNNING) SimpleServerService.restartServer(this)
                else runCatching { SHTTPSApp.getInstance().notifyConfigChanged() }
                if(old!=prefs.themeMode) prefs.applySavedTheme() else { render(); message("Settings restored.") }
            }
        }
    }
    private fun renderRollback() {
        val available=RuntimeSyncRecovery.available(this)
        description(if(available) "Restore the previous full UI, WebUI and media player runtime. Personal files, settings and installed native tools are not changed. Auto sync will be disabled."
            else "No full snapshot yet. A snapshot is created before the next successful GitHub runtime update.")
        action("Restore previous runtime",true,available) {
            execute("Restoring previous runtime…") {
                withContext(Dispatchers.IO) { RuntimeSyncRecovery.rollback(applicationContext) }
                syncOptions.edit().putBoolean("auto",false).apply(); markChanged(); message("Previous runtime restored. Reload any open browsers.")
            }
        }
    }
    private fun renderCache() {
        description("Clears cached media metadata and converted subtitles. Your original videos and files stay unchanged.")
        action("Clear media cache",true) { execute("Clearing cache…") {
            withContext(Dispatchers.IO) { ShttpsMediaRouter.clearMediaCache(applicationContext) }
            message("Media cache cleared.")
        } }
    }
    private fun renderHistory() {
        description("Choose a previous layout or manage GitHub sync. Layout history does not replace the full runtime rollback.")
        action("Use bundled UI") { applyLayout(LiveConfig.bundled(this)) }
        action("Use latest synced UI") { applyLayout(null) }
        val auto=syncOptions.getBoolean("auto",false)
        action(if(auto) "Disable auto sync on launch" else "Enable auto sync on launch") {
            syncOptions.edit().putBoolean("auto",!auto).apply(); markChanged(); render(); message("Auto sync setting saved.")
        }
        action("Check changes before syncing") { checkedUpdate=null; open("sync_preview"); checkChanges() }
        action("Rollback last GitHub sync") { open("rollback") }
        val snapshots=runCatching { LiveConfig.snapshots(this) }.getOrDefault(emptyList())
        if(snapshots.isNotEmpty()) add(body,text("Previous layouts",17f,true),16)
        snapshots.forEach { item ->
            val stamp=java.text.DateFormat.getDateTimeInstance().format(java.util.Date(item.optLong("time")))
            action("Restore UI · ${item.optString("sha")} · $stamp") { applyLayout(item.getString("raw")) }
        }
    }
    private fun applyLayout(raw:String?) {
        runCatching { LiveConfig.use(this,raw); syncOptions.edit().putBoolean("auto",false).apply(); markChanged() }
            .onSuccess { message("Layout restored. Go back to view it.") }
            .onFailure { message(it.message ?: "Could not restore layout",true) }
    }
    private fun renderSyncPreview() {
        val check=checkedUpdate
        if(check==null) { description("Check GitHub main for compatible UI and WebUI updates."); action("Check now",true) { checkChanges() }; return }
        add(body,text("Commit: ${check.remoteCommitSha.take(7)}",17f,true))
        description(check.commitMessage)
        if(!check.updateAvailable) { description("Already up to date."); return }
        description(if(check.diffMode) (check.changedRuntimeFiles+check.removedRuntimeFiles.map{"Remove: $it"}).joinToString("\n") else "Full runtime update")
        action("Apply verified update",true) {
            execute("Syncing…") {
                val result=ProjectCodeUpdater.syncFromMainBranch(this,check) { msg,pct -> runOnUiThread { message("[$pct%] $msg") } }
                val pruned=TermuxAptUpdater.pruneRemovedToolsAfterSync(this)
                if(pruned.isNotEmpty() && SimpleServerStateBus.state.value.status==ServerStatus.RUNNING) SimpleServerService.restartServer(this)
                checkedUpdate=null; markChanged(); render(); message("Synced ${result.filesUpdated} file(s) to ${result.updatedCommitSha.take(7)}.")
            }
        }
    }
    private fun checkChanges() {
        execute("Checking GitHub…") {
            checkedUpdate=ProjectCodeUpdater.checkMainBranch(this)
            render(); message("Check complete.")
        }
    }
}
