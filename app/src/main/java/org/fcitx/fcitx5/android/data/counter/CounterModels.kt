/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 fcitx5-android-bibi-keyboard-scbh-counter Contributors
 */
package org.fcitx.fcitx5.android.data.counter

/**
 * 单日统计（day 为 `yyyyMMdd`）
 *
 * [voiceWords] 是 [words] 中由语音输入贡献的部分，键盘输入字数 = words - voiceWords。
 */
data class CounterDay(
    val day: String,
    val words: Long,
    val keys: Long,
    val voiceWords: Long = 0
) {
    val keyboardWords: Long
        get() = (words - voiceWords).coerceAtLeast(0)
}

/**
 * 单分钟统计（minute 为 `yyyyMMddHHmm`）
 */
data class CounterMinute(
    val minute: String,
    val words: Long,
    val keys: Long,
    val voiceWords: Long = 0
) {
    val keyboardWords: Long
        get() = (words - voiceWords).coerceAtLeast(0)
}

/**
 * 一次性读出的全部统计数据快照（不含按键明细，按键明细按需查询）
 */
data class CounterSnapshot(
    val startIso: String,
    val totalWords: Long,
    val totalKeys: Long,
    val days: List<CounterDay>,
    val minutes: List<CounterMinute>,
    val totalVoiceWords: Long = 0
) {
    val totalKeyboardWords: Long
        get() = (totalWords - totalVoiceWords).coerceAtLeast(0)

    val recordedDays: Int
        get() = days.count { it.words > 0 || it.keys > 0 }

    val activeMinutes: Int
        get() = minutes.count { it.words > 0 || it.keys > 0 }

    val today: CounterDay?
        get() = days.lastOrNull()

    /** 日均上屏字数（按有记录的天数平均，与参考实现一致） */
    val avgWordsPerDay: Double
        get() = if (recordedDays == 0) 0.0 else totalWords.toDouble() / recordedDays

    /** 日均按键次数 */
    val avgKeysPerDay: Double
        get() = if (recordedDays == 0) 0.0 else totalKeys.toDouble() / recordedDays

    val maxDayWords: CounterDay?
        get() = days.maxByOrNull { it.words }

    val maxDayKeys: CounterDay?
        get() = days.maxByOrNull { it.keys }

    companion object {
        val EMPTY = CounterSnapshot("", 0, 0, emptyList(), emptyList(), 0)
    }
}
