/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 fcitx5-android-bibi-keyboard-scbh-counter Contributors
 */
package org.fcitx.fcitx5.android.ui.main.counter

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.core.content.FileProvider
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.counter.CounterDay
import org.fcitx.fcitx5.android.data.counter.CounterExporter
import org.fcitx.fcitx5.android.data.counter.CounterImporter
import org.fcitx.fcitx5.android.data.counter.CounterSnapshot
import org.fcitx.fcitx5.android.data.counter.InputCounter
import org.fcitx.fcitx5.android.databinding.FragmentCounterBinding
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.max

/**
 * 输入统计页面。
 *
 * 功能对齐参考仓库 Rime-input-counter：
 * - 卡片：今日字数/按键、记录天数、累计、日均、单日最高、分钟级记录数
 * - 图表：按天聚合 / 按分钟聚合两档，组距可任意输入（天 1–365，分钟 1–1440）
 * - 阈值过滤（按所选指标隐藏数值 ≤ 阈值的数据点，-1 表示不隐藏）
 * - 平均线、星期底色、峰值（字数 / 按键各自的最高值及时间）
 * - 点击数据点 → 该时间段内按下的所有键（对应 keylog）
 * - 每日明细表
 * - 导出与参考实现完全兼容的数据包（zip：input_count.txt / input_count_raw.txt / keylog/）
 */
class CounterFragment : Fragment(R.layout.fragment_counter) {

    private var _binding: FragmentCounterBinding? = null
    private val binding get() = _binding!!

    private enum class Mode { DAY, MINUTE }

    private val minuteFormat = DateTimeFormatter.ofPattern("yyyyMMddHHmm")
    private val minuteLabelFormat = DateTimeFormatter.ofPattern("HH:mm")
    private val dayKeyFormat = DateTimeFormatter.ofPattern("yyyyMMdd")
    private val dayLabelFormat = DateTimeFormatter.ofPattern("MM-dd")

    private var snapshot: CounterSnapshot = CounterSnapshot.EMPTY
    private var mode = Mode.DAY
    private var metric = CounterChartView.Metric.WORDS
    private var threshold = 0
    private var groupSize = 1
    private var points: List<CounterChartView.Point> = emptyList()
    private var loading = false
    private var renderJob: Job? = null
    private var splitWords = false

    private lateinit var importLauncher: ActivityResultLauncher<String>

    private val prefs by lazy {
        requireContext().getSharedPreferences("counter_ui", Context.MODE_PRIVATE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        importLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) startImport(uri)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentCounterBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        mode = if (prefs.getString(KEY_MODE, "day") == "minute") Mode.MINUTE else Mode.DAY
        metric = if (prefs.getString(KEY_METRIC, "words") == "keys") {
            CounterChartView.Metric.KEYS
        } else CounterChartView.Metric.WORDS
        threshold = prefs.getInt(KEY_THRESHOLD, 0)
        groupSize = prefs.getInt(KEY_GROUP + mode.name, 1)

        binding.rbModeDay.isChecked = mode == Mode.DAY
        binding.rbModeMinute.isChecked = mode == Mode.MINUTE
        binding.etThreshold.setText(threshold.toString())
        binding.etGroup.setText(groupSize.toString())
        binding.btnMetric.setText(
            if (metric == CounterChartView.Metric.WORDS) R.string.counter_metric_words
            else R.string.counter_metric_keys
        )
        binding.cbAverage.isChecked = prefs.getBoolean(KEY_AVERAGE, true)
        binding.cbWeekday.isChecked = prefs.getBoolean(KEY_WEEKDAY, false)
        splitWords = prefs.getBoolean(KEY_SPLIT, false)

        binding.rgMode.setOnCheckedChangeListener { _, id ->
            mode = if (id == R.id.rb_mode_minute) Mode.MINUTE else Mode.DAY
            prefs.edit().putString(KEY_MODE, if (mode == Mode.DAY) "day" else "minute").apply()
            groupSize = prefs.getInt(KEY_GROUP + mode.name, 1)
            binding.etGroup.setText(groupSize.toString())
            updateUnit()
            renderChart()
        }
        binding.btnMetric.setOnClickListener {
            metric = if (metric == CounterChartView.Metric.WORDS) {
                CounterChartView.Metric.KEYS
            } else CounterChartView.Metric.WORDS
            binding.btnMetric.setText(
                if (metric == CounterChartView.Metric.WORDS) R.string.counter_metric_words
                else R.string.counter_metric_keys
            )
            prefs.edit()
                .putString(KEY_METRIC, if (metric == CounterChartView.Metric.WORDS) "words" else "keys")
                .apply()
            updateSplitUi()
            renderChart()
        }
        binding.etGroup.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) applyGroupSize()
        }
        binding.etGroup.setOnEditorActionListener { _, _, _ ->
            applyGroupSize(); true
        }
        binding.etThreshold.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) applyThreshold()
        }
        binding.etThreshold.setOnEditorActionListener { _, _, _ ->
            applyThreshold(); true
        }
        binding.cbAverage.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(KEY_AVERAGE, checked).apply()
            renderChart()
        }
        binding.cbWeekday.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(KEY_WEEKDAY, checked).apply()
            renderChart()
        }
        binding.btnRefresh.setOnClickListener { reload() }
        binding.btnClear.setOnClickListener { confirmClear() }
        binding.btnExport.setOnClickListener { export() }
        binding.btnImport.setOnClickListener {
            importLauncher.launch("*/*")
        }
        binding.btnSplit.setOnClickListener {
            splitWords = !splitWords
            prefs.edit().putBoolean(KEY_SPLIT, splitWords).apply()
            updateSplitUi()
            renderChart()
        }

        binding.chart.onPointClick = { point -> showKeyDetail(point) }

        updateUnit()
        updateSplitUi()
        reload()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private fun updateSplitUi() {
        val wordsMode = metric == CounterChartView.Metric.WORDS
        binding.btnSplit.isEnabled = wordsMode
        binding.btnSplit.setText(
            if (splitWords) R.string.counter_split_on else R.string.counter_split_off
        )
        binding.layoutLegend.visibility =
            if (splitWords && wordsMode) View.VISIBLE else View.GONE
    }

    private fun updateUnit() {
        binding.tvGroupUnit.setText(
            if (mode == Mode.DAY) R.string.counter_unit_day else R.string.counter_unit_minute
        )
    }

    private fun applyGroupSize() {
        val maxGroup = if (mode == Mode.DAY) 365 else 1440
        val v = binding.etGroup.text.toString().toIntOrNull() ?: groupSize
        groupSize = v.coerceIn(1, maxGroup)
        binding.etGroup.setText(groupSize.toString())
        prefs.edit().putInt(KEY_GROUP + mode.name, groupSize).apply()
        renderChart()
    }

    private fun applyThreshold() {
        val v = binding.etThreshold.text.toString().toIntOrNull() ?: threshold
        threshold = max(-1, v)
        binding.etThreshold.setText(threshold.toString())
        prefs.edit().putInt(KEY_THRESHOLD, threshold).apply()
        renderChart()
    }

    private fun reload() {
        if (loading) return
        loading = true
        lifecycleScope.launch {
            val data = withContext(Dispatchers.IO) { InputCounter.snapshot() }
            snapshot = data
            loading = false
            if (_binding == null) return@launch
            bindCards(data)
            renderChart()
            bindDayTable(data.days)
        }
    }

    private fun bindCards(data: CounterSnapshot) {
        val today = data.today
        binding.tvSubtitle.text = if (data.startIso.isEmpty()) {
            getString(R.string.counter_empty_summary)
        } else {
            getString(R.string.counter_summary, data.startIso)
        }
        binding.tvTodayWords.text = InputCounter.formatCount(today?.words ?: 0)
        binding.tvTodayKeys.text = InputCounter.formatCount(today?.keys ?: 0)
        binding.tvRecordDays.text = data.recordedDays.toString()
        binding.tvTotalWords.text = InputCounter.formatCount(data.totalWords)
        binding.tvTotalKeys.text = InputCounter.formatCount(data.totalKeys)
        binding.tvMinutes.text = InputCounter.formatCount(data.activeMinutes.toLong())
        binding.tvAvgWords.text = String.format("%.0f", data.avgWordsPerDay)
        binding.tvAvgKeys.text = String.format("%.0f", data.avgKeysPerDay)
        binding.tvMax.text = InputCounter.formatCount(data.maxDayWords?.words ?: 0)
    }

    /* ===================== 聚合 ===================== */

    private fun renderChart() {
        // 分钟级数据可能有几十万个点，聚合放到后台线程做，避免卡界面
        renderJob?.cancel()
        renderJob = viewLifecycleOwner.lifecycleScope.launch {
            val computed = withContext(Dispatchers.Default) {
                if (mode == Mode.DAY) buildDayPoints() else buildMinutePoints()
            }
            if (_binding == null) return@launch
            points = computed
            applyChart()
        }
    }

    private fun applyChart() {
        binding.chart.configure(
            metric = metric,
            threshold = threshold,
            showAverage = binding.cbAverage.isChecked,
            weekdayBand = binding.cbWeekday.isChecked,
            splitWords = splitWords
        )
        binding.chart.submit(points)

        val maxWords = points.maxByOrNull { it.words }
        val maxKeys = points.maxByOrNull { it.keys }
        binding.tvPeak.text = if (points.isEmpty()) {
            getString(R.string.counter_empty_summary)
        } else {
            getString(
                R.string.counter_peak_format,
                InputCounter.formatCount(maxWords?.words ?: 0),
                peakLabel(maxWords),
                InputCounter.formatCount(maxKeys?.keys ?: 0),
                peakLabel(maxKeys)
            )
        }
        val hidden = binding.chart.hiddenPointCount
        binding.tvHidden.text = if (hidden > 0) {
            getString(R.string.counter_hidden_format, hidden)
        } else {
            getString(R.string.counter_hidden_none, points.size)
        }
        binding.chart.invalidate()
    }

    private fun peakLabel(point: CounterChartView.Point?): String {
        point ?: return "-"
        return if (mode == Mode.DAY) point.dateLabel else "${point.dateLabel} ${point.label}"
    }

    private fun buildDayPoints(): List<CounterChartView.Point> {
        val days = snapshot.days
        if (days.isEmpty()) return emptyList()
        val g = groupSize.toLong()
        val firstEpoch = LocalDate.parse(days.first().day, dayKeyFormat).toEpochDay()
        val lastEpoch = LocalDate.parse(days.last().day, dayKeyFormat).toEpochDay()
        val baseEpoch = Math.floorDiv(firstEpoch, g) * g
        val bucketCount = Math.floorDiv(lastEpoch - baseEpoch, g).toInt() + 1
        val words = LongArray(bucketCount)
        val keys = LongArray(bucketCount)
        val voice = LongArray(bucketCount)
        days.forEach { d ->
            val epoch = LocalDate.parse(d.day, dayKeyFormat).toEpochDay()
            val idx = Math.floorDiv(epoch - baseEpoch, g).toInt()
            if (idx in 0 until bucketCount) {
                words[idx] += d.words
                keys[idx] += d.keys
                voice[idx] += d.voiceWords
            }
        }
        return (0 until bucketCount).map { i ->
            val date = LocalDate.ofEpochDay(baseEpoch + i * g)
            CounterChartView.Point(
                tag = date.format(dayKeyFormat),
                label = date.format(dayLabelFormat),
                dateLabel = date.toString(),
                words = words[i],
                keys = keys[i],
                voiceWords = voice[i]
            )
        }
    }

    private fun buildMinutePoints(): List<CounterChartView.Point> {
        val minutes = snapshot.minutes
        if (minutes.isEmpty()) return emptyList()
        val g = groupSize.toLong()
        val firstMinute = runCatching { LocalDateTime.parse(minutes.first().minute, minuteFormat) }
            .getOrNull() ?: return emptyList()
        val lastMinute = runCatching { LocalDateTime.parse(minutes.last().minute, minuteFormat) }
            .getOrNull() ?: return emptyList()

        // 与参考实现一致：分组按本地自然日对齐（每天 0:00 必定是一个分组起点）
        val startDay = firstMinute.toLocalDate()
        val start = startDay.atStartOfDay()
            .plusMinutes(Math.floorDiv(firstMinute.hour * 60L + firstMinute.minute, g) * g)

        val map = HashMap<String, LongArray>(minutes.size * 2)
        minutes.forEach { m ->
            map[m.minute] = longArrayOf(m.words, m.keys, m.voiceWords)
        }

        val points = ArrayList<CounterChartView.Point>()
        var cursor = start
        var guard = 0
        while (!cursor.isAfter(lastMinute) && guard++ < MAX_MINUTE_POINTS) {
            var w = 0L
            var k = 0L
            var v = 0L
            var i = 0L
            while (i < g) {
                val key = cursor.plusMinutes(i).format(minuteFormat)
                map[key]?.let {
                    w += it[0]
                    k += it[1]
                    if (it.size > 2) v += it[2]
                }
                i++
            }
            points.add(
                CounterChartView.Point(
                    tag = cursor.format(minuteFormat),
                    label = cursor.format(minuteLabelFormat),
                    dateLabel = cursor.toLocalDate().toString(),
                    words = w,
                    keys = k,
                    voiceWords = v
                )
            )
            cursor = cursor.plusMinutes(g)
        }
        return points
    }

    /* ===================== 每日明细 ===================== */

    private fun bindDayTable(days: List<CounterDay>) {
        val container = binding.layoutDays
        container.removeAllViews()
        if (days.isEmpty()) return
        val weekdays = resources.getStringArray(R.array.counter_weekdays)
        days.asReversed().take(MAX_TABLE_ROWS).forEach { d ->
            val row = LayoutInflater.from(requireContext())
                .inflate(R.layout.item_counter_day, container, false)
            val date = runCatching { LocalDate.parse(d.day, dayKeyFormat) }.getOrNull()
            val week = date?.let { weekdays[it.dayOfWeek.value % 7] } ?: ""
            row.findViewById<TextView>(R.id.tv_day).text =
                if (date != null) "${date} $week" else d.day
            row.findViewById<TextView>(R.id.tv_words).text = InputCounter.formatCount(d.words)
            row.findViewById<TextView>(R.id.tv_keys).text = InputCounter.formatCount(d.keys)
            container.addView(row)
        }
    }

    /* ===================== 按键明细 ===================== */

    private fun showKeyDetail(point: CounterChartView.Point) {
        val g = groupSize.toLong()
        val range: Pair<String, String> = if (mode == Mode.DAY) {
            val start = LocalDate.parse(point.tag, dayKeyFormat)
            val end = start.plusDays(g - 1)
            start.format(dayKeyFormat).plus("0000") to end.format(dayKeyFormat).plus("2359")
        } else {
            val start = LocalDateTime.parse(point.tag, minuteFormat)
            val end = start.plusMinutes(g - 1)
            start.format(minuteFormat) to end.format(minuteFormat)
        }
        val title = if (mode == Mode.DAY) {
            if (g == 1L) point.dateLabel else "${
                LocalDate.parse(point.tag, dayKeyFormat)
            } ~ ${LocalDate.parse(point.tag, dayKeyFormat).plusDays(g - 1)}"
        } else {
            "${point.dateLabel} ${point.label}"
        }
        lifecycleScope.launch {
            val rows = withContext(Dispatchers.IO) { InputCounter.keyLogRange(range.first, range.second) }
            if (_binding == null) return@launch
            val text = if (rows.isEmpty()) {
                getString(R.string.counter_key_detail_empty)
            } else {
                val sb = StringBuilder()
                for ((minute, keys) in rows) {
                    sb.append(minute.substring(8, 10)).append(':')
                        .append(minute.substring(10, 12)).append("  ").append(keys).append('\n')
                    if (sb.length > MAX_KEY_DETAIL_CHARS) {
                        sb.append("\n…（内容过长，仅显示前 ${MAX_KEY_DETAIL_CHARS} 个字符）")
                        break
                    }
                }
                sb.toString()
            }
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(getString(R.string.counter_key_detail_title, title))
                .setMessage(text)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
    }

    /* ===================== 清空 / 导出 ===================== */

    private fun confirmClear() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.counter_clear_title)
            .setMessage(R.string.counter_clear_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.counter_clear) { _, _ ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { InputCounter.clearAll() }
                    Toast.makeText(requireContext(), R.string.counter_clear_done, Toast.LENGTH_SHORT)
                        .show()
                    reload()
                }
            }
            .show()
    }

    private fun startImport(uri: Uri) {
        val ctx = requireContext()
        val scope = viewLifecycleOwner.lifecycleScope
        scope.launch {
            val parsed = withContext(Dispatchers.IO) {
                runCatching {
                    ctx.contentResolver.openInputStream(uri)?.use { CounterImporter.read(it) }
                        ?: error("cannot open input stream")
                }
            }
            if (_binding == null) return@launch
            parsed.onFailure { e ->
                Toast.makeText(
                    ctx,
                    getString(R.string.counter_import_failed, e.localizedMessage ?: ""),
                    Toast.LENGTH_LONG
                ).show()
            }
            val backup = parsed.getOrNull() ?: return@launch
            MaterialAlertDialogBuilder(ctx)
                .setTitle(R.string.counter_import_title)
                .setMessage(
                    getString(
                        R.string.counter_import_message,
                        backup.dayCount,
                        backup.minuteCount
                    )
                )
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.counter_import) { _, _ ->
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching { InputCounter.restore(backup) }
                        }
                        if (_binding == null) return@launch
                        result.onSuccess {
                            Toast.makeText(ctx, R.string.counter_import_done, Toast.LENGTH_SHORT)
                                .show()
                            reload()
                        }.onFailure { e ->
                            Toast.makeText(
                                ctx,
                                getString(
                                    R.string.counter_import_failed,
                                    e.localizedMessage ?: ""
                                ),
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
                .show()
        }
    }

    private fun export() {
        lifecycleScope.launch {
            val file = withContext(Dispatchers.IO) {
                runCatching { CounterExporter.exportZip(requireContext()) }.getOrNull()
            }
            if (file == null) {
                Toast.makeText(requireContext(), R.string.counter_export_failed, Toast.LENGTH_SHORT)
                    .show()
                return@launch
            }
            val uri = FileProvider.getUriForFile(
                requireContext(),
                "${requireContext().packageName}.counter.fileprovider",
                file
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, getString(R.string.counter_share_chooser)))
        }
    }

    companion object {
        private const val KEY_MODE = "mode"
        private const val KEY_METRIC = "metric"
        private const val KEY_THRESHOLD = "threshold"
        private const val KEY_GROUP = "group_"
        private const val KEY_AVERAGE = "average"
        private const val KEY_WEEKDAY = "weekday"
        private const val KEY_SPLIT = "split_words"

        private const val MAX_TABLE_ROWS = 400
        private const val MAX_MINUTE_POINTS = 200_000
        private const val MAX_KEY_DETAIL_CHARS = 8_000
    }
}
