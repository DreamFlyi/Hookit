package com.dreamfly.hookit.runtime

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import com.dreamfly.hookit.core.HookitUiStyle
import java.util.Locale

/**
 * HyperOS-style task sheet rendered in the host window. Native widgets keep the host independent
 * of Compose, module resources and overlay permission; colours and radii come from
 * [HookitUiStyle] so it reads as the same app as the manager.
 *
 * Phones: a floating card 12 dp above the navigation bar. Wide windows: a centred 420 dp card.
 */
internal class HostTaskDialog(host: Activity, private val hide: () -> Unit) {
    private val dark = host.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private val colors = if (dark) HookitUiStyle.dark else HookitUiStyle.light
    private val context = ContextThemeWrapper(host, if (dark) android.R.style.Theme_Material_Dialog_NoActionBar
        else android.R.style.Theme_Material_Light_Dialog_NoActionBar)
    private val density = context.resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).toInt()
    private fun shape(color: Long, radius: Int = HookitUiStyle.CONTROL_RADIUS) = GradientDrawable().apply {
        setColor(color.toInt()); cornerRadius = dp(radius).toFloat()
    }
    private val window = Dialog(context)
    private val content = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(24), dp(22), dp(24), dp(24))
    }
    private fun label(size: Float, color: Long, bold: Boolean = false, center: Boolean = true) = TextView(context).apply {
        textSize = size; setTextColor(color.toInt()); setLineSpacing(0f, 1.25f)
        if (bold) setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL), Typeface.BOLD)
        if (center) gravity = Gravity.CENTER_HORIZONTAL
    }
    private fun add(view: View, top: Int, width: Int = LinearLayout.LayoutParams.MATCH_PARENT) {
        content.addView(view, LinearLayout.LayoutParams(width, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) })
    }

    private val brand = label(11f, colors.secondary, true).apply { text = "HOOKIT"; letterSpacing = .16f }
    private val title = label(19f, colors.ink, true).apply { isAccessibilityHeading = true }
    private val status = label(12f, colors.accent, true).apply {
        background = shape(colors.softAccent, 50); setPadding(dp(12), dp(4), dp(12), dp(4))
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val detail = label(14f, colors.secondary)
    private val progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
        progressDrawable = LayerDrawable(arrayOf(
            shape(colors.inset, 3),
            ClipDrawable(shape(colors.accent, 3), Gravity.START, ClipDrawable.HORIZONTAL),
        )).apply {
            setId(0, android.R.id.background); setId(1, android.R.id.progress)
        }
        indeterminateTintList = ColorStateList.valueOf(colors.accent.toInt())
        minimumHeight = dp(6)
    }
    private val stats = label(12f, colors.secondary)
    private fun button(primary: Boolean) = label(16f, if (primary) colors.onAccent else colors.ink, true).apply {
        gravity = Gravity.CENTER; minimumHeight = dp(50); isClickable = true; isFocusable = true
        setPadding(dp(16), dp(12), dp(16), dp(12))
        val ripple = if (primary) 0x33FFFFFF else if (dark) 0x22FFFFFF else 0x14000000
        background = RippleDrawable(ColorStateList.valueOf(ripple), shape(if (primary) colors.accent else colors.inset),
            shape(0xFFFFFFFF))
    }
    private val primary = button(true)
    private val secondary = button(false)
    private val dismiss = button(false)
    private val suppress = button(false)
    private val actions = LinearLayout(context)
    private var dismissAction: () -> Unit = hide

    init {
        add(brand, 0, LinearLayout.LayoutParams.WRAP_CONTENT)
        add(title, 6)
        add(status, 10, LinearLayout.LayoutParams.WRAP_CONTENT)
        add(detail, 14)
        add(progress, 18)
        add(stats, 10)
        add(actions, 22)
        val metrics = host.windowManager.currentWindowMetrics
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val usableHeight = metrics.bounds.height() - insets.top - insets.bottom
        val usableWidth = metrics.bounds.width() - insets.left - insets.right
        val wide = usableWidth >= dp(600)
        val scroll = object : ScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val maximum = (usableHeight - dp(48)).coerceAtLeast(1)
                val available = if (View.MeasureSpec.getMode(heightMeasureSpec) == View.MeasureSpec.UNSPECIFIED)
                    maximum else minOf(maximum, View.MeasureSpec.getSize(heightMeasureSpec))
                super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(available, View.MeasureSpec.AT_MOST))
            }
        }.apply { isFillViewport = false; isVerticalScrollBarEnabled = false; addView(content) }
        window.setContentView(scroll)
        window.setCanceledOnTouchOutside(false)
        window.setOnCancelListener { dismissAction() }
        try { window.show() } catch (error: Exception) { window.dismiss(); throw error }
        window.window?.apply {
            setBackgroundDrawable(shape(colors.surface, HookitUiStyle.DIALOG_RADIUS))
            decorView.clipToOutline = true
            setDimAmount(if (dark) .6f else .3f)
            if (wide) {
                setGravity(Gravity.CENTER)
                setLayout(dp(420).coerceAtMost(usableWidth - dp(40)).coerceAtLeast(1), -2)
            } else {
                setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
                attributes = attributes.apply { y = insets.bottom + dp(12) }
                setLayout((usableWidth - dp(24)).coerceAtLeast(1), -2)
                setWindowAnimations(android.R.style.Animation_InputMethod)
            }
        }
    }

    val isShowing get() = window.isShowing
    fun dismiss() = window.dismiss()

    fun update(heading: String, message: String, done: Int, total: Int, files: Int, bytes: Long,
        terminal: Boolean, ready: Boolean, success: Boolean, adaptation: Boolean,
        primaryLabel: String, onPrimary: (() -> Unit)?, onSecondary: (() -> Unit)?, onCancel: (() -> Unit)?,
        dismissLabel: String? = null, onSuppress: (() -> Unit)? = null) {
        title.text = heading
        detail.text = message
        detail.visibility = if (message.isBlank()) View.GONE else View.VISIBLE
        val (statusText, statusColor, statusBackground) = when {
            terminal && success -> Triple("已完成", colors.success, colors.success)
            terminal -> Triple("任务已结束", colors.danger, colors.danger)
            ready -> Triple("需要重新适配", colors.warning, colors.warning)
            else -> Triple("正在处理", colors.accent, colors.accent)
        }
        status.text = statusText
        status.setTextColor(statusColor.toInt())
        status.background = shape((statusBackground and 0x00FFFFFF) or (if (dark) 0x33000000L else 0x1A000000L), 50)
        val showProgress = !ready && !terminal
        progress.visibility = if (showProgress) View.VISIBLE else View.GONE
        progress.isIndeterminate = total <= 0 && showProgress
        progress.max = total.coerceAtLeast(1)
        progress.progress = done.coerceIn(0, progress.max)
        stats.visibility = if (files > 0 || !adaptation && !ready || showProgress && total > 0) View.VISIBLE else View.GONE
        stats.text = buildString {
            if (total > 0) append("${done.coerceIn(0, total)} / $total")
            if (files > 0 || !adaptation) {
                if (isNotEmpty()) append("  ·  ")
                append("已接收 $files 个 DEX · ${String.format(Locale.ROOT, "%.1f", bytes / 1048576.0)} MiB")
            }
        }
        val bound = mutableListOf<TextView>()
        fun bind(view: TextView, text: String, action: (() -> Unit)?) {
            if (action == null) return
            view.text = text; view.isEnabled = true; view.alpha = 1f
            view.setOnClickListener {
                listOf(primary, secondary, dismiss, suppress).forEach { it.isEnabled = false; it.alpha = .6f }
                action.invoke()
            }
            bound += view
        }
        // Order follows HyperOS: the safe choice first (start / top), the emphasised action last.
        bind(dismiss, dismissLabel ?: if (terminal) "完成" else if (ready) "稍后处理" else "取消任务", onCancel ?: hide)
        bind(suppress, "不再提示", onSuppress)
        bind(secondary, if (onSecondary != null) "运行时 DEX 适配" else "后台继续", onSecondary ?: hide.takeIf { !ready && !terminal })
        bind(primary, primaryLabel, onPrimary)
        layoutActions(bound)
        dismissAction = if (ready || terminal) onCancel ?: hide else hide
    }

    /** Two actions sit side by side; three stack vertically with the primary action first. */
    private fun layoutActions(views: List<TextView>) {
        actions.removeAllViews()
        val row = views.size <= 2
        actions.orientation = if (row) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        val ordered = if (row) views else views.sortedBy { if (it === primary) 0 else 1 }
        ordered.forEachIndexed { index, view ->
            val params = if (row) LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { if (index > 0) marginStart = dp(12) }
            else LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { if (index > 0) topMargin = dp(10) }
            actions.addView(view, params)
        }
    }
}
