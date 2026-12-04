/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 fcitx5-android-bibi-keyboard-scbh-counter Contributors
 */
package org.fcitx.fcitx5.android.data.counter

import android.content.Context
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 导出为与参考实现（Rime-input-counter）完全兼容的数据包：
 *
 * ```
 * input_count.txt        start_iso / total_words / 每日一行 day=…
 * input_count_raw.txt    分钟级原始数据 e=YYYYMMDDHHMM w=… k=…
 * keylog/YYYYMMDD.txt    每分钟一行：HHMM + 该分钟依次按下的键
 * README.txt             口径说明
 * ```
 *
 * 解压后可直接丢给参考仓库里的 `plot_input_count.py` / `chart_powershell.ps1` 画图。
 */
object CounterExporter {

    private val README = """
        fcitx5-android-bibi-keyboard-scbh-counter — 输入统计导出
        
        本压缩包与 Rime-input-counter（小狼毫输入统计）的数据格式一致：
        
        input_count.txt
          第 1 行  start_iso=YYYY-MM-DD HH:MM:SS   开始统计的时间
          第 2 行  total_words=N total_keys=N       累计上屏字数 / 按键数
          之后      day=YYYYMMDD day_words=N day_keys=N   按天一行
        
        input_count_raw.txt
          每行     e=YYYYMMDDHHMM w=N k=N            每分钟一行（字数 / 按键数）

        input_voice.txt（本分支扩展，参考仓库的脚本会忽略它）
          每行     day=YYYYMMDD voice_words=N         当天语音输入的字数
          每行     e=YYYYMMDDHHMM voice_words=N       该分钟语音输入的字数
          键盘输入字数 = 总字数 - 语音字数
        
        keylog/YYYYMMDD.txt
          每行     HHMM + 该分钟依次按下的键          字母小写、空格为空格字符、
                                                     功能键为大写简称、方向键为 ←↑→↓
        
        统计口径：
          · 上屏字数 = 一次上屏的文本里非 ASCII 字符（汉字、全角标点）的个数
          · 按键次数 = 每按下一次键 +1（虚拟键盘与物理键盘都算，退格不回退）
    """.trimIndent()

    /**
     * 生成 zip 并返回文件句柄（位于 `cacheDir/counter/`，可通过 FileProvider 分享）
     */
    fun exportZip(context: Context): File {
        val snapshot = InputCounter.snapshot()
        val keyLogs = InputCounter.allKeyLog()

        val dir = File(context.cacheDir, "counter").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val out = File(dir, "input-counter-export.zip")

        ZipOutputStream(out.outputStream().buffered()).use { zip ->
            zip.putNextEntry(ZipEntry("input_count.txt"))
            zip.write(buildSummary(snapshot).toByteArray(Charsets.UTF_8))
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("input_count_raw.txt"))
            zip.write(buildRaw(snapshot).toByteArray(Charsets.UTF_8))
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("input_voice.txt"))
            zip.write(buildVoice(snapshot).toByteArray(Charsets.UTF_8))
            zip.closeEntry()

            keyLogs.groupBy { it.first.take(8) }.toSortedMap().forEach { (day, rows) ->
                zip.putNextEntry(ZipEntry("keylog/$day.txt"))
                zip.write(buildKeyLog(rows).toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }

            zip.putNextEntry(ZipEntry("README.txt"))
            zip.write(README.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        return out
    }

    fun buildSummary(snapshot: CounterSnapshot): String {
        val sb = StringBuilder()
        val start = snapshot.startIso.ifEmpty { "-" }
        sb.append("start_iso=").append(start).append('\n')
        sb.append("total_words=").append(snapshot.totalWords)
            .append(" total_keys=").append(snapshot.totalKeys).append('\n')
        snapshot.days.forEach { d ->
            sb.append("day=").append(d.day)
                .append(" day_words=").append(d.words)
                .append(" day_keys=").append(d.keys).append('\n')
        }
        return sb.toString()
    }

    fun buildRaw(snapshot: CounterSnapshot): String {
        val sb = StringBuilder()
        snapshot.minutes.forEach { m ->
            sb.append("e=").append(m.minute)
                .append(" w=").append(m.words)
                .append(" k=").append(m.keys).append('\n')
        }
        return sb.toString()
    }

    fun buildVoice(snapshot: CounterSnapshot): String {
        val sb = StringBuilder()
        snapshot.days.forEach { d ->
            if (d.voiceWords > 0) {
                sb.append("day=").append(d.day)
                    .append(" voice_words=").append(d.voiceWords).append('\n')
            }
        }
        snapshot.minutes.forEach { m ->
            if (m.voiceWords > 0) {
                sb.append("e=").append(m.minute)
                    .append(" voice_words=").append(m.voiceWords).append('\n')
            }
        }
        return sb.toString()
    }

    private fun buildKeyLog(rows: List<Pair<String, String>>): String {
        val sb = StringBuilder()
        rows.sortedBy { it.first }.forEach { (minute, keys) ->
            // minute = yyyyMMddHHmm，keylog 行首只写 HHmm
            sb.append(minute.substring(8, 12)).append(keys).append('\n')
        }
        return sb.toString()
    }
}
