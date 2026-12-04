/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 fcitx5-android-bibi-keyboard-scbh-counter Contributors
 */
package org.fcitx.fcitx5.android.data.counter

/**
 * 按键明细的命名规则，对齐参考实现 `keylog.lua`：
 * - 字母记小写，数字记数字，符号记键帽下排的基础符号
 * - 空格记一个真实的空格字符
 * - 功能键记大写简称（BACK / ENTER / TAB / SHIFT / CTRL / ALT / WIN / ESC / F1…）
 * - 方向键记 ← ↑ → ↓
 * - 无名按键记 UNK
 */
object KeyName {

    // X11 keysym values (stable across platforms)
    private const val XK_BACK_SPACE = 0xff08
    private const val XK_TAB = 0xff09
    private const val XK_LINE_FEED = 0xff0a
    private const val XK_RETURN = 0xff0d
    private const val XK_PAUSE = 0xff13
    private const val XK_SCROLL_LOCK = 0xff14
    private const val XK_SYS_REQ = 0xff15
    private const val XK_ESCAPE = 0xff1b
    private const val XK_HOME = 0xff50
    private const val XK_LEFT = 0xff51
    private const val XK_UP = 0xff52
    private const val XK_RIGHT = 0xff53
    private const val XK_DOWN = 0xff54
    private const val XK_PRIOR = 0xff55
    private const val XK_NEXT = 0xff56
    private const val XK_END = 0xff57
    private const val XK_INSERT = 0xff63
    private const val XK_MENU = 0xff67
    private const val XK_F1 = 0xffbe
    private const val XK_F12 = 0xffc9
    private const val XK_SHIFT_L = 0xffe1
    private const val XK_SHIFT_R = 0xffe2
    private const val XK_CONTROL_L = 0xffe3
    private const val XK_CONTROL_R = 0xffe4
    private const val XK_CAPS_LOCK = 0xffe5
    private const val XK_SHIFT_LOCK = 0xffe6
    private const val XK_META_L = 0xffe7
    private const val XK_META_R = 0xffe8
    private const val XK_ALT_L = 0xffe9
    private const val XK_ALT_R = 0xffea
    private const val XK_SUPER_L = 0xffeb
    private const val XK_SUPER_R = 0xffec
    private const val XK_HYPER_L = 0xffed
    private const val XK_HYPER_R = 0xffee
    private const val XK_DELETE = 0xffff

    fun of(sym: Int, unicode: Int): String {
        // 优先使用字符本身（虚拟键盘、以及物理键盘的普通字符键都走这里）。
        // 虚拟键盘的 SymAction 只带 keysym、没有 unicode，可打印区间就直接用 keysym。
        val code = when {
            unicode in 0x20..0x7E -> unicode
            unicode == 0 && sym in 0x20..0x7E -> sym
            else -> 0
        }
        if (code != 0) {
            val c = code.toChar()
            return when {
                c == ' ' -> " "
                c in 'A'..'Z' -> c.lowercaseChar().toString()
                else -> c.toString()
            }
        }
        val named = when (sym) {
            XK_BACK_SPACE -> "BACK"
            XK_TAB -> "TAB"
            XK_LINE_FEED, XK_RETURN -> "ENTER"
            XK_PAUSE -> "PAUSE"
            XK_SCROLL_LOCK -> "SCROLL"
            XK_SYS_REQ -> "SYSRQ"
            XK_ESCAPE -> "ESC"
            XK_HOME -> "HOME"
            XK_LEFT -> "\u2190"
            XK_UP -> "\u2191"
            XK_RIGHT -> "\u2192"
            XK_DOWN -> "\u2193"
            XK_PRIOR -> "PGUP"
            XK_NEXT -> "PGDN"
            XK_END -> "END"
            XK_INSERT -> "INS"
            XK_MENU -> "MENU"
            XK_SHIFT_L, XK_SHIFT_R -> "SHIFT"
            XK_CONTROL_L, XK_CONTROL_R -> "CTRL"
            XK_CAPS_LOCK -> "CAPS"
            XK_SHIFT_LOCK -> "CAPS"
            XK_META_L, XK_META_R -> "META"
            XK_ALT_L, XK_ALT_R -> "ALT"
            XK_SUPER_L, XK_SUPER_R -> "WIN"
            XK_HYPER_L, XK_HYPER_R -> "HYPER"
            XK_DELETE -> "DEL"
            else -> null
        }
        if (named != null) return named
        if (sym in XK_F1..XK_F12) return "F" + (sym - XK_F1 + 1)
        // 非 ASCII 的可打印字符（全角标点等）原样记录
        if (unicode > 0x7F && Character.isDefined(unicode) && !Character.isISOControl(unicode)) {
            return String(Character.toChars(unicode))
        }
        // 没有名字的按键（多媒体键、Fn 等）
        if (unicode == 0) return "UNK"
        return ""
    }
}
