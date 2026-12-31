package com.ayushserver.studio

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.view.*
import android.widget.*
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import org.json.JSONObject
import java.io.File
import kotlin.math.roundToInt

internal class LiveStyle(val context: Context, val live: JSONObject) {
    val night = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    val palette = live.optJSONObject(if (night) "dark" else "light") ?: JSONObject()
    private val words = live.optJSONObject("translations")?.optJSONObject(context.resources.configuration.locales[0].language)
    fun dp(n: Int) = (n.coerceIn(0,800)*context.resources.displayMetrics.density).roundToInt()
    fun label(o: JSONObject, fallback: String) = words?.optString(o.optString("id"),o.optString("text",fallback)) ?: o.optString("text",fallback)
    fun asset(name: String): File? {
        if (!name.matches(Regex("[A-Za-z0-9_-]+[.](png|jpg|webp|ttf|otf)"))) return null
        return File(context.filesDir,"server/app-ui/assets/$name").takeIf { it.isFile && it.length() <= 2000000 }
    }
    fun icon(key: String) = when(key) {
        "play" -> android.R.drawable.ic_media_play
        "stop" -> android.R.drawable.ic_media_pause
        "refresh" -> android.R.drawable.ic_popup_sync
        "share" -> android.R.drawable.ic_menu_share
        "folder" -> android.R.drawable.ic_menu_agenda
        "settings" -> android.R.drawable.ic_menu_preferences
        "help" -> android.R.drawable.ic_menu_help
        "search" -> android.R.drawable.ic_menu_search
        "info" -> android.R.drawable.ic_menu_info_details
        "save" -> android.R.drawable.ic_menu_save
        "close" -> android.R.drawable.ic_menu_close_clear_cancel
        else -> 0
    }
    private fun name(v: View): String = (v.tag as? String)?.removePrefix("live:")?.takeIf { (v.tag as String).startsWith("live:") }
        ?: if (v.id == View.NO_ID) "" else runCatching { v.resources.getResourceEntryName(v.id) }.getOrDefault("")
    fun rule(id: String): JSONObject? = live.optJSONObject("views")?.optJSONObject(id)
    fun applyTree(v: View) {
        val id = name(v)
        val o = rule(id)
        val kind = when (v) {
            is MaterialButton -> "button"
            is MaterialCardView -> "card"
            is MaterialSwitch -> "switch"
            is TextView -> "text"
            else -> ""
        }
        if (kind.isNotEmpty()) {
            live.optJSONObject("defaults")?.optJSONObject(kind)?.let { style(v,it) }
            palette.optJSONObject(kind)?.let { style(v,it) }
        }
        if (o != null) style(v,o)
        palette.optJSONObject("views")?.optJSONObject(id)?.let { style(v,it) }
        if (v is TextView && v !is EditText && words?.has(id) == true) v.text = words.optString(id)
        if (v !is LinearLayout && v !is FrameLayout && v !is ScrollView) return
        val group = v as ViewGroup
        val children = List(group.childCount) { group.getChildAt(it) }
        if (group is LinearLayout && group !is RadioGroup && children.any { rule(name(it))?.has("order")==true }) {
            val sorted = children.withIndex().sortedBy { rule(name(it.value))?.optInt("order",it.index) ?: it.index }
            sorted.forEachIndexed { index, entry ->
                if (group.getChildAt(index) !== entry.value) {
                    group.removeView(entry.value)
                    group.addView(entry.value,index)
                }
            }
        }
        children.forEach { applyTree(it) }
    }
    fun style(v: View,o: JSONObject) {
        fun color(key:String) = if (o.has(key)) Color.parseColor(o.getString(key)) else null
        fun states(base:Int) = ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled),intArrayOf(android.R.attr.state_pressed),intArrayOf()),
            intArrayOf(color("disabled") ?: Color.argb(100,Color.red(base),Color.green(base),Color.blue(base)), color("pressed") ?: base,base))
        val bg = color("background")
        val fg = color("foreground")
        val radius = dp(o.optInt("radius",12)).toFloat()
        if (!o.optBoolean("visible",true)) v.visibility=View.GONE
        if (o.has("opacity")) v.alpha=o.optDouble("opacity",1.0).coerceIn(0.1,1.0).toFloat()
        if (o.has("elevation")) v.elevation=dp(o.optInt("elevation")).toFloat()
        if (o.has("padding")) dp(o.optInt("padding")).let { v.setPadding(it,it,it,it) }
        if (o.has("height")) v.minimumHeight=dp(o.optInt("height").coerceAtLeast(48))
        (v.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
            if (o.has("margin")) dp(o.optInt("margin")).let { lp.setMargins(it,it,it,it) }
            if (o.has("marginTop")) lp.topMargin=dp(o.optInt("marginTop"))
            if (lp is LinearLayout.LayoutParams && o.has("weight")) {
                lp.weight=o.optDouble("weight",1.0).coerceIn(0.1,10.0).toFloat()
                if ((v.parent as? LinearLayout)?.orientation==LinearLayout.HORIZONTAL) lp.width=0
            } else if (o.has("width")) lp.width=dp(o.optInt("width").coerceAtLeast(48))
        }
        if (v is TextView) {
            if (o.has("text") && v !is EditText) v.text=o.getString("text")
            if (o.has("hint")) v.hint=o.getString("hint")
            if (fg!=null) v.setTextColor(fg)
            if (o.has("size")) v.textSize=o.optInt("size").coerceIn(11,48).toFloat()
            if (o.has("bold")) v.setTypeface(v.typeface,if(o.optBoolean("bold")) Typeface.BOLD else Typeface.NORMAL)
            if (o.has("font")) {
                val font=o.optString("font")
                val f=asset(font)
                if (f!=null) runCatching { v.typeface=Typeface.createFromFile(f) }
                else v.typeface=Typeface.create(font,v.typeface?.style ?: Typeface.NORMAL)
            }
            if(o.has("align")) v.gravity=Gravity.CENTER_VERTICAL or when(o.optString("align")) {
                "center" -> Gravity.CENTER
                "end" -> Gravity.END
                else -> Gravity.START
            }
        }
        when(v) {
            is MaterialButton -> {
                if (bg!=null) v.backgroundTintList=states(bg)
                if (o.has("radius")) v.cornerRadius=radius.toInt()
                if (o.has("stroke")) {
                    v.strokeColor=ColorStateList.valueOf(color("stroke")!!)
                    v.strokeWidth=dp(o.optInt("strokeWidth",1))
                }
                if(o.has("icon")) {
                    v.setIconResource(icon(o.optString("icon")))
                    v.iconGravity=if (o.optString("iconSide")=="end") MaterialButton.ICON_GRAVITY_TEXT_END else MaterialButton.ICON_GRAVITY_TEXT_START
                    v.iconTint=v.textColors
                }
            }
            is MaterialCardView -> {
                if(bg!=null) v.setCardBackgroundColor(bg)
                if(o.has("radius")) v.radius=radius
                color("stroke")?.let { v.strokeColor=it; v.strokeWidth=dp(o.optInt("strokeWidth",1)) }
            }
            is MaterialSwitch -> {
                val on=color("onColor")
                val off=color("offColor")
                if(on!=null && off!=null) {
                    v.trackTintList=ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked),intArrayOf()),intArrayOf(on,off))
                    v.trackDecorationTintList=v.trackTintList
                }
            }
            else -> if(bg!=null) v.background=GradientDrawable().apply {
                cornerRadius=radius
                val end=color("gradientEnd")
                if(end==null) setColor(bg) else colors=intArrayOf(bg,end)
                color("stroke")?.let { setStroke(dp(o.optInt("strokeWidth",1)),it) }
            }
        }
    }
    companion object {
        fun screen(root:View, id:String) {
            val live=JSONObject(LiveConfig.source(root.context).first).optJSONObject("live") ?: return
            root.tag="live:$id"
            LiveStyle(root.context,live).applyTree(root)
        }
    }
}
