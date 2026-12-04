/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 fcitx5-android-bibi-keyboard-scbh-counter Contributors
 */
package org.fcitx.fcitx5.android.data.counter

import java.io.InputStream
import java.io.InputStreamReader
import java.util.zip.ZipInputStream

/**
 * 一份可导入的统计数据。
 */
data class CounterBackup(
    val startIso: String,
    val totalWords: Long,
    val totalKeys: Long,
    val totalVoiceWords: Long,
    val days: List<CounterDay>,
    val minutes: List<CounterMinute>,
    val keyLogs: List<Pair<String, String>>
) {
    val dayCount: Int get() = days.size
    val minuteCount: Int get() = minutes.size
}

/**
 * 统计数据的导入器。
 *
 * 既能读 [CounterExporter] 导出的数据包，也能读参考实现 Rime-input-counter
 * 的 `input_count.txt` / `input_count_raw.txt` / `keylog/` 目录（打成 zip 即可）。
 * 语音字数是本分支的扩展，放在可选的 `input_voice.txt`：
 *
 * ```
 * day=YYYYMMDD voice_words=N
 * e=YYYYMMDDHHMM voice_words=N
 * ```
 */
object CounterImporter {

    class InvalidBackupException(message: String) : Exception(message)

    fun read(input: InputStream): CounterBackup {
        var summary: String? = null
        var raw: String? = null
        var voice: String? = null
        val keyLogs = HashMap<String, String>()

        ZipInputStream(input.buffered()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val name = entry.name.trimStart('/')
                if (!entry.isDirectory) {
                    val text = zip.readEntryText()
                    when {
                        name.endsWith("input_count_raw.txt") -> raw = text
                        name.endsWith("input_voice.txt") -> voice = text
                        name.endsWith("input_count.txt") -> summary = text
                        name.contains("keylog/") && name.endsWith(".txt") -> {
                            val file = name.substringAfterLast('/')
                            val day = file.removeSuffix(".txt")
                            if (day.length == 8 && day.all { it.isDigit() }) {
                                keyLogs[day] = text
                            }
                        }
                    }
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }

        val summaryText = summary
            ?: throw InvalidBackupException("不是有效的统计备份：缺少 input_count.txt")

        var startIso = ""
        var totalWords = -1L
        var totalKeys = -1L
        val dayWords = LinkedHashMap<String, Long>()
        val dayKeys = HashMap<String, Long>()

        for (line in summaryText.lineSequence()) {
            val l = line.trim().removePrefix("\uFEFF")
            if (l.isEmpty() || l.startsWith("#")) continue
            // start_iso 的值本身带空格（yyyy-MM-dd HH:mm:ss），不能按空格切
            if (l.startsWith("start_iso=")) {
                val v = l.substringAfter('=').trim()
                // 导出侧在没有起始时间时会写 "-"
                startIso = if (v == "-") "" else v
                continue
            }
            val fields = l.split(' ').filter { it.isNotEmpty() }
            if (fields.isEmpty()) continue
            val map = fields.mapNotNull { f ->
                val i = f.indexOf('=')
                if (i <= 0) null else f.substring(0, i) to f.substring(i + 1)
            }.toMap()
            map["day"]?.let { day ->
                if (day.length == 8) {
                    dayWords[day] = map["day_words"]?.toLongOrNull() ?: 0L
                    dayKeys[day] = map["day_keys"]?.toLongOrNull() ?: 0L
                }
            }
            if (map.containsKey("total_words")) {
                // total_words / total_keys 是同一行的两个字段
                totalWords = map["total_words"]?.toLongOrNull() ?: 0L
                totalKeys = map["total_keys"]?.toLongOrNull() ?: 0L
            }
        }

        val minuteWords = LinkedHashMap<String, Long>()
        val minuteKeys = HashMap<String, Long>()
        raw?.let { text ->
            for (line in text.lineSequence()) {
                val l = line.trim()
                if (l.isEmpty() || l.startsWith("#")) continue
                val map = l.split(' ').filter { it.isNotEmpty() }.mapNotNull { f ->
                    val i = f.indexOf('=')
                    if (i <= 0) null else f.substring(0, i) to f.substring(i + 1)
                }.toMap()
                val e = map["e"] ?: continue
                if (e.length != 12) continue
                minuteWords[e] = map["w"]?.toLongOrNull() ?: 0L
                minuteKeys[e] = map["k"]?.toLongOrNull() ?: 0L
            }
        }

        val dayVoice = HashMap<String, Long>()
        val minuteVoice = HashMap<String, Long>()
        voice?.let { text ->
            for (line in text.lineSequence()) {
                val l = line.trim()
                if (l.isEmpty() || l.startsWith("#")) continue
                val map = l.split(' ').filter { it.isNotEmpty() }.mapNotNull { f ->
                    val i = f.indexOf('=')
                    if (i <= 0) null else f.substring(0, i) to f.substring(i + 1)
                }.toMap()
                val v = map["voice_words"]?.toLongOrNull() ?: 0L
                map["day"]?.let { if (it.length == 8) dayVoice[it] = v }
                map["e"]?.let { if (it.length == 12) minuteVoice[it] = v }
            }
        }

        val days = dayWords.entries.sortedBy { it.key }.map { (day, w) ->
            CounterDay(day, w, dayKeys[day] ?: 0L, (dayVoice[day] ?: 0L).coerceAtMost(w))
        }
        val minutes = minuteWords.entries.sortedBy { it.key }.map { (minute, w) ->
            CounterMinute(minute, w, minuteKeys[minute] ?: 0L, (minuteVoice[minute] ?: 0L).coerceAtMost(w))
        }

        if (days.isEmpty() && minutes.isEmpty()) {
            throw InvalidBackupException("不是有效的统计备份：没有任何数据行")
        }

        val resolvedWords = if (totalWords >= 0) totalWords else days.sumOf { it.words }
        val resolvedKeys = if (totalKeys >= 0) totalKeys else days.sumOf { it.keys }
        val resolvedVoice =
            if (dayVoice.isNotEmpty()) dayVoice.values.sum() else days.sumOf { it.voiceWords }

        // 逐行解析 keylog（HHMM + 按键序列）
        val keyLogOut = ArrayList<Pair<String, String>>()
        keyLogs.toSortedMap().forEach { (day, text) ->
            for (line in text.lineSequence()) {
                val l = line.trimEnd('\r')
                if (l.length <= 4) continue
                val hhmm = l.substring(0, 4)
                if (!hhmm.all { it.isDigit() }) continue
                val keys = l.substring(4)
                if (keys.isEmpty()) continue
                keyLogOut.add((day + hhmm) to keys)
            }
        }

        return CounterBackup(
            startIso = startIso,
            totalWords = resolvedWords,
            totalKeys = resolvedKeys,
            totalVoiceWords = resolvedVoice,
            days = days,
            minutes = minutes,
            keyLogs = keyLogOut
        )
    }

    private fun ZipInputStream.readEntryText(): String {
        val sb = StringBuilder()
        val reader = InputStreamReader(this, Charsets.UTF_8)
        val buf = CharArray(8 * 1024)
        while (true) {
            val n = reader.read(buf)
            if (n <= 0) break
            sb.append(buf, 0, n)
        }
        return sb.toString()
    }
}
