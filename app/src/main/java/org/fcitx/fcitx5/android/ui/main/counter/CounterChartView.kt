/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 fcitx5-android-bibi-keyboard-scbh-counter Contributors
 */
package org.fcitx.fcitx5.android.ui.main.counter

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import com.google.android.material.R as MaterialR
import org.fcitx.fcitx5.android.utils.themeColor
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 输入统计折线图。
 *
 * 特性对齐参考实现（Rime-input-counter 的图表页面）：
 * - 左轴 = 上屏字数（蓝），右轴 = 按键次数（橙），两条折线各自独立缩放；
 * - 可横向拖动查看历史，默认定位到最右侧（最新数据）；
 * - 平均线（按当前显示的数据计算，字/键各自一条）；
 * - 星期底色（每个数据点覆盖的那一天染成对应星期的半透明底色）；
 * - 阈值过滤（“隐藏 [x] 及以下的数值”，0 = 隐藏 0 值，-1 = 不隐藏）；
 * - 单击数据点回调，用于展开该时间段的按键明细。
 */
class CounterChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class Metric { WORDS, KEYS }

    data class Point(
        val tag: String,
        val label: String,
        val dateLabel: String,
        val words: Long,
        val keys: Long,
        /** words 里由语音输入贡献的字数，键盘字数 = words - voiceWords */
        val voiceWords: Long = 0
    ) {
        val keyboardWords: Long
            get() = (words - voiceWords).coerceAtLeast(0)
    }

    var onPointClick: ((Point) -> Unit)? = null

    private val density = resources.displayMetrics.density

    private fun dp(v: Float) = v * density

    private val leftAxisWidth = dp(42f)
    private val rightAxisWidth = dp(42f)
    private val topPadding = dp(12f)
    private val bottomPadding = dp(24f)
    private val step = dp(9f)

    private val wordColor = Color.parseColor("#2563EB")
    private val keyColor = Color.parseColor("#F59E0B")
    /** 拆分视图：键盘输入（绿）、语音输入（灰） */
    private val keyboardColor = Color.parseColor("#16A34A")
    private val voiceColor = Color.parseColor("#6B7280")
    private val gridColor = context.themeColor(MaterialR.attr.colorOutlineVariant)
    private val axisColor = context.themeColor(MaterialR.attr.colorOutline)
    private val textColor = context.themeColor(MaterialR.attr.colorOnSurfaceVariant)

    // 周日 … 周六（半透明底色）
    private val weekdayColors = intArrayOf(
        Color.argb(26, 239, 68, 68),
        Color.argb(24, 59, 130, 246),
        Color.argb(24, 16, 185, 129),
        Color.argb(26, 245, 158, 11),
        Color.argb(24, 139, 92, 246),
        Color.argb(24, 236, 72, 153),
        Color.argb(24, 20, 184, 166)
    )

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = gridColor
        strokeWidth = dp(0.7f)
    }
    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = axisColor
        strokeWidth = dp(0.7f)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = textColor
        textSize = dp(9f)
    }
    private val smallTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = textColor
        textSize = dp(8.5f)
    }
    private val wordLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = wordColor
        strokeWidth = dp(1.4f)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val keyLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = keyColor
        strokeWidth = dp(1.4f)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val wordAvgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(140, 37, 99, 235)
        strokeWidth = dp(1f)
        style = Paint.Style.STROKE
    }
    private val keyboardLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = keyboardColor
        strokeWidth = dp(1.4f)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val voiceLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = voiceColor
        strokeWidth = dp(1.4f)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val keyboardAvgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(130, 22, 163, 74)
        strokeWidth = dp(1f)
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(dp(4f), dp(3f)), 0f)
    }
    private val voiceAvgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(130, 107, 114, 128)
        strokeWidth = dp(1f)
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(dp(4f), dp(3f)), 0f)
    }
    private val keyAvgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(150, 245, 158, 11)
        strokeWidth = dp(1f)
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(dp(4f), dp(3f)), 0f)
    }
    private val bandPaint = Paint()
    private val emptyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.themeColor(MaterialR.attr.colorOutline)
        textSize = dp(12f)
        textAlign = Paint.Align.CENTER
    }

    private var allPoints: List<Point> = emptyList()
    private var visiblePoints: List<Point> = emptyList()
    private var weekdayOf: IntArray = IntArray(0)
    private var hiddenCount = 0

    private var metric = Metric.WORDS
    private var threshold = 0
    private var showAverage = true
    private var weekdayBand = false
    /** 是否把上屏字数拆成「键盘 / 语音」两条线 */
    private var splitWords = false

    private var maxWords = 1L
    private var maxKeys = 1L
    private var avgWords = 0.0
    private var avgKeys = 0.0
    private var avgKeyboardWords = 0.0
    private var avgVoiceWords = 0.0

    private var scrollOffset = 0f
    private var maxScroll = 0f

    private var lastTouchX = 0f
    private var downX = 0f
    private var downY = 0f
    private var dragging = false

    init {
        isClickable = true
        isFocusable = true
        resolveThemeColors()
    }

    private fun resolveThemeColors() {
        val tv = TypedValue()
        if (context.theme.resolveAttribute(android.R.attr.textColorSecondary, tv, true)) {
            textColor.let {
                textPaint.color = tv.data
                smallTextPaint.color = tv.data
                axisPaint.color = tv.data
            }
        }
        if (context.theme.resolveAttribute(android.R.attr.textColorTertiary, tv, true)) {
            gridPaint.color = tv.data and 0x22FFFFFF
        }
    }

    fun configure(
        metric: Metric,
        threshold: Int,
        showAverage: Boolean,
        weekdayBand: Boolean,
        splitWords: Boolean = false
    ) {
        this.metric = metric
        this.threshold = threshold
        this.showAverage = showAverage
        this.weekdayBand = weekdayBand
        this.splitWords = splitWords && metric == Metric.WORDS
        rebuild()
    }

    fun submit(points: List<Point>, keepPosition: Boolean = false) {
        val oldMax = maxScroll
        val oldOffset = scrollOffset
        allPoints = points
        rebuild()
        if (keepPosition && oldMax > 0f) {
            scrollOffset = min(oldOffset, maxScroll)
        } else {
            scrollOffset = maxScroll
        }
        invalidate()
    }

    /** 当前过滤后被隐藏的点数（供界面显示） */
    val hiddenPointCount: Int
        get() = hiddenCount

    private fun rebuild() {
        val filtered = if (threshold >= 0) {
            allPoints.filter {
                when (metric) {
                    Metric.WORDS -> it.words > threshold
                    Metric.KEYS -> it.keys > threshold
                }
            }
        } else allPoints
        hiddenCount = allPoints.size - filtered.size
        visiblePoints = filtered
        weekdayOf = IntArray(filtered.size) {
            runCatching { LocalDate.parse(filtered[it].dateLabel).dayOfWeek.value % 7 }.getOrDefault(-1)
        }
        maxWords = 1L
        maxKeys = 1L
        var sumWords = 0.0
        var sumKeys = 0.0
        var sumKeyboard = 0.0
        var sumVoice = 0.0
        filtered.forEach {
            if (it.words > maxWords) maxWords = it.words
            if (it.keys > maxKeys) maxKeys = it.keys
            sumWords += it.words
            sumKeys += it.keys
            sumKeyboard += it.keyboardWords
            sumVoice += it.voiceWords
        }
        val n = filtered.size
        avgWords = if (n == 0) 0.0 else sumWords / n
        avgKeys = if (n == 0) 0.0 else sumKeys / n
        avgKeyboardWords = if (n == 0) 0.0 else sumKeyboard / n
        avgVoiceWords = if (n == 0) 0.0 else sumVoice / n
        maxScroll = max(0f, filtered.size * step - max(0f, width - leftAxisWidth - rightAxisWidth))
        if (scrollOffset > maxScroll) scrollOffset = maxScroll
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val oldMax = maxScroll
        maxScroll = max(0f, visiblePoints.size * step - max(0f, w - leftAxisWidth - rightAxisWidth))
        if (oldMax == 0f || abs(scrollOffset - oldMax) < 1f) scrollOffset = maxScroll
        if (scrollOffset > maxScroll) scrollOffset = maxScroll
    }

    private fun plotLeft() = leftAxisWidth
    private fun plotRight() = width - rightAxisWidth
    private fun plotTop() = topPadding
    private fun plotBottom() = height - bottomPadding

    private fun xOf(index: Int) = plotLeft() + index * step + step / 2f - scrollOffset

    private fun yOf(value: Long, maxValue: Long): Float {
        val top = plotTop()
        val bottom = plotBottom()
        val ratio = if (maxValue <= 0L) 0f else value.toFloat() / maxValue
        return bottom - ratio * (bottom - top)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val top = plotTop()
        val bottom = plotBottom()
        val left = plotLeft()
        val right = plotRight()
        if (right <= left || bottom <= top) return

        if (visiblePoints.isEmpty()) {
            canvas.drawText(
                if (allPoints.isEmpty()) "还没有统计数据，打几个字再来看看" else "当前阈值下没有可显示的数据",
                width / 2f, (top + bottom) / 2f, emptyPaint
            )
            return
        }

        canvas.save()
        canvas.clipRect(left, top - dp(2f), right, bottom)

        // 星期底色
        if (weekdayBand) {
            var i = 0
            while (i < visiblePoints.size) {
                val wd = weekdayOf[i]
                var j = i
                while (j + 1 < visiblePoints.size && weekdayOf[j + 1] == wd) j++
                val x0 = xOf(i) - step / 2f
                val x1 = xOf(j) + step / 2f
                if (x1 >= left && x0 <= right && wd in 0..6) {
                    bandPaint.color = weekdayColors[wd]
                    canvas.drawRect(max(x0, left), top, min(x1, right), bottom, bandPaint)
                }
                i = j + 1
            }
        }

        // 网格线
        for (g in 0..4) {
            val y = bottom - (bottom - top) * g / 4f
            canvas.drawLine(left, y, right, y, gridPaint)
        }

        // 平均线
        if (showAverage && visiblePoints.isNotEmpty()) {
            if (splitWords) {
                val yk = yOf(avgKeyboardWords.toLong(), maxWords)
                canvas.drawLine(left, yk, right, yk, keyboardAvgPaint)
                val yv = yOf(avgVoiceWords.toLong(), maxWords)
                canvas.drawLine(left, yv, right, yv, voiceAvgPaint)
            } else {
                val yw = yOf(avgWords.toLong(), maxWords)
                canvas.drawLine(left, yw, right, yw, wordAvgPaint)
            }
            val yk = yOf(avgKeys.toLong(), maxKeys)
            canvas.drawLine(left, yk, right, yk, keyAvgPaint)
        }

        // 折线：语音（灰）在下、键盘（绿）在上，便于比较
        if (splitWords) {
            drawSeries(canvas, voiceLinePaint, maxWords) { it.voiceWords }
            drawSeries(canvas, keyboardLinePaint, maxWords) { it.keyboardWords }
        } else {
            drawSeries(canvas, wordLinePaint, maxWords) { it.words }
        }
        drawSeries(canvas, keyLinePaint, maxKeys) { it.keys }

        canvas.restore()

        // 左右固定纵轴
        canvas.drawLine(left, top, left, bottom, axisPaint)
        canvas.drawLine(right, top, right, bottom, axisPaint)
        for (g in 0..4) {
            val y = bottom - (bottom - top) * g / 4f
            val wv = maxWords * g / 4
            val kv = maxKeys * g / 4
            textPaint.textAlign = Paint.Align.RIGHT
            textPaint.color = if (splitWords) textColor else wordColor
            canvas.drawText(compact(wv), left - dp(4f), y + dp(3f), textPaint)
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.color = keyColor
            canvas.drawText(compact(kv), right + dp(4f), y + dp(3f), textPaint)
        }

        // 平均线数值（贴在对应轴同一高度）
        if (showAverage) {
            if (splitWords) {
                textPaint.textAlign = Paint.Align.RIGHT
                val yk = yOf(avgKeyboardWords.toLong(), maxWords)
                canvas.drawText(
                    String.format("%.0f", avgKeyboardWords), left - dp(20f), yk - dp(2f), smallTextPaint
                )
                val yv = yOf(avgVoiceWords.toLong(), maxWords)
                canvas.drawText(
                    String.format("%.0f", avgVoiceWords), left - dp(38f), yv - dp(2f), smallTextPaint
                )
            } else {
                val yw = yOf(avgWords.toLong(), maxWords)
                canvas.drawText(
                    String.format("%.0f", avgWords), left - dp(20f), yw - dp(2f), smallTextPaint
                )
            }
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.color = keyColor
            val yk = yOf(avgKeys.toLong(), maxKeys)
            canvas.drawText(String.format("%.0f", avgKeys), right + dp(20f), yk - dp(2f), smallTextPaint)
        }

        // 横轴标注
        drawXLabels(canvas)

        // 左侧固定“当前日期”提示（滚动后仍能看到）
        val firstVisible = indexAt(left + 1f)
        if (firstVisible >= 0 && firstVisible < visiblePoints.size) {
            smallTextPaint.textAlign = Paint.Align.LEFT
            canvas.drawText(
                visiblePoints[firstVisible].dateLabel,
                left + dp(2f), height - dp(4f), smallTextPaint
            )
        }
    }

    private inline fun drawSeries(
        canvas: Canvas,
        paint: Paint,
        maxValue: Long,
        value: (Point) -> Long
    ) {
        val path = Path()
        var started = false
        for (i in visiblePoints.indices) {
            val x = xOf(i)
            if (x < plotLeft() - step * 2) continue
            if (x > plotRight() + step * 2) break
            val y = yOf(value(visiblePoints[i]), maxValue)
            if (!started) {
                path.moveTo(x, y)
                started = true
            } else {
                path.lineTo(x, y)
            }
        }
        if (started) canvas.drawPath(path, paint)
    }

    private fun drawXLabels(canvas: Canvas) {
        if (visiblePoints.isEmpty()) return
        var lastRight = -Float.MAX_VALUE
        var prevDate = ""
        for (i in visiblePoints.indices) {
            val p = visiblePoints[i]
            val isDayStart = p.dateLabel != prevDate
            prevDate = p.dateLabel
            val x = xOf(i)
            if (x < plotLeft() - dp(20f) || x > plotRight() + dp(20f)) continue
            val label = if (isDayStart) p.dateLabel else p.label
            if (!isDayStart && visiblePoints.size > 40) continue
            smallTextPaint.textAlign = Paint.Align.CENTER
            val w = smallTextPaint.measureText(label)
            if (x - w / 2 < lastRight + dp(6f)) continue
            smallTextPaint.color = if (isDayStart) context.themeColor(MaterialR.attr.colorOnSurface) else textColor
            canvas.drawText(label, x, height - dp(8f), smallTextPaint)
            lastRight = x + w / 2
        }
    }

    private fun indexAt(x: Float): Int {
        val idx = ((x + scrollOffset - plotLeft()) / step).toInt()
        return if (idx in visiblePoints.indices) idx else -1
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = event.x
                downX = event.x
                downY = event.y
                dragging = false
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - lastTouchX
                lastTouchX = event.x
                if (abs(event.x - downX) > dp(6f) || abs(event.y - downY) > dp(6f)) dragging = true
                if (dragging && maxScroll > 0f) {
                    scrollOffset = (scrollOffset - dx).coerceIn(0f, maxScroll)
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (!dragging) {
                    val idx = indexAt(event.x)
                    if (idx >= 0) performClick().let { onPointClick?.invoke(visiblePoints[idx]) }
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> return true
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun compact(v: Long): String = when {
        v >= 1_000_000 -> String.format("%.1fM", v / 1_000_000.0)
        v >= 10_000 -> String.format("%.1fk", v / 1000.0)
        else -> v.toString()
    }
}
