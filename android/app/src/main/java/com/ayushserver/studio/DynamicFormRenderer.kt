package com.ayushserver.studio

import android.content.Context
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlin.math.roundToInt

class DynamicFormController(
    private val context: Context,
    private val prefix: String = "",
    private val onStateChanged: (() -> Unit)? = null
) {
    val values: MutableMap<String, Any?> = linkedMapOf()
    private val updaters: MutableMap<String, (Any?) -> Unit> = linkedMapOf()

    private fun fullKey(key: String): String = if (prefix.isBlank()) key else "$prefix.$key"

    fun setValue(fullOrLocalKey: String, value: Any?) {
        val key = if (fullOrLocalKey.contains(".") || prefix.isBlank()) fullOrLocalKey else fullKey(fullOrLocalKey)
        values[key] = value
        updaters[key]?.invoke(value)
    }

    fun getString(key: String, default: String = ""): String {
        val raw = values[fullKey(key)] ?: values[key] ?: return default
        return raw.toString()
    }

    fun getBoolean(key: String, default: Boolean = false): Boolean {
        val raw = values[fullKey(key)] ?: values[key] ?: return default
        return when (raw) {
            is Boolean -> raw
            is Number -> raw.toInt() != 0
            else -> raw.toString().equals("true", ignoreCase = true)
        }
    }

    fun getFloat(key: String, default: Float = 0f): Float {
        val raw = values[fullKey(key)] ?: values[key] ?: return default
        return when (raw) {
            is Number -> raw.toFloat()
            else -> raw.toString().toFloatOrNull() ?: default
        }
    }

    fun renderFields(
        container: ViewGroup,
        fields: List<UiFieldSpec>,
        externalBindings: MutableMap<String, (Any?) -> Unit>? = null
    ) {
        container.removeAllViews()
        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).roundToInt()

        for (field in fields) {
            val fKey = fullKey(field.key)
            if (!values.containsKey(fKey)) {
                values[fKey] = field.defaultValue
            }

            when (field.type) {
                "select" -> {
                    val labelView = TextView(context).apply {
                        text = field.label
                        textSize = 12f
                        setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                        setPadding(0, dp(8), 0, dp(4))
                    }
                    container.addView(labelView)

                    val spinner = Spinner(context).apply {
                        background = ContextCompat.getDrawable(context, R.drawable.bg_surface_rounded)
                        setPopupBackgroundResource(R.color.bg_secondary)
                    }
                    val labels = field.options.map { it.label }
                    val adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item, labels).apply {
                        setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                    }
                    spinner.adapter = adapter

                    val initialVal = values[fKey]?.toString() ?: field.defaultValue?.toString() ?: ""
                    val initIdx = field.options.indexOfFirst { it.value == initialVal }.takeIf { it >= 0 } ?: 0
                    if (field.options.isNotEmpty()) {
                        values[fKey] = field.options[initIdx].value
                        spinner.setSelection(initIdx, false)
                    }

                    var suppressing = false
                    spinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                        override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                            if (suppressing) return
                            val chosen = field.options.getOrNull(position)?.value ?: return
                            values[fKey] = chosen
                            onStateChanged?.invoke()
                        }
                        override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
                    }

                    val updater: (Any?) -> Unit = { v ->
                        val target = v?.toString() ?: ""
                        val idx = field.options.indexOfFirst { it.value == target }
                        if (idx >= 0) {
                            suppressing = true
                            spinner.setSelection(idx, false)
                            suppressing = false
                        }
                    }
                    updaters[fKey] = updater
                    externalBindings?.put(fKey, updater)
                    container.addView(
                        spinner,
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    )
                }

                "switch" -> {
                    val sw = MaterialSwitch(context).apply {
                        text = field.label
                        textSize = 14f
                        setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                        isChecked = getBoolean(field.key, (field.defaultValue as? Boolean) ?: false)
                        setPadding(0, dp(8), 0, dp(4))
                    }
                    values[fKey] = sw.isChecked
                    var suppressing = false
                    sw.setOnCheckedChangeListener { _, isChecked ->
                        if (suppressing) return@setOnCheckedChangeListener
                        values[fKey] = isChecked
                        onStateChanged?.invoke()
                    }
                    val updater: (Any?) -> Unit = { v ->
                        val b = when (v) {
                            is Boolean -> v
                            else -> v.toString().equals("true", true)
                        }
                        suppressing = true
                        sw.isChecked = b
                        suppressing = false
                    }
                    updaters[fKey] = updater
                    externalBindings?.put(fKey, updater)
                    container.addView(sw)

                    if (field.hint.isNotBlank()) {
                        container.addView(TextView(context).apply {
                            text = field.hint
                            textSize = 11.5f
                            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                            setPadding(0, 0, 0, dp(6))
                        })
                    }
                }

                "slider" -> {
                    val header = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(0, dp(8), 0, 0)
                    }
                    val lbl = TextView(context).apply {
                        text = field.label
                        textSize = 12f
                        setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    val initialFloat = getFloat(
                        field.key,
                        (field.defaultValue as? Number)?.toFloat() ?: field.min
                    ).coerceIn(field.min, field.max)
                    values[fKey] = initialFloat

                    val badge = TextView(context).apply {
                        text = initialFloat.roundToInt().toString()
                        textSize = 12f
                        setTextColor(ContextCompat.getColor(context, R.color.accent_text))
                    }
                    header.addView(lbl)
                    header.addView(badge)
                    container.addView(header)

                    val slider = Slider(context).apply {
                        valueFrom = field.min
                        valueTo = field.max
                        stepSize = field.step
                        value = initialFloat
                    }
                    var suppressing = false
                    slider.addOnChangeListener { _, v, _ ->
                        badge.text = v.roundToInt().toString()
                        if (suppressing) return@addOnChangeListener
                        values[fKey] = v
                        onStateChanged?.invoke()
                    }
                    val updater: (Any?) -> Unit = { v ->
                        val f = ((v as? Number)?.toFloat() ?: v?.toString()?.toFloatOrNull() ?: field.min)
                            .coerceIn(field.min, field.max)
                        suppressing = true
                        slider.value = f
                        badge.text = f.roundToInt().toString()
                        suppressing = false
                    }
                    updaters[fKey] = updater
                    externalBindings?.put(fKey, updater)
                    container.addView(slider)
                }

                "presets" -> {
                    if (field.label.isNotBlank()) {
                        container.addView(TextView(context).apply {
                            text = field.label
                            textSize = 12f
                            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                            setPadding(0, dp(8), 0, dp(4))
                        })
                    }
                    val scroll = HorizontalScrollView(context).apply {
                        isHorizontalScrollBarEnabled = false
                    }
                    val row = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                    }
                    for (item in field.items) {
                        val btn = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                            text = item.label
                            textSize = 12f
                            setOnClickListener {
                                for ((k, v) in item.sets) {
                                    values[k] = v
                                    externalBindings?.get(k)?.invoke(v)
                                    updaters[k]?.invoke(v)
                                }
                                onStateChanged?.invoke()
                            }
                        }
                        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)).apply {
                            marginEnd = dp(8)
                        }
                        row.addView(btn, lp)
                    }
                    scroll.addView(row)
                    container.addView(scroll)
                }

                else -> {
                    // text, number, password
                    val til = TextInputLayout(
                        context,
                        null,
                        com.google.android.material.R.attr.textInputStyle
                    ).apply {
                        hint = field.label
                        if (field.hint.isNotBlank()) placeholderText = field.hint
                        val lp = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply {
                            topMargin = dp(8)
                        }
                        layoutParams = lp
                    }
                    val edit = TextInputEditText(til.context).apply {
                        setText(values[fKey]?.toString() ?: field.defaultValue?.toString() ?: "")
                        setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                        inputType = when (field.type) {
                            "number" -> InputType.TYPE_CLASS_NUMBER
                            "password" -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                            else -> InputType.TYPE_CLASS_TEXT
                        }
                    }
                    var suppressing = false
                    edit.addTextChangedListener(object : TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                        override fun afterTextChanged(s: Editable?) {
                            if (suppressing) return
                            values[fKey] = s?.toString() ?: ""
                            onStateChanged?.invoke()
                        }
                    })
                    val updater: (Any?) -> Unit = { v ->
                        suppressing = true
                        edit.setText(v?.toString() ?: "")
                        suppressing = false
                    }
                    updaters[fKey] = updater
                    externalBindings?.put(fKey, updater)
                    til.addView(edit)
                    container.addView(til)
                }
            }
        }
    }
}
