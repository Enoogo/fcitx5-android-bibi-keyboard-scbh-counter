/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 fcitx5-android-bibi-keyboard-scbh-counter Contributors
 */
package org.fcitx.fcitx5.android.counter

import org.fcitx.fcitx5.android.data.counter.CounterDay
import org.fcitx.fcitx5.android.data.counter.CounterExporter
import org.fcitx.fcitx5.android.data.counter.CounterImporter
import org.fcitx.fcitx5.android.data.counter.CounterMinute
import org.fcitx.fcitx5.android.data.counter.CounterSnapshot
import org.fcitx.fcitx5.android.data.counter.InputCounter
import org.fcitx.fcitx5.android.data.counter.KeyName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 统计口径与导出格式的纯逻辑测试（不依赖 Android 运行时）。
 */
class InputCounterLogicTest {

    @Test
    fun countWords_countsNonAsciiOnly() {
        assertEquals(0, InputCounter.countWords("hello world"))
        assertEquals(3, InputCounter.countWords("你好，world"))
        assertEquals(5, InputCounter.countWords("中文输入法"))
        // 全角标点算字数，空格不算
        assertEquals(2, InputCounter.countWords("， 。"))
        // emoji 按一个码点计
        assertEquals(1, InputCounter.countWords("\uD83D\uDE00"))
        assertEquals(0, InputCounter.countWords(""))
    }

    @Test
    fun formatCount_matchesReference() {
        assertEquals("999", InputCounter.formatCount(999))
        assertEquals("1.50千", InputCounter.formatCount(1500))
        assertEquals("2.00万", InputCounter.formatCount(20000))
    }

    @Test
    fun keyName_matchesReferenceKeylog() {
        assertEquals("a", KeyName.of('a'.code, 'a'.code))
        assertEquals("z", KeyName.of('Z'.code, 'Z'.code))
        assertEquals(" ", KeyName.of(' '.code, ' '.code))
        assertEquals(";", KeyName.of(';'.code, ';'.code))
        assertEquals("BACK", KeyName.of(0xff08, 0))
        assertEquals("ENTER", KeyName.of(0xff0d, 0))
        assertEquals("TAB", KeyName.of(0xff09, 0))
        assertEquals("ESC", KeyName.of(0xff1b, 0))
        assertEquals("DEL", KeyName.of(0xffff, 0))
        assertEquals("\u2190", KeyName.of(0xff51, 0))
        assertEquals("\u2191", KeyName.of(0xff52, 0))
        assertEquals("\u2192", KeyName.of(0xff53, 0))
        assertEquals("\u2193", KeyName.of(0xff54, 0))
        assertEquals("SHIFT", KeyName.of(0xffe1, 0))
        assertEquals("CTRL", KeyName.of(0xffe3, 0))
        assertEquals("WIN", KeyName.of(0xffeb, 0))
        assertEquals("F1", KeyName.of(0xffbe, 0))
        assertEquals("F12", KeyName.of(0xffc9, 0))
        assertEquals("UNK", KeyName.of(0, 0))
        // 虚拟键盘的 SymAction 只带 keysym
        assertEquals(" ", KeyName.of(' '.code, 0))
        // 全角标点原样记录
        assertEquals("\uFF0C", KeyName.of(0xFF0C, 0xFF0C))
    }

    private val snapshot = CounterSnapshot(
        startIso = "2026-01-01 09:00:00",
        totalWords = 1234,
        totalKeys = 5678,
        days = listOf(
            CounterDay("20260101", 1000, 4000, 120),
            CounterDay("20260102", 234, 1678, 0)
        ),
        minutes = listOf(
            CounterMinute("202601010900", 10, 40, 3),
            CounterMinute("202601010901", 0, 5, 0)
        ),
        totalVoiceWords = 120
    )

    @Test
    fun exportSummary_usesReferenceFileFormat() {
        val text = CounterExporter.buildSummary(snapshot)
        val lines = text.trim().split("\n")
        assertEquals("start_iso=2026-01-01 09:00:00", lines[0])
        assertEquals("total_words=1234 total_keys=5678", lines[1])
        assertEquals("day=20260101 day_words=1000 day_keys=4000", lines[2])
        assertEquals("day=20260102 day_words=234 day_keys=1678", lines[3])
    }

    @Test
    fun exportRaw_usesReferenceFileFormat() {
        val text = CounterExporter.buildRaw(snapshot)
        val lines = text.trim().split("\n")
        assertEquals("e=202601010900 w=10 k=40", lines[0])
        assertEquals("e=202601010901 w=0 k=5", lines[1])
    }

    @Test
    fun exportVoice_usesOwnFileFormat() {
        val text = CounterExporter.buildVoice(snapshot)
        val lines = text.trim().split("\n")
        assertEquals("day=20260101 voice_words=120", lines[0])
        assertEquals("e=202601010900 voice_words=3", lines[1])
        assertEquals(2, lines.size)
    }

    private fun zipOf(vararg entries: Pair<String, String>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zip ->
            entries.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return bos.toByteArray()
    }

    @Test
    fun import_roundTripsExportedFormat() {
        val zip = zipOf(
            "input_count.txt" to CounterExporter.buildSummary(snapshot),
            "input_count_raw.txt" to CounterExporter.buildRaw(snapshot),
            "input_voice.txt" to CounterExporter.buildVoice(snapshot),
            "keylog/20260101.txt" to "0900abc\n0901def\n"
        )
        val backup = CounterImporter.read(zip.inputStream())
        assertEquals("2026-01-01 09:00:00", backup.startIso)
        assertEquals(1234L, backup.totalWords)
        assertEquals(5678L, backup.totalKeys)
        assertEquals(120L, backup.totalVoiceWords)
        assertEquals(2, backup.days.size)
        assertEquals(120L, backup.days[0].voiceWords)
        assertEquals(880L, backup.days[0].keyboardWords)
        assertEquals(2, backup.minutes.size)
        assertEquals(3L, backup.minutes[0].voiceWords)
        assertEquals(listOf("202601010900" to "abc", "202601010901" to "def"), backup.keyLogs)
    }

    @Test
    fun import_readsReferenceBackupWithSubdirectory() {
        // Rime-input-counter 的原始数据只有两个 txt + keylog 目录
        val zip = zipOf(
            "input-count/input_count.txt" to
                "start_iso=2025-12-01 08:00:00\ntotal_words=20 total_keys=30\nday=20251201 day_words=20 day_keys=30\n",
            "input-count/input_count_raw.txt" to "e=202512010800 w=20 k=30\n",
            "input-count/keylog/20251201.txt" to "0800hello\n"
        )
        val backup = CounterImporter.read(zip.inputStream())
        assertEquals(20L, backup.totalWords)
        assertEquals(0L, backup.totalVoiceWords)
        assertEquals(1, backup.days.size)
        assertEquals(20L, backup.days[0].keyboardWords)
        assertEquals(1, backup.keyLogs.size)
        assertTrue(backup.keyLogs[0].second == "hello")
    }

    @Test
    fun snapshot_aggregates() {
        assertEquals(2, snapshot.recordedDays)
        assertEquals(617.0, snapshot.avgWordsPerDay, 0.001)
        assertEquals(2839.0, snapshot.avgKeysPerDay, 0.001)
        assertEquals("20260101", snapshot.maxDayWords?.day)
        assertEquals("20260102", snapshot.today?.day)
        assertEquals(2, snapshot.activeMinutes)
    }
}
