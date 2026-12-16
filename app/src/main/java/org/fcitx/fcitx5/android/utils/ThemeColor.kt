// SPDX-License-Identifier: LGPL-2.1-or-later
package org.fcitx.fcitx5.android.utils

import android.content.Context
import android.view.View
import androidx.annotation.AttrRes
import androidx.annotation.ColorInt

/** Material themes can supply either a literal color or a state list. */
@ColorInt
fun Context.themeColor(@AttrRes attribute: Int): Int {
    val values = obtainStyledAttributes(intArrayOf(attribute))
    return try {
        values.getColor(0, 0)
    } finally {
        values.recycle()
    }
}

@ColorInt
fun View.themeColor(@AttrRes attribute: Int): Int = context.themeColor(attribute)
