/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToStream
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.clipboard.ClipboardManager
import org.fcitx.fcitx5.android.utils.Const
import org.fcitx.fcitx5.android.utils.appContext
import org.fcitx.fcitx5.android.utils.errorRuntime
import org.fcitx.fcitx5.android.utils.extract
import org.fcitx.fcitx5.android.utils.versionCodeCompat
import org.fcitx.fcitx5.android.utils.withTempDir
import timber.log.Timber
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

object UserDataManager {

    private val json = Json { prettyPrint = true }

    @Serializable
    data class Metadata(
        val packageName: String,
        val versionCode: Long,
        val versionName: String,
        val exportTime: Long
    )

    /**
     * Suffixes appended to the application id by the different build variants
     * (`.debug`, `.scbh`, ...). User data exported by any of them is importable by the
     * others, so the check below compares the *family* name instead of the exact id.
     */
    private val variantSuffixes =
        setOf("debug", "scbh", "counter", "dev", "release", "nightly", "beta")

    internal fun basePackageName(packageName: String): String {
        var name = packageName
        // 后缀可以叠加（例如 .scbh.counter），所以一直剥到不能再剥为止
        while (true) {
            val idx = name.lastIndexOf('.')
            if (idx <= 0) return name
            if (name.substring(idx + 1).lowercase() !in variantSuffixes) return name
            name = name.substring(0, idx)
        }
    }

    /**
     * `-shm` files are ephemeral shared-memory indexes and must not be carried around:
     * a stale one can make SQLite bail out while the `-wal` next to it is perfectly fine.
     */
    private fun isEphemeralDbFile(name: String) = name.endsWith("-shm")

    /**
     * 输入统计有自己的数据库，并且只能在「输入统计」页面单独导入 / 导出，
     * 因此普通用户数据备份既不打包它，也不在导入时覆盖它（导入后统计不丢）。
     * 一并匹配 `-wal` / `-shm` / `-journal` 这些旁路文件。
     */
    private fun isCounterDbFile(name: String) = name.startsWith(COUNTER_DB_NAME)

    private const val COUNTER_DB_NAME = "input_counter.db"

    private fun writeFileTree(
        srcDir: File,
        destPrefix: String,
        dest: ZipOutputStream,
        skip: (String) -> Boolean = { false }
    ) {
        dest.putNextEntry(ZipEntry("$destPrefix/"))
        srcDir.walkTopDown().forEach { f ->
            val related = f.relativeTo(srcDir)
            if (related.path != "" && !skip(f.name)) {
                if (f.isDirectory) {
                    dest.putNextEntry(ZipEntry("$destPrefix/${related.path}/"))
                } else if (f.isFile && !isEphemeralDbFile(f.name)) {
                    dest.putNextEntry(ZipEntry("$destPrefix/${related.path}"))
                    f.inputStream().use { it.copyTo(dest) }
                }
            }
        }
    }

    private val sharedPrefsDir = File(appContext.applicationInfo.dataDir, "shared_prefs")
    private val dataBasesDir = File(appContext.applicationInfo.dataDir, "databases")
    private val internalFilesDir = appContext.filesDir
    private val externalDir = appContext.getExternalFilesDir(null)!!
    private val recentlyUsedDir = appContext.filesDir.resolve(RecentlyUsed.DIR_NAME)

    /**
     * Name of the default [android.content.SharedPreferences] file of *this* build.
     * The name is derived from the application id, so it changes together with the
     * package name of the variant.
     */
    private val preferencesFileName = "${BuildConfig.APPLICATION_ID}_preferences.xml"

    @OptIn(ExperimentalSerializationApi::class)
    fun export(dest: OutputStream, timestamp: Long = System.currentTimeMillis()) = runCatching {
        // flush pending writes so that the copied database files are self-contained
        runCatching { ClipboardManager.checkpointDatabase() }
            .onFailure { Timber.w(it, "Failed to checkpoint clipboard database") }
        ZipOutputStream(dest.buffered()).use { zipStream ->
            // shared_prefs
            writeFileTree(sharedPrefsDir, "shared_prefs", zipStream)
            // databases（输入统计数据库单独备份，这里跳过）
            writeFileTree(dataBasesDir, "databases", zipStream) { isCounterDbFile(it) }
            // files（recently_used 等内部文件）
            writeFileTree(internalFilesDir, "files", zipStream)
            // external（用户词库、主题、快捷短语、码表……）
            writeFileTree(externalDir, "external", zipStream)
            // recently_used moved to SharedPreference and shoud not be exported
            // metadata
            zipStream.putNextEntry(ZipEntry("metadata.json"))
            val pkgInfo = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
            val metadata = Metadata(
                pkgInfo.packageName,
                pkgInfo.versionCodeCompat,
                Const.versionName,
                timestamp
            )
            json.encodeToStream(metadata, zipStream)
            zipStream.closeEntry()
        }
    }

    private fun copyDir(source: File, target: File) {
        val exists = source.exists()
        val isDir = source.isDirectory
        if (exists && isDir) {
            target.mkdirs()
            source.copyRecursively(target, overwrite = true)
        } else {
            Timber.w("Cannot import user data: path='${source.path}', exists=$exists, isDir=$isDir")
        }
    }

    /**
     * SharedPreferences are stored in a file named after the application id. A backup
     * created by another variant (e.g. the official release, or an older `.debug` build)
     * therefore carries a file this build would never look at. Rename it inside the
     * extracted directory before it is copied over.
     */
    private fun adoptSharedPrefs(tempDir: File, backupPackageName: String) {
        val dir = File(tempDir, "shared_prefs")
        if (!dir.isDirectory) return
        val candidates = dir.listFiles { f ->
            f.isFile && f.name.endsWith("_preferences.xml") && f.name != preferencesFileName
        } ?: return
        // 同包名（或同一 family 里名字恰好相同）备份时，文件名与当前一致，
        // candidates 会为空数组；此时不需要改名，直接返回，否则 first() 会抛 "Array is empty"
        if (candidates.isEmpty()) {
            Timber.d("Import user data: preferences file name already matches")
            return
        }
        // prefer the one that belongs to the package the backup was made with
        val source = candidates.firstOrNull {
            it.name == "${backupPackageName}_preferences.xml"
        } ?: candidates.singleOrNull() ?: candidates.first()
        val dest = File(dir, preferencesFileName)
        if (source.renameTo(dest)) {
            Timber.d("Import user data: ${source.name} -> ${dest.name}")
        } else {
            Timber.w("Import user data: failed to rename ${source.name}")
        }
        candidates.forEach { stale ->
            if (stale !== source && stale.exists()) stale.delete()
        }
    }

    /**
     * drop stale `-shm` files so that SQLite rebuilds them from the imported `-wal`.
     * 统计库不在本次导入范围内，它的旁路文件也不要碰（连接还开着）。
     */
    private fun dropEphemeralDbFiles(dir: File) {
        dir.listFiles { f ->
            f.isFile && isEphemeralDbFile(f.name) && !isCounterDbFile(f.name)
        }?.forEach {
            if (!it.delete()) Timber.w("Import user data: failed to delete ${it.name}")
        }
    }

    fun import(src: InputStream) = runCatching {
        ZipInputStream(src).use { zipStream ->
            withTempDir { tempDir ->
                val extracted = zipStream.extract(tempDir)
                val metadataFile = extracted.find { it.name == "metadata.json" }
                    ?: errorRuntime(R.string.exception_user_data_metadata)
                val metadata = json.decodeFromString<Metadata>(metadataFile.readText())
                if (basePackageName(metadata.packageName) != basePackageName(BuildConfig.APPLICATION_ID))
                    errorRuntime(R.string.exception_user_data_package_name_mismatch)
                adoptSharedPrefs(tempDir, metadata.packageName)
                copyDir(File(tempDir, "shared_prefs"), sharedPrefsDir)
                // 旧版本备份里可能带着统计库：丢掉，统计只能走统计页面的导入
                val tempDbDir = File(tempDir, "databases")
                tempDbDir.listFiles { f -> isCounterDbFile(f.name) }?.forEach {
                    it.delete()
                    Timber.d("Import user data: skipped ${it.name}")
                }
                copyDir(tempDbDir, dataBasesDir)
                // the databases of this installation have just been replaced: make sure
                // no stale journal of the *old* data survives the swap
                dropEphemeralDbFiles(dataBasesDir)
                copyDir(File(tempDir, "files"), internalFilesDir)
                copyDir(File(tempDir, "external"), externalDir)
                // keep importing recently_used for backwords compatibility
                copyDir(File(tempDir, "recently_used"), recentlyUsedDir)
                metadata
            }
        }
    }
}
