/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 fcitx5-android-bibi-keyboard-scbh-counter Contributors
 */
package org.fcitx.fcitx5.android.data.counter

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * 统计数据库。
 *
 * 表结构（与参考实现 Rime-input-counter 的文件格式一一对应）：
 * - [TABLE_TOTAL]  累计字数 / 按键数 / 语音字数（对应 `input_count.txt` 的 `total_words/total_keys`）
 * - [TABLE_DAY]    按天聚合（对应 `day=... day_words=... day_keys=...`）
 * - [TABLE_MINUTE] 按分钟聚合（对应 `input_count_raw.txt` 的 `e=... w=... k=...`）
 * - [TABLE_KEYLOG] 每分钟按下的键（对应 `keylog/YYYYMMDD.txt`）
 * - [TABLE_META]   元信息（起始时间等）
 *
 * `vw` 列是「其中由语音输入贡献的字数」，键盘输入字数 = w - vw。
 * v1 升级到 v2 只是补上这一列，老数据自动视为全部来自键盘（vw = 0）。
 */
class CounterDb(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    init {
        // 统计是「写多读少」的小表，WAL 能让读写互不阻塞
        setWriteAheadLoggingEnabled(true)
    }

    companion object {
        private const val DB_NAME = "input_counter.db"
        private const val DB_VERSION = 2

        const val TABLE_TOTAL = "total"
        const val TABLE_DAY = "day_stat"
        const val TABLE_MINUTE = "minute_stat"
        const val TABLE_KEYLOG = "key_log"
        const val TABLE_META = "meta"

        const val META_START_ISO = "start_iso"
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS $TABLE_TOTAL (" +
                    "id INTEGER PRIMARY KEY NOT NULL, " +
                    "w INTEGER NOT NULL DEFAULT 0, " +
                    "k INTEGER NOT NULL DEFAULT 0, " +
                    "vw INTEGER NOT NULL DEFAULT 0)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS $TABLE_DAY (" +
                    "day TEXT PRIMARY KEY NOT NULL, " +
                    "w INTEGER NOT NULL DEFAULT 0, " +
                    "k INTEGER NOT NULL DEFAULT 0, " +
                    "vw INTEGER NOT NULL DEFAULT 0)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS $TABLE_MINUTE (" +
                    "minute TEXT PRIMARY KEY NOT NULL, " +
                    "w INTEGER NOT NULL DEFAULT 0, " +
                    "k INTEGER NOT NULL DEFAULT 0, " +
                    "vw INTEGER NOT NULL DEFAULT 0)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS $TABLE_KEYLOG (" +
                    "minute TEXT PRIMARY KEY NOT NULL, " +
                    "txt TEXT NOT NULL DEFAULT '')"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS $TABLE_META (" +
                    "k TEXT PRIMARY KEY NOT NULL, " +
                    "v TEXT NOT NULL DEFAULT '')"
        )
        db.execSQL("INSERT OR IGNORE INTO $TABLE_TOTAL(id, w, k, vw) VALUES(0, 0, 0, 0)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // v1 -> v2：新增语音字数列，历史数据全部当作键盘输入
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE $TABLE_TOTAL ADD COLUMN vw INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE $TABLE_DAY ADD COLUMN vw INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE $TABLE_MINUTE ADD COLUMN vw INTEGER NOT NULL DEFAULT 0")
        }
    }

    /* ===================== 写入 ===================== */

    /**
     * @param dayDeltas     day -> [字数增量, 按键增量, 语音字数增量]
     * @param minuteDeltas  minute -> [字数增量, 按键增量, 语音字数增量]
     */
    fun applyDelta(
        dayDeltas: Map<String, LongArray>,
        minuteDeltas: Map<String, LongArray>,
        keyLogDeltas: Map<String, String>,
        wordDelta: Long,
        keyDelta: Long,
        voiceWordDelta: Long
    ) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            dayDeltas.forEach { (day, d) ->
                db.execSQL(
                    "INSERT OR IGNORE INTO $TABLE_DAY(day, w, k, vw) VALUES(?, 0, 0, 0)",
                    arrayOf<Any>(day)
                )
                db.execSQL(
                    "UPDATE $TABLE_DAY SET w = w + ?, k = k + ?, vw = vw + ? WHERE day = ?",
                    arrayOf<Any>(d[0], d[1], d.voiceAt(), day)
                )
            }
            minuteDeltas.forEach { (minute, d) ->
                db.execSQL(
                    "INSERT OR IGNORE INTO $TABLE_MINUTE(minute, w, k, vw) VALUES(?, 0, 0, 0)",
                    arrayOf<Any>(minute)
                )
                db.execSQL(
                    "UPDATE $TABLE_MINUTE SET w = w + ?, k = k + ?, vw = vw + ? WHERE minute = ?",
                    arrayOf<Any>(d[0], d[1], d.voiceAt(), minute)
                )
            }
            keyLogDeltas.forEach { (minute, txt) ->
                if (txt.isEmpty()) return@forEach
                db.execSQL(
                    "INSERT OR IGNORE INTO $TABLE_KEYLOG(minute, txt) VALUES(?, '')",
                    arrayOf<Any>(minute)
                )
                db.execSQL(
                    "UPDATE $TABLE_KEYLOG SET txt = txt || ? WHERE minute = ?",
                    arrayOf<Any>(txt, minute)
                )
            }
            if (wordDelta != 0L || keyDelta != 0L || voiceWordDelta != 0L) {
                db.execSQL(
                    "UPDATE $TABLE_TOTAL SET w = w + ?, k = k + ?, vw = vw + ? WHERE id = 0",
                    arrayOf<Any>(wordDelta, keyDelta, voiceWordDelta)
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** 兼容 2 元 / 3 元增量数组 */
    private fun LongArray.voiceAt(): Long = if (size > 2) this[2] else 0L

    fun putMetaIfAbsent(key: String, value: String) {
        writableDatabase.execSQL(
            "INSERT OR IGNORE INTO $TABLE_META(k, v) VALUES(?, ?)",
            arrayOf(key, value)
        )
    }

    fun getMeta(key: String): String? {
        readableDatabase.rawQuery("SELECT v FROM $TABLE_META WHERE k = ?", arrayOf(key)).use {
            return if (it.moveToFirst()) it.getString(0) else null
        }
    }

    fun resetTotals() {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("DELETE FROM $TABLE_DAY")
            db.execSQL("DELETE FROM $TABLE_MINUTE")
            db.execSQL("DELETE FROM $TABLE_KEYLOG")
            db.execSQL("DELETE FROM $TABLE_META")
            db.execSQL("DELETE FROM $TABLE_TOTAL")
            db.execSQL("INSERT OR IGNORE INTO $TABLE_TOTAL(id, w, k, vw) VALUES(0, 0, 0, 0)")
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /**
     * 用导入的数据整体替换现有统计（统计页面「导入」）。
     * 调用方需要先 flush 并清空内存增量，避免导入后被旧增量覆盖。
     */
    fun replaceAll(
        startIso: String,
        totalWords: Long,
        totalKeys: Long,
        totalVoiceWords: Long,
        days: List<CounterDay>,
        minutes: List<CounterMinute>,
        keyLogs: List<Pair<String, String>>
    ) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("DELETE FROM $TABLE_DAY")
            db.execSQL("DELETE FROM $TABLE_MINUTE")
            db.execSQL("DELETE FROM $TABLE_KEYLOG")
            db.execSQL("DELETE FROM $TABLE_META")
            db.execSQL("DELETE FROM $TABLE_TOTAL")
            db.execSQL(
                "INSERT INTO $TABLE_TOTAL(id, w, k, vw) VALUES(0, ?, ?, ?)",
                arrayOf<Any>(totalWords, totalKeys, totalVoiceWords)
            )
            db.execSQL(
                "INSERT OR REPLACE INTO $TABLE_META(k, v) VALUES(?, ?)",
                arrayOf<Any>(META_START_ISO, startIso)
            )
            days.forEach { d ->
                db.execSQL(
                    "INSERT OR REPLACE INTO $TABLE_DAY(day, w, k, vw) VALUES(?, ?, ?, ?)",
                    arrayOf<Any>(d.day, d.words, d.keys, d.voiceWords)
                )
            }
            minutes.forEach { m ->
                db.execSQL(
                    "INSERT OR REPLACE INTO $TABLE_MINUTE(minute, w, k, vw) VALUES(?, ?, ?, ?)",
                    arrayOf<Any>(m.minute, m.words, m.keys, m.voiceWords)
                )
            }
            keyLogs.forEach { (minute, txt) ->
                if (txt.isEmpty()) return@forEach
                db.execSQL(
                    "INSERT OR REPLACE INTO $TABLE_KEYLOG(minute, txt) VALUES(?, ?)",
                    arrayOf<Any>(minute, txt)
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /* ===================== 读取 ===================== */

    fun readDays(): List<CounterDay> {
        val list = ArrayList<CounterDay>()
        readableDatabase.rawQuery(
            "SELECT day, w, k, vw FROM $TABLE_DAY ORDER BY day ASC", null
        ).use {
            while (it.moveToNext()) {
                list.add(CounterDay(it.getString(0), it.getLong(1), it.getLong(2), it.getLong(3)))
            }
        }
        return list
    }

    /**
     * 读取分钟级数据。[limit] 为最多返回的分钟行数（按时间倒序取最近的 N 行后再正序返回）。
     */
    fun readMinutes(limit: Int = 200_000): List<CounterMinute> {
        val list = ArrayList<CounterMinute>(minOf(limit, 4096))
        val sql =
            "SELECT minute, w, k, vw FROM $TABLE_MINUTE ORDER BY minute DESC LIMIT $limit"
        readableDatabase.rawQuery(sql, null).use {
            while (it.moveToNext()) {
                list.add(CounterMinute(it.getString(0), it.getLong(1), it.getLong(2), it.getLong(3)))
            }
        }
        list.reverse()
        return list
    }

    fun readDay(day: String): CounterDay? {
        readableDatabase.rawQuery(
            "SELECT day, w, k, vw FROM $TABLE_DAY WHERE day = ?", arrayOf(day)
        ).use {
            return if (it.moveToFirst()) {
                CounterDay(it.getString(0), it.getLong(1), it.getLong(2), it.getLong(3))
            } else null
        }
    }

    /** @return [累计字数, 累计按键数, 其中语音字数] */
    fun readTotals(): LongArray {
        readableDatabase.rawQuery("SELECT w, k, vw FROM $TABLE_TOTAL WHERE id = 0", null).use {
            if (it.moveToFirst()) return longArrayOf(it.getLong(0), it.getLong(1), it.getLong(2))
        }
        return longArrayOf(0, 0, 0)
    }

    fun readKeyLog(minute: String): String? {
        readableDatabase.rawQuery(
            "SELECT txt FROM $TABLE_KEYLOG WHERE minute = ?", arrayOf(minute)
        ).use {
            return if (it.moveToFirst()) it.getString(0) else null
        }
    }

    /** 读取某一分钟内含按键明细的所有行（用于图表分组后聚合展示） */
    fun readKeyLogRange(fromMinute: String, toMinute: String): List<Pair<String, String>> {
        val list = ArrayList<Pair<String, String>>()
        readableDatabase.rawQuery(
            "SELECT minute, txt FROM $TABLE_KEYLOG WHERE minute >= ? AND minute <= ? ORDER BY minute ASC",
            arrayOf(fromMinute, toMinute)
        ).use {
            while (it.moveToNext()) {
                val txt = it.getString(1)
                if (txt.isNotEmpty()) list.add(it.getString(0) to txt)
            }
        }
        return list
    }

    /** 全量按键明细（导出用，分钟升序） */
    fun readAllKeyLog(): List<Pair<String, String>> {
        val list = ArrayList<Pair<String, String>>()
        readableDatabase.rawQuery(
            "SELECT minute, txt FROM $TABLE_KEYLOG ORDER BY minute ASC", null
        ).use {
            while (it.moveToNext()) {
                val txt = it.getString(1)
                if (txt.isNotEmpty()) list.add(it.getString(0) to txt)
            }
        }
        return list
    }

    fun countKeyLogMinutes(): Long {
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM $TABLE_KEYLOG WHERE txt <> ''", null
        ).use {
            return if (it.moveToFirst()) it.getLong(0) else 0L
        }
    }

    fun insertMeta(values: ContentValues) {
        writableDatabase.insertWithOnConflict(
            TABLE_META, null, values, SQLiteDatabase.CONFLICT_IGNORE
        )
    }
}
