package com.ayushserver.studio

import android.content.Context
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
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
    private val visibilityEvaluators: MutableList<() -> Unit> = mutableListOf()

    companion object {
        fun sanitizeSliderBounds(min: Float, max: Float, step: Float): Triple<Float, Float, Float> {
            val safeFrom = min
            val safeTo = if (max > safeFrom) max else safeFrom + 1f
            val safeStep = if (step > 0f && kotlin.math.abs(((safeTo - safeFrom) / step) - kotlin.math.round((safeTo - safeFrom) / step)) < 0.001f) {
                step
            } else {
                0f
            }
            return Triple(safeFrom, safeTo, safeStep)
        }

        fun snapSliderValue(rawValue: Float, safeFrom: Float, safeTo: Float, safeStep: Float): Float {
            val clamped = rawValue.coerceIn(safeFrom, safeTo)
            return if (safeStep > 0f) {
                (safeFrom + kotlin.math.round((clamped - safeFrom) / safeStep) * safeStep).coerceIn(safeFrom, safeTo)
            } else {
                clamped
            }
        }
    }

    private fun fullKey(key: String): String = if (prefix.isBlank()) key else "$prefix.$key"

    fun setValue(fullOrLocalKey: String, value: Any?) {
        val key = if (fullOrLocalKey.contains(".") || prefix.isBlank()) fullOrLocalKey else fullKey(fullOrLocalKey)
        values[key] = value
        updaters[key]?.invoke(value)
        evaluateConditions()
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

    private fun evaluateConditions() {
        visibilityEvaluators.forEach { it() }
    }

    private fun matchesConditions(showIf: Map<String, List<String>>): Boolean {
        if (showIf.isEmpty()) return true
        for ((depKey, allowedValues) in showIf) {
            val actual = (values[fullKey(depKey)] ?: values[depKey])?.toString() ?: ""
            if (allowedValues.none { it.equals(actual, ignoreCase = true) }) {
                return false
            }
        }
        return true
    }

    fun renderFields(
        container: ViewGroup,
        fields: List<UiFieldSpec>,
        externalBindings: MutableMap<String, (Any?) -> Unit>? = null
    ) {
        container.removeAllViews()
        visibilityEvaluators.clear()
        renderFieldList(container, fields, externalBindings)
        evaluateConditions()
    }

    private fun renderFieldList(
        container: ViewGroup,
        fields: List<UiFieldSpec>,
        externalBindings: MutableMap<String, (Any?) -> Unit>?
    ) {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).roundToInt()

        for (field in fields) {
            val fKey = fullKey(field.key)
            if (!values.containsKey(fKey) && field.type !in setOf("row", "notice", "divider", "presets")) {
                values[fKey] = field.defaultValue
            }

            val fieldWrapper = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }

            if (field.showIf.isNotEmpty()) {
                visibilityEvaluators.add {
                    fieldWrapper.visibility = if (matchesConditions(field.showIf)) View.VISIBLE else View.GONE
                }
            }

            when (field.type) {
                "divider" -> {
                    fieldWrapper.addView(View(context).apply {
                        setBackgroundColor(ContextCompat.getColor(context, R.color.stroke_subtle))
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            dp(1)
                        ).apply {
                            topMargin = dp(8)
                            bottomMargin = dp(4)
                        }
                    })
                }

                "notice" -> {
                    fieldWrapper.addView(TextView(context).apply {
                        text = field.label
                        textSize = 12f
                        setTextColor(ContextCompat.getColor(context, R.color.accent_text))
                        background = ContextCompat.getDrawable(context, R.drawable.bg_surface_rounded)
                        setPadding(dp(10), dp(8), dp(10), dp(8))
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = dp(8) }
                    })
                }

                "row" -> {
                    val row = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        )
                    }
                    field.children.forEachIndexed { idx, child ->
                        val col = LinearLayout(context).apply {
                            orientation = LinearLayout.VERTICAL
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                                if (idx < field.children.size - 1) marginEnd = dp(8)
                            }
                        }
                        renderFieldList(col, listOf(child), externalBindings)
                        row.addView(col)
                    }
                    fieldWrapper.addView(row)
                }

                "chips" -> {
                    if (field.label.isNotBlank()) {
                        fieldWrapper.addView(TextView(context).apply {
                            text = field.label
                            textSize = 12f
                            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                            setPadding(0, dp(8), 0, dp(4))
                        })
                    }
                    val scroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
                    val chipRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                    val chipButtons = mutableListOf<Pair<String, MaterialButton>>()
                    val initialVal = values[fKey]?.toString() ?: field.defaultValue?.toString()
                        ?: field.options.firstOrNull()?.value.orEmpty()
                    values[fKey] = initialVal

                    fun updateChipSelection(activeValue: String) {
                        val density = context.resources.displayMetrics.density
                        for ((optVal, btn) in chipButtons) {
                            val selected = optVal == activeValue
                            btn.backgroundTintList = ContextCompat.getColorStateList(
                                context,
                                if (selected) R.color.selected_bg else R.color.bg_elevated
                            )
                            btn.setTextColor(
                                ContextCompat.getColor(context, if (selected) R.color.selected_fg else R.color.text_primary)
                            )
                            btn.strokeColor = ContextCompat.getColorStateList(
                                context,
                                if (selected) R.color.selected_bg else R.color.stroke_subtle
                            )
                            btn.strokeWidth = (1.1f * density).toInt()
                        }
                    }

                    for (opt in field.options) {
                        val b = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                            text = opt.label
                            textSize = 12f
                            setOnClickListener {
                                values[fKey] = opt.value
                                updateChipSelection(opt.value)
                                evaluateConditions()
                                onStateChanged?.invoke()
                            }
                        }
                        chipButtons.add(opt.value to b)
                        chipRow.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)).apply { marginEnd = dp(6) })
                    }
                    updateChipSelection(initialVal)
                    val updater: (Any?) -> Unit = { v ->
                        val target = v?.toString() ?: ""
                        values[fKey] = target
                        updateChipSelection(target)
                        evaluateConditions()
                    }
                    updaters[fKey] = updater
                    externalBindings?.put(fKey, updater)
                    scroll.addView(chipRow)
                    fieldWrapper.addView(scroll)
                }

                "select" -> {
                    val labelView = TextView(context).apply {
                        text = field.label
                        textSize = 12f
                        setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                        setPadding(0, dp(8), 0, dp(4))
                    }
                    fieldWrapper.addView(labelView)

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
                        override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                            if (suppressing) return
                            val chosen = field.options.getOrNull(position)?.value ?: return
                            values[fKey] = chosen
                            evaluateConditions()
                            onStateChanged?.invoke()
                        }
                        override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
                    }

                    val updater: (Any?) -> Unit = { v ->
                        val target = v?.toString() ?: ""
                        values[fKey] = target
                        val idx = field.options.indexOfFirst { it.value == target }
                        if (idx >= 0) {
                            suppressing = true
                            spinner.setSelection(idx, false)
                            suppressing = false
                        }
                        evaluateConditions()
                    }
                    updaters[fKey] = updater
                    externalBindings?.put(fKey, updater)
                    fieldWrapper.addView(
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
                        evaluateConditions()
                        onStateChanged?.invoke()
                    }
                    val updater: (Any?) -> Unit = { v ->
                        val b = when (v) {
                            is Boolean -> v
                            else -> v.toString().equals("true", true)
                        }
                        values[fKey] = b
                        suppressing = true
                        sw.isChecked = b
                        suppressing = false
                        evaluateConditions()
                    }
                    updaters[fKey] = updater
                    externalBindings?.put(fKey, updater)
                    fieldWrapper.addView(sw)

                    if (field.hint.isNotBlank()) {
                        fieldWrapper.addView(TextView(context).apply {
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
                    val (safeFrom, safeTo, safeStep) = sanitizeSliderBounds(field.min, field.max, field.step)

                    val initialFloat = snapSliderValue(
                        getFloat(
                            field.key,
                            (field.defaultValue as? Number)?.toFloat() ?: safeFrom
                        ),
                        safeFrom,
                        safeTo,
                        safeStep
                    )
                    values[fKey] = initialFloat

                    val badge = TextView(context).apply {
                        text = initialFloat.roundToInt().toString()
                        textSize = 12f
                        setTextColor(ContextCompat.getColor(context, R.color.accent_text))
                    }
                    header.addView(lbl)
                    header.addView(badge)
                    fieldWrapper.addView(header)

                    val slider = Slider(context).apply {
                        valueFrom = safeFrom
                        valueTo = safeTo
                        stepSize = safeStep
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
                        val f = snapSliderValue(
                            (v as? Number)?.toFloat() ?: v?.toString()?.toFloatOrNull() ?: safeFrom,
                            safeFrom,
                            safeTo,
                            safeStep
                        )
                        values[fKey] = f
                        suppressing = true
                        slider.value = f
                        badge.text = f.roundToInt().toString()
                        suppressing = false
                    }
                    updaters[fKey] = updater
                    externalBindings?.put(fKey, updater)
                    fieldWrapper.addView(slider)
                }

                "presets" -> {
                    if (field.label.isNotBlank()) {
                        fieldWrapper.addView(TextView(context).apply {
                            text = field.label
                            textSize = 12f
                            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                            setPadding(0, dp(8), 0, dp(4))
                        })
                    }
                    val scroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
                    val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                    for (item in field.items) {
                        val btn = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                            text = item.label
                            textSize = 12f
                            setOnClickListener {
                                for ((k, v) in item.sets) {
                                    values[k] = v
                                    (externalBindings?.get(k) ?: updaters[k])?.invoke(v)
                                }
                                evaluateConditions()
                                onStateChanged?.invoke()
                            }
                        }
                        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)).apply {
                            marginEnd = dp(8)
                        }
                        row.addView(btn, lp)
                    }
                    scroll.addView(row)
                    fieldWrapper.addView(scroll)
                }

                else -> {
                    // text, number, password, textarea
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
                            "textarea" -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                            else -> InputType.TYPE_CLASS_TEXT
                        }
                        if (field.type == "textarea") {
                            minLines = 2
                            maxLines = 5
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
                        val str = v?.toString() ?: ""
                        values[fKey] = str
                        suppressing = true
                        edit.setText(str)
                        suppressing = false
                    }
                    updaters[fKey] = updater
                    externalBindings?.put(fKey, updater)
                    til.addView(edit)
                    fieldWrapper.addView(til)
                }
            }

            container.addView(fieldWrapper)
        }
    }
}
