package com.ayushserver.studio

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.os.StatFs
import android.os.BatteryManager
import android.text.Editable
import android.text.TextWatcher
import android.view.*
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import org.json.JSONObject
import java.util.ArrayDeque

internal class LivePanel(private val a: MainActivity, val style: LiveStyle) {
    private val updates = mutableListOf<() -> Unit>()
    private val data = a.getSharedPreferences("live_panel_fields",Context.MODE_PRIVATE)
    private val stats = mutableMapOf<String,Int>()
    private val pages = style.live.optJSONObject("pages") ?: JSONObject()
    private fun dp(n:Int)=style.dp(n)
    private fun state() = SimpleServerStateBus.state.value
    private fun expand(s:String):String {
        val st=state()
        return s.replace("{status}",st.status.name).replace("{port}",st.port.toString())
            .replace("{folder}",st.rootDirLabel).replace("{auth}",st.authMode)
            .replace("{network}",if(st.allowLan) "LAN" else "Local only")
            .replace("{version}",BuildConfig.VERSION_NAME)
            .replace("{logs}",SimpleServerStateBus.logs.value.size.toString())
            .replace("{memory}",stats["memory"].toString()).replace("{storage}",stats["storage"].toString())
            .replace("{battery}",stats["battery"].toString())
    }
    fun tick() {
        val mem=ActivityManager.MemoryInfo()
        (a.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mem)
        stats["memory"]=(100-100*mem.availMem/mem.totalMem.coerceAtLeast(1)).toInt()
        val disk=StatFs(a.filesDir.path)
        stats["storage"]=(100-100*disk.availableBytes/disk.totalBytes.coerceAtLeast(1)).toInt()
        stats["battery"]=(a.getSystemService(Context.BATTERY_SERVICE) as BatteryManager)
            .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0,100)
        refresh()
    }
    fun refresh() { updates.toList().forEach { it() } }
    private fun bind(view:View, f:()->Unit) {
        updates.add(f)
        f()
        view.addOnAttachStateChangeListener(object:View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v:View) { if(f !in updates) updates.add(f) }
            override fun onViewDetachedFromWindow(v:View) { updates.remove(f) }
        })
    }
    private fun allowed(o: JSONObject):Boolean {
        val condition=o.optJSONObject("visibleWhen") ?: return o.optBoolean("visible",true)
        val s=state()
        return o.optBoolean("visible",true) &&
            (!condition.has("serverStatus") || condition.optString("serverStatus")==s.status.name) &&
            (!condition.has("lan") || condition.optBoolean("lan")==s.allowLan) &&
            (!condition.has("field") || data.getString(condition.optString("field"),"")==condition.optString("equals"))
    }
    fun watchNative(root: View) {
        val ids=style.live.optJSONObject("views") ?: return
        for (id in ids.keys()) {
            val rule=ids.optJSONObject(id) ?: continue
            val rid=a.resources.getIdentifier(id,"id",a.packageName)
            if(rid==0) continue
            val v=root.findViewById<View>(rid) ?: continue
            if (id in listOf("btnSimpleStart","btnSimpleStop","btnSimpleRestart","btnOpenSimpleWebUi","btnOpenSimpleBrowser") ||
                (rule.has("visibleWhen") && (v is MaterialButton || id in listOf("statusCard","storageCard","configCard")))) {
                bind(v) {
                    val st=state().status
                    val ok=when(id) {
                        "btnSimpleStart" -> st==ServerStatus.STOPPED || st==ServerStatus.ERROR
                        "btnSimpleStop" -> st==ServerStatus.RUNNING || st==ServerStatus.STARTING
                        "btnSimpleRestart","btnOpenSimpleWebUi","btnOpenSimpleBrowser" -> st==ServerStatus.RUNNING
                        else -> true
                    }
                    v.visibility=if(ok && allowed(rule)) View.VISIBLE else View.GONE
                }
            }
            if (v is MaterialButton && rule.optBoolean("haptic")) {
                v.setOnTouchListener { button,event ->
                    if(event.actionMasked==MotionEvent.ACTION_DOWN) button.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    false
                }
            }
            if (v is MaterialButton && rule.has("longAction")) v.setOnLongClickListener {
                run(rule.optString("longAction")); true
            }
        }
    }
    private fun column(horizontal:Boolean=false)=LinearLayout(a).apply {
        orientation=if(horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        isBaselineAligned=false
    }
    private fun run(action:String) {
        val cmd=expand(action)
        when {
            cmd=="ui:history" -> a.showUiHistory()
            cmd=="logs:clear" -> SimpleServerStateBus.clearLogs()
            cmd=="logs:copy" -> a.findViewById<View>(R.id.btnMainCopyLogs).performClick()
            cmd=="share:url" -> a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type="text/plain"
                putExtra(Intent.EXTRA_TEXT, NetworkAddressHelper.getAllIpv4Addresses(state().port).firstOrNull { !it.url.contains("127.0.0.1") }?.url ?: "http://127.0.0.1:${state().port}/")
            },"Share server URL"))
            cmd.startsWith("page:") -> showPage(cmd.substringAfter(':'))
            cmd.startsWith("message:") -> Toast.makeText(a,cmd.substringAfter(':'),Toast.LENGTH_LONG).show()
            cmd.startsWith("native:") -> {
                val id=cmd.substringAfter(':')
                if(id in setOf("btnSimplePickSaf","btnSimpleQrUrl","btnSimpleRefreshIps","btnSimpleCopyUrl","btnOpenSimpleWebUi","btnOpenSimpleBrowser","btnSimpleSaveConfig")) {
                    a.findViewById<View>(a.resources.getIdentifier(id,"id",a.packageName))?.takeIf { it.isEnabled }?.performClick()
                }
            }
            else -> DynamicActionExecutor.execute(a,a.lifecycleScope,cmd,a)
        }
    }
    private fun click(v:View,o:JSONObject) {
        val go={
            if(o.optBoolean("haptic")) v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            run(o.optString("action"))
            o.optJSONArray("actions")?.let { arr -> for(i in 0 until minOf(8,arr.length())) run(arr.optString(i)) }
        }
        if(o.has("confirm")) AlertDialog.Builder(a).setMessage(expand(o.optString("confirm")))
            .setNegativeButton("Cancel",null).setPositiveButton("Continue"){_,_->go()}.show()
        else go()
    }
    fun showPage(id:String) {
        val spec=pages.optJSONObject(id) ?: return
        val scroll=ScrollView(a)
        scroll.addView(page(id))
        AlertDialog.Builder(a).setTitle(spec.optString("title",id)).setView(scroll).setPositiveButton("Close",null).show()
    }
    fun page(id:String):LinearLayout = column().apply {
        setPadding(dp(16),dp(8),dp(16),dp(20))
        add(this,pages.optJSONObject(id))
    }
    fun add(parent:LinearLayout,config:JSONObject?) {
        val specs=config?.optJSONArray("children").objects().sortedBy { it.optInt("order") }
        for(o in specs) {
            val v=component(o)
            val row=parent.orientation==LinearLayout.HORIZONTAL
            val lp=if(row) LinearLayout.LayoutParams(0,-2,o.optDouble("weight",1.0).coerceIn(.1,10.0).toFloat())
                else LinearLayout.LayoutParams(-1,-2)
            lp.topMargin=dp(o.optInt("gap",8))
            if(row && parent.childCount>0) lp.marginStart=dp(8)
            parent.addView(v,lp)
            style.style(v,o)
            if(v is TextView && v !is EditText) v.text=expand(style.label(o,v.text.toString()))
            o.optJSONObject(if(style.night) "dark" else "light")?.let { style.style(v,it) }
            if(o.has("visibleWhen")) bind(v) { v.visibility=if(allowed(o)) View.VISIBLE else View.GONE }
            if(o.has("longAction")) v.setOnLongClickListener { run(o.optString("longAction")); true }
        }
    }
    private fun component(o:JSONObject):View {
        val key=o.optString("id")
        val label=style.label(o,"")
        fun save(s:String) {
            if(key.isNotEmpty()) data.edit().putString(key,s).apply()
            refresh()
        }
        val saved=data.getString(key,o.optString("value")).orEmpty()
        val options=o.optJSONArray("options")
        val items=List(minOf(80,options?.length() ?: 0)) { options!!.optString(it) }
        val kind=o.optString("type")
        return when(kind) {
            "row","column","card" -> column(kind=="row").apply {
                if(kind=="card") {
                    setPadding(dp(16),dp(12),dp(16),dp(16))
                    style.style(this,JSONObject().put("background",if(style.night) "#152129" else "#FFFFFF").put("radius",16))
                }
                add(this,o)
            }
            "grid" -> column().apply {
                o.optJSONArray("children").objects().chunked(o.optInt("columns",2).coerceIn(1,4)).forEach { group ->
                    val row=column(true)
                    addView(row)
                    add(row,JSONObject().put("children",org.json.JSONArray(group)))
                }
            }
            "expand" -> column().apply {
                val body=column()
                add(body,o)
                body.visibility=View.GONE
                addView(MaterialButton(a).apply {
                    text=label
                    setOnClickListener { body.visibility=if(body.visibility==View.GONE) View.VISIBLE else View.GONE }
                },-1,-2)
                addView(body)
            }
            "image" -> ImageView(a).apply {
                contentDescription=label
                adjustViewBounds=true
                maxHeight=dp(320)
                setImageResource(style.icon(o.optString("icon")))
                style.asset(o.optString("src"))?.let { f ->
                    val opt=BitmapFactory.Options().apply { inJustDecodeBounds=true }
                    BitmapFactory.decodeFile(f.path,opt)
                    if(opt.outWidth in 1..2048 && opt.outHeight in 1..2048) setImageBitmap(BitmapFactory.decodeFile(f.path))
                }
            }
            "divider" -> View(a).apply { minimumHeight=dp(1);setBackgroundColor(a.getColor(R.color.stroke_subtle)) }
            "button" -> MaterialButton(a).apply {
                text=label
                isAllCaps=false
                minimumHeight=dp(48)
                setOnClickListener { click(this,o) }
            }
            "switch","check" -> (if(kind=="switch") MaterialSwitch(a) as CompoundButton else CheckBox(a)).apply {
                text=label
                minimumHeight=dp(48)
                isChecked=saved.toBoolean()
                setOnCheckedChangeListener { _,value -> save(value.toString()) }
            }
            "input","search" -> EditText(a).apply {
                hint=label
                setSingleLine()
                if(kind=="input") setText(saved)
                addTextChangedListener(object: TextWatcher {
                    override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int) {}
                    override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int) {}
                    override fun afterTextChanged(s:Editable?) {
                        if(kind=="input") save(s.toString().take(512))
                        else (parent as? LinearLayout)?.let { p ->
                            for(i in 0 until p.childCount) {
                                val child=p.getChildAt(i)
                                if(child is TextView && child !is EditText && child !is android.widget.Button) child.visibility=if(child.text.contains(s.toString(),true)) View.VISIBLE else View.GONE
                            }
                        }
                    }
                })
            }
            "select" -> Spinner(a).apply {
                adapter=ArrayAdapter(a,android.R.layout.simple_spinner_dropdown_item,items)
                setSelection(items.indexOf(saved).coerceAtLeast(0))
                onItemSelectedListener=object:AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(p:AdapterView<*>?,v:View?,position:Int,id:Long) { save(items[position]) }
                    override fun onNothingSelected(p:AdapterView<*>?) {}
                }
            }
            "radio" -> RadioGroup(a).apply {
                items.forEach { option -> addView(RadioButton(a).apply {
                    id=View.generateViewId();text=option;isChecked=option==saved
                    setOnClickListener { save(option) }
                }) }
            }
            "slider" -> SeekBar(a).apply {
                contentDescription=label
                max=o.optInt("max",100).coerceIn(1,10000)
                progress=saved.toIntOrNull() ?: 0
                setOnSeekBarChangeListener(object: SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(b:SeekBar?,p:Int,user:Boolean) { if(user) save(p.toString()) }
                    override fun onStartTrackingTouch(b:SeekBar?) {}
                    override fun onStopTrackingTouch(b:SeekBar?) {}
                })
            }
            "progress" -> ProgressBar(a,null,android.R.attr.progressBarStyleHorizontal).apply {
                contentDescription=label
                bind(this) { progress=stats[o.optString("source")] ?: o.optInt("value") }
            }
            "chart" -> object: View(a) {
                val samples=ArrayDeque<Int>()
                val ink=Paint(Paint.ANTI_ALIAS_FLAG).apply { color=a.getColor(R.color.accent_primary);strokeWidth=dp(2).toFloat() }
                init {
                    minimumHeight=dp(72)
                    contentDescription=label
                    bind(this) {
                        samples.addLast(stats[o.optString("source")] ?: 0)
                        if(samples.size>40) samples.removeFirst()
                        invalidate()
                    }
                }
                override fun onDraw(canvas:Canvas) {
                    val list=samples.toList()
                    val step=width/39f
                    for(i in 1 until list.size) canvas.drawLine((i-1)*step,height*(1-list[i-1]/100f),i*step,height*(1-list[i]/100f),ink)
                }
            }
            "table" -> column().apply {
                val rows=o.optJSONArray("rows")
                for(i in 0 until (rows?.length() ?: 0)) {
                    val cells=rows?.optJSONArray(i) ?: continue
                    val line=column(true)
                    for(j in 0 until minOf(6,cells.length())) line.addView(TextView(a).apply {
                        text=cells.optString(j);setPadding(dp(4),dp(6),dp(4),dp(6))
                    },LinearLayout.LayoutParams(0,-2,1f))
                    addView(line)
                }
            }
            else -> TextView(a).apply {
                textSize=if(kind=="metric") 19f else 15f
                bind(this) { text=expand(label) }
            }
        }
    }
}
