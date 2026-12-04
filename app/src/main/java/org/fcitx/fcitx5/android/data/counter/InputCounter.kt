/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 fcitx5-android-bibi-keyboard-scbh-counter Contributors
 */
package org.fcitx.fcitx5.android.data.counter

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import timber.log.Timber
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors

/** 上屏文本的来源 */
enum class CommitSource {
    /** 键盘（含虚拟键盘、物理键盘、候选词、快捷短语……） */
    KEYBOARD,

    /** 语音输入（言犀 / asrkb 等外部语音服务） */
    VOICE
}

/**
 * 输入统计。
 *
 * 统计口径与参考实现（Rime-input-counter / input_count.lua）保持一致：
 * - **上屏字数**：一次上屏文本里所有非 ASCII 字符（汉字、全角标点等）的个数；
 *   ASCII 字符不计入字数（参考实现用 UTF-8 续字节计数，效果相同）。
 * - **语音字数**：上屏字数里由 [CommitSource.VOICE] 贡献的部分，图表可以单独拆出来。
 * - **按键次数**：每按下一次键 +1（虚拟键盘与物理键盘都算，修饰键也算），
 *   退格不会回退已计的按键数，与参考实现的「按了就算」一致。
 * - **分钟级数据**：`yyyyMMddHHmm` 维度累计字数与按键数，用于「按分钟聚合」图表。
 * - **按键明细**：每分钟内按下的键序列（对应参考实现的 `keylog/YYYYMMDD.txt`）。
 *
 * 所有写操作先在内存里聚合，每 [FLUSH_INTERVAL_MS] 毫秒批量落库，
 * 避免逐字写库影响打字流畅度。
 */
object InputCounter {

    private const val TAG = "InputCounter"
    private const val FLUSH_INTERVAL_MS = 5_000L
    private const val KEYLOG_MAX_PER_MINUTE = 4_096
    private const val MINUTE_ROW_LIMIT = 300_000

    private val DAY_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd")
    private val MINUTE_FORMAT = DateTimeFormatter.ofPattern("yyyyMMddHHmm")
    private val START_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    private const val WRITER_THREAD = "input-counter-writer"

    private val lock = Any()

    /** 所有数据库写入都排到这一个后台线程，打字时永远不会卡在主线程 */
    private val writer = Executors.newSingleThreadExecutor { r ->
        Thread(r, WRITER_THREAD).apply { isDaemon = true }
    }

    private var db: CounterDb? = null
    private var handler: Handler? = null

    /** day/minute -> [字数, 按键, 其中语音字数] */
    private val pendingDays = HashMap<String, LongArray>()
    private val pendingMinutes = HashMap<String, LongArray>()
    private val pendingKeyLog = HashMap<String, StringBuilder>()
    private var pendingWords = 0L
    private var pendingKeys = 0L
    private var pendingVoiceWords = 0L
    private var lastFlush = 0L

    // 每次按键都格式化时间太浪费，按分钟缓存一下（打字时这是最热的一条路径）
    private var cachedMinuteStamp = -1L
    private var cachedDay = ""
    private var cachedMinute = ""

    /** 供 UI 侧判断是否已经初始化（IME 与主界面同进程，Application 启动即初始化） */
    val isReady: Boolean
        get() = db != null

    fun init(context: Context) {
        if (db != null) return
        synchronized(lock) {
            if (db != null) return
            val helper = CounterDb(context.applicationContext)
            db = helper
            val startIso = LocalDateTime.now().format(START_FORMAT)
            Thread {
                runCatching { helper.putMetaIfAbsent(CounterDb.META_START_ISO, startIso) }
            }.apply { isDaemon = true }.start()
            lastFlush = SystemClock.elapsedRealtime()
            val h = Handler(Looper.getMainLooper())
            handler = h
            h.postDelayed(flushTask, FLUSH_INTERVAL_MS)
        }
    }

    private val flushTask = object : Runnable {
        override fun run() {
            try {
                flush()
            } catch (e: Exception) {
                Timber.w(e, "flush input counter failed")
            }
            handler?.postDelayed(this, FLUSH_INTERVAL_MS)
        }
    }

    /* ===================== 采集入口 ===================== */

    /**
     * 一次文本上屏。由 [org.fcitx.fcitx5.android.input.FcitxInputMethodService.commitText] 调用。
     */
    fun onCommit(text: CharSequence?, source: CommitSource = CommitSource.KEYBOARD) {
        if (text.isNullOrEmpty()) return
        val words = countWords(text)
        if (words <= 0) return
        val voice = source == CommitSource.VOICE
        synchronized(lock) {
            refreshStamp()
            addPending(pendingDays, cachedDay, words, 0, if (voice) words else 0)
            addPending(pendingMinutes, cachedMinute, words, 0, if (voice) words else 0)
            pendingWords += words
            if (voice) pendingVoiceWords += words
        }
        maybeFlush()
    }

    /**
     * 一次按键。由键盘（虚拟键盘的按键监听、物理键盘的 KeyEvent）在**按键源头**调用，
     * 这样即使按键被输入法引擎消费（拼音字母），也能记录到。
     *
     * @param sym X11 keysym 或字符编码（用于功能键命名）
     * @param unicode 该键对应的字符，0 表示无字符
     * @param up 是否为抬起事件（抬起不计数）
     */
    fun onKey(sym: Int, unicode: Int, up: Boolean) {
        if (up) return
        val ch = KeyName.of(sym, unicode)
        synchronized(lock) {
            refreshStamp()
            addPending(pendingDays, cachedDay, 0, 1, 0)
            addPending(pendingMinutes, cachedMinute, 0, 1, 0)
            pendingKeys += 1
            if (ch.isNotEmpty()) {
                val sb = pendingKeyLog.getOrPut(cachedMinute) { StringBuilder() }
                if (sb.length < KEYLOG_MAX_PER_MINUTE) sb.append(ch)
            }
        }
        maybeFlush()
    }

    private fun refreshStamp() {
        val minuteStamp = System.currentTimeMillis() / 60_000L
        if (minuteStamp != cachedMinuteStamp) {
            val now = LocalDateTime.now()
            cachedDay = now.format(DAY_FORMAT)
            cachedMinute = now.format(MINUTE_FORMAT)
            cachedMinuteStamp = minuteStamp
        }
    }

    private fun addPending(
        target: HashMap<String, LongArray>,
        key: String,
        words: Int,
        keys: Int,
        voiceWords: Int
    ) {
        val d = target.getOrPut(key) { LongArray(3) }
        d[0] += words.toLong()
        d[1] += keys.toLong()
        d[2] += voiceWords.toLong()
    }

    private fun maybeFlush() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastFlush >= FLUSH_INTERVAL_MS) flush()
    }

    /* ===================== 落库 ===================== */

    private class Batch(
        val days: Map<String, LongArray>,
        val minutes: Map<String, LongArray>,
        val keyLog: Map<String, String>,
        val words: Long,
        val keys: Long,
        val voiceWords: Long
    )

    /** 取走内存里的增量；返回 null 表示没有待写数据 */
    private fun drain(): Batch? {
        synchronized(lock) {
            lastFlush = SystemClock.elapsedRealtime()
            if (pendingDays.isEmpty() && pendingMinutes.isEmpty() &&
                pendingKeyLog.isEmpty() && pendingWords == 0L && pendingKeys == 0L &&
                pendingVoiceWords == 0L
            ) return null
            val batch = Batch(
                HashMap(pendingDays),
                HashMap(pendingMinutes),
                pendingKeyLog.mapValues { it.value.toString() },
                pendingWords,
                pendingKeys,
                pendingVoiceWords
            )
            clearPendingLocked()
            return batch
        }
    }

    private fun writeBatch(batch: Batch) {
        val helper = db ?: return
        try {
            helper.applyDelta(
                batch.days, batch.minutes, batch.keyLog, batch.words, batch.keys, batch.voiceWords
            )
        } catch (e: Exception) {
            Timber.w(e, "write input counter failed, data is dropped")
        }
    }

    private fun <T> onWriter(block: () -> T): T {
        if (Thread.currentThread().name == WRITER_THREAD) return block()
        return writer.submit(block).get()
    }

    /** 异步落库：主线程只负责把增量取走，写库交给后台线程 */
    fun flush() {
        val batch = drain() ?: return
        writer.execute { writeBatch(batch) }
    }

    /** 同步落库：读取快照 / 导入前使用，确保数据已经写完 */
    private fun flushBlocking() {
        val batch = drain() ?: return
        onWriter { writeBatch(batch) }
    }

    private fun clearPendingLocked() {
        pendingDays.clear()
        pendingMinutes.clear()
        pendingKeyLog.clear()
        pendingWords = 0
        pendingKeys = 0
        pendingVoiceWords = 0
    }

    /* ===================== 读取 ===================== */

    fun snapshot(): CounterSnapshot {
        val helper = db ?: return CounterSnapshot.EMPTY
        // 先把内存里的增量落库，保证读取到的是最新数据
        flushBlocking()
        val totals = try {
            helper.readTotals()
        } catch (e: Exception) {
            Timber.w(e, "read totals failed")
            longArrayOf(0, 0, 0)
        }
        val days = try {
            helper.readDays()
        } catch (e: Exception) {
            Timber.w(e, "read day stats failed")
            emptyList()
        }
        val minutes = try {
            helper.readMinutes(MINUTE_ROW_LIMIT)
        } catch (e: Exception) {
            Timber.w(e, "read minute stats failed")
            emptyList()
        }
        return CounterSnapshot(
            startIso = try {
                helper.getMeta(CounterDb.META_START_ISO) ?: ""
            } catch (e: Exception) {
                ""
            },
            totalWords = totals[0],
            totalKeys = totals[1],
            days = days,
            minutes = minutes,
            totalVoiceWords = totals.getOrElse(2) { 0 }
        )
    }

    fun keyLog(minute: String): String? = try {
        db?.readKeyLog(minute)
    } catch (e: Exception) {
        null
    }

    fun keyLogRange(fromMinute: String, toMinute: String): List<Pair<String, String>> = try {
        db?.readKeyLogRange(fromMinute, toMinute) ?: emptyList()
    } catch (e: Exception) {
        emptyList()
    }

    fun allKeyLog(): List<Pair<String, String>> = try {
        db?.readAllKeyLog() ?: emptyList()
    } catch (e: Exception) {
        emptyList()
    }

    fun keyLogMinuteCount(): Long = try {
        db?.countKeyLogMinutes() ?: 0L
    } catch (e: Exception) {
        0L
    }

    fun clearAll() {
        // 丢掉还没落库的增量，再清库
        drain()
        val helper = db ?: return
        val startIso = LocalDateTime.now().format(START_FORMAT)
        try {
            onWriter {
                helper.resetTotals()
                helper.putMetaIfAbsent(CounterDb.META_START_ISO, startIso)
            }
        } catch (e: Exception) {
            Timber.w(e, "clear input counter failed")
        }
    }

    /**
     * 用导入的数据整体替换现有统计。
     *
     * 先把内存增量落库再丢弃（否则导入完成后旧增量会把数据又写回去），
     * 然后在一个事务里替换整库。
     */
    fun restore(backup: CounterBackup) {
        val helper = db ?: throw IllegalStateException("counter not initialized")
        // 还没落库的增量直接丢掉：马上要整库替换，写进去也会被覆盖
        drain()
        onWriter {
            helper.replaceAll(
                startIso = backup.startIso.ifEmpty { LocalDateTime.now().format(START_FORMAT) },
                totalWords = backup.totalWords,
                totalKeys = backup.totalKeys,
                totalVoiceWords = backup.totalVoiceWords,
                days = backup.days,
                minutes = backup.minutes,
                keyLogs = backup.keyLogs
            )
        }
    }

    /* ===================== 统计工具 ===================== */

    /**
     * 统计上屏文本里的「字数」：非 ASCII 字符个数（汉字、全角标点…），
     * 与参考实现的 UTF-8 续字节计数效果一致。
     */
    fun countWords(text: CharSequence): Int {
        var count = 0
        var i = 0
        val len = text.length
        while (i < len) {
            val cp = Character.codePointAt(text, i)
            if (cp > 0x7F && !Character.isWhitespace(cp) && !Character.isSpaceChar(cp)) {
                count++
            }
            i += Character.charCount(cp)
        }
        return count
    }

    fun formatCount(n: Long): String = when {
        n < 1000 -> n.toString()
        n < 10000 -> String.format("%.2f千", n / 1000.0)
        else -> String.format("%.2f万", n / 10000.0)
    }

    /** 键盘内快捷提示的文案，格式对齐参考实现的候选词 `ii` 弹窗 */
    fun quickSummary(): String {
        val helper = db ?: return "输入统计尚未初始化"
        flushBlocking()
        val totals = runCatching { helper.readTotals() }.getOrDefault(longArrayOf(0, 0, 0))
        val todayKey = LocalDateTime.now().format(DAY_FORMAT)
        val today = runCatching { helper.readDay(todayKey) }.getOrNull()
        val from = runCatching { helper.getMeta(CounterDb.META_START_ISO) }
            .getOrNull().orEmpty().take(10)
        val todayVoice = today?.voiceWords ?: 0
        val todayText = "今日：${formatCount(today?.words ?: 0)}字/${formatCount(today?.keys ?: 0)}键" +
                " | 总计：${formatCount(totals[0])}字/${formatCount(totals[1])}键" +
                if (todayVoice > 0) "（今日语音 ${formatCount(todayVoice)} 字）" else ""
        return if (from.isEmpty()) todayText else "$todayText（$from 至今）"
    }
}
