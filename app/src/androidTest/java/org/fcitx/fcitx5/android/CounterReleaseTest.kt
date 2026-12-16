// SPDX-License-Identifier: LGPL-2.1-or-later
package org.fcitx.fcitx5.android

import android.content.Intent
import android.view.View
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.fcitx.fcitx5.android.core.FcitxAPI
import org.fcitx.fcitx5.android.core.FcitxKeyMapping
import org.fcitx.fcitx5.android.core.KeyState
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import org.fcitx.fcitx5.android.ui.main.MainActivity
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.junit.Assert.*
import org.junit.Test

/** Run on a disposable emulator with a fresh app data directory. */
class CounterReleaseTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private suspend fun FcitxAPI.choose(code: String, vararg words: String) {
        code.forEach { sendKey(it, KeyState.Virtual.state) }
        for (word in words) {
            val candidates = getCandidates(0, 200)
            val index = candidates.indexOfFirst { it.text == word }
            assertTrue("Missing $word in " + candidates.take(15).map { it.text }, index >= 0)
            assertTrue(select(index))
        }
    }

    private suspend fun FcitxAPI.eraseWord() {
        // The first key may only dismiss predictions. A surplus backspace
        // must be harmless, just like deletion beyond the start of a field.
        repeat(3) { sendKey(FcitxKeyMapping.FcitxKey_BackSpace, KeyState.Virtual.state) }
        reset()
    }

    @Test
    fun learning() = runBlocking {
        val client = "counter-release-test"
        val connection = FcitxDaemon.connect(client)
        try {
            withTimeout(90000) {
                connection.runOnReady {
                    setEnabledIme(arrayOf("pinyin"))
                    activate(12345, context.packageName)
                    focus()
                    activateIme("pinyin")
                    val data = context.getExternalFilesDir(null)!!.resolve("data")
                    suspend fun snapshot(name: String): ByteArray {
                        save()
                        return data.walkTopDown().first { it.name == name }.readBytes()
                    }
                    val history = snapshot("user.history")
                    val dictionary = snapshot("user.dict")
                    // Use an unlikely pair for the new phrase: libime skips
                    // dictionary insertion for pairs already in the bigram model.
                    choose("ceshi", "策士")
                    eraseWord()
                    assertArrayEquals(history, snapshot("user.history"))
                    choose("ce'ni", "厕", "腻")
                    eraseWord()
                    assertArrayEquals(dictionary, snapshot("user.dict"))
                    assertArrayEquals(history, snapshot("user.history"))
                    choose("ce'ni", "厕", "腻")
                    sendKey('a')
                    reset()
                    assertFalse(dictionary.contentEquals(snapshot("user.dict")))
                    val learned = snapshot("user.history")
                    assertFalse(history.contentEquals(learned))
                    choose("ceshi", "测试")
                    focus(false)
                    assertFalse(learned.contentEquals(snapshot("user.history")))
                    deactivate(12345)
                }
            }
        } finally {
            FcitxDaemon.disconnect(client)
        }
    }

    @Test
    fun counterScreen() {
        val intent = Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_RUN)
            .putExtra(MainActivity.EXTRA_SETTINGS_ROUTE, SettingsRoute.Counter)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent)
        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync {
            assertNotNull(activity.findViewById<View>(R.id.chart))
            activity.findViewById<View>(R.id.btn_clear).performClick()
        }
        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync { activity.finish() }
    }
}
