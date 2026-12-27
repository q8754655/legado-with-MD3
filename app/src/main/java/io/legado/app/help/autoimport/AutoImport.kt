package io.legado.app.help.autoimport

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import io.legado.app.constant.AppLog
import io.legado.app.data.appDb
import io.legado.app.data.entities.BookGroup
import io.legado.app.model.localBook.LocalBook
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import splitties.init.appCtx
import java.io.File

/**
 * 自动导入 + 按小说文件夹结构自动建书架分组（MD3 位掩码版）。
 *
 * 目录规则（动态，不写死任何频道名）：
 *   /storage/emulated/0/小说/一级/二级/ 下的 .epub 文件
 * 每建一个 一级/二级 目录组合，就自动建一个名为「一级·二级」的分组；
 * 一级文件夹本身也建一个同名分组（频道组）。
 * 新建文件夹 -> 下一次扫描（10 分钟内）自动出现对应分类，无需改代码。
 *
 * 与用户手动操作的分工：
 * - 只给"第一次被自动导入/第一次被本模块接管"的书打自动分组位，之后用户「移至分组」的结果不再被覆盖；
 * - 自动建的组只在新建时写 show/bookSort，之后尊重用户对组的隐藏/排序设置；
 * - 用户在书架长按「移除书架（保留原文件）」的文件记入忽略表，不再被自动导回。
 */
object AutoImport {

    private const val SCAN_ROOT = LocalFolderGroups.SCAN_ROOT
    private const val FIRST_DELAY_MS = 15_000L
    private const val INTERVAL_MS = 10 * 60 * 1000L
    private const val PREFS = "auto_import_state"
    private const val KEY_IGNORED = "ignored_paths_v1"
    private const val KEY_ASSIGNED = "assigned_paths_v1"
    private const val KEY_LOCAL_HIDDEN = "local_group_hidden_v1"

    private fun prefs() = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 书被用户移出书架且保留原文件时调用，下次扫描不再导回。 */
    fun ignoreBookUrl(bookUrl: String) {
        val path = normalizeToFilePath(bookUrl) ?: return
        runCatching {
            val p = prefs()
            val ignored = p.getStringSet(KEY_IGNORED, emptySet()).orEmpty().toMutableSet()
            if (ignored.add(path)) {
                p.edit().putStringSet(KEY_IGNORED, ignored).apply()
            }
        }
    }

    /** 把 bookUrl（file:///…、file:/…、纯路径）规范成真实文件路径；无法识别返回 null。 */
    fun normalizeToFilePath(bookUrl: String?): String? {
        val raw = bookUrl?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val path = when {
            raw.startsWith("file://") -> runCatching { Uri.parse(raw).path }.getOrNull()
            raw.startsWith("file:") -> raw.removePrefix("file:")
            raw.startsWith("/") -> raw
            else -> null
        } ?: return null
        return runCatching { File(path).canonicalPath }.getOrDefault(path)
    }

    suspend fun startLoop() {
        delay(FIRST_DELAY_MS)
        while (true) {
            runCatching { scanOnce() }.onFailure {
                AppLog.put("AutoImport scanOnce异常: ${it.localizedMessage}")
            }
            delay(INTERVAL_MS)
        }
    }

    private suspend fun scanOnce() = withContext(IO) {
        val root = File(SCAN_ROOT)
        if (!root.exists() || !root.isDirectory) return@withContext

        val p = prefs()
        val ignored = p.getStringSet(KEY_IGNORED, emptySet()).orEmpty().toMutableSet()
        val assigned = p.getStringSet(KEY_ASSIGNED, emptySet()).orEmpty().toMutableSet()

        // canonicalPath -> 「一级·二级」组名；同一个真实文件只会出现一次（/sdcard 与 /storage/emulated/0 是同一目录）
        val pathGroup = LinkedHashMap<String, String>()
        val channelNames = LinkedHashSet<String>()
        // 只认固定的五个频道目录：起点 / 番茄 / 刺猬猫 / 飞卢 / 非起点
        val channels = LocalFolderGroups.CHANNELS.map { File(root, it) }.filter { it.isDirectory }
        for (channel in channels) {
            val cats = channel.listFiles()?.filter { it.isDirectory } ?: continue
            for (cat in cats) {
                val groupName = "${channel.name}·${cat.name}"
                cat.listFiles()?.forEach { f ->
                    if (f.isFile && f.name.endsWith(".epub", true)) {
                        val canon = runCatching { f.canonicalPath }.getOrDefault(f.absolutePath)
                        if (canon in ignored) return@forEach
                        pathGroup[canon] = groupName
                        channelNames.add(channel.name)
                    }
                }
            }
        }
        AppLog.put("AutoImport 扫描到 ${pathGroup.size} 本, ${pathGroup.values.distinct().size} 个分类, ${channelNames.size} 个频道")
        if (pathGroup.isEmpty()) return@withContext

        // 书架上已有的本地书（含旧版用 /sdcard 路径导入的重复记录）-> canonical 路径集合
        val existingPaths = HashSet<String>()
        val existingByPath = HashMap<String, io.legado.app.data.entities.Book>()
        runCatching {
            val urls = appDb.bookDao.getLocalBookUrls()
            for (u in urls) {
                val path = normalizeToFilePath(u) ?: continue
                existingPaths.add(path)
                val book = appDb.bookDao.getBook(u)
                if (book != null) existingByPath.putIfAbsent(path, book)
            }
        }.onFailure { AppLog.put("AutoImport 读取本地书异常: ${it.localizedMessage}") }

        // 用户手动重新导入过的文件：解除忽略，恢复正常
        if (ignored.removeAll(existingPaths)) {
            p.edit().putStringSet(KEY_IGNORED, ignored).apply()
        }

        val fresh = pathGroup.keys.filter { it !in existingPaths }
        AppLog.put("AutoImport 新书=${fresh.size}")
        if (fresh.isNotEmpty()) {
            runCatching { LocalBook.importFiles(fresh.map { File(it).toUri() }) }
                .onFailure { AppLog.put("AutoImport 导入异常: ${it.localizedMessage}") }
            // 导入后重新取一次记录，供下面打组
            runCatching {
                for (u in appDb.bookDao.getLocalBookUrls()) {
                    val path = normalizeToFilePath(u) ?: continue
                    if (path in pathGroup && path !in existingByPath) {
                        appDb.bookDao.getBook(u)?.let { existingByPath[path] = it }
                    }
                }
            }
        }

        // 频道根组 / 题材分类组统一由 LocalFolderGroups 按文件夹结构同步（固定五个频道 + 全部子文件夹）
        runCatching { LocalFolderGroups.sync() }
            .onFailure { AppLog.put("AutoImport 同步分组异常: ${it.javaClass.simpleName} ${it.localizedMessage}") }

        // 逐本打组：只处理还没被自动打过组的书，避免覆盖用户「移至分组」的结果
        runCatching {
            val catBit = HashMap<String, Long>()
            val chBit = HashMap<String, Long>()
            for (g in appDb.bookGroupDao.all) {
                if (g.groupId <= 0) continue
                if (g.groupName.contains('·')) catBit[g.groupName] = g.groupId
                else chBit[g.groupName] = g.groupId
            }
            var assignedChanged = false
            for ((path, name) in pathGroup) {
                if (path in assigned) continue
                val book = existingByPath[path] ?: continue
                var mask = book.group
                catBit[name]?.let { mask = mask or it }
                val ch = name.substringBefore('·', "")
                chBit[ch]?.let { mask = mask or it }
                if (mask != book.group) {
                    book.group = mask
                    appDb.bookDao.update(book)
                }
                assigned.add(path)
                assignedChanged = true
            }
            if (assignedChanged) {
                p.edit().putStringSet(KEY_ASSIGNED, assigned).apply()
            }
        }.onFailure { AppLog.put("AutoImport 书籍打位异常: ${it.javaClass.simpleName} ${it.localizedMessage}") }
        AppLog.put("AutoImport 完成")
    }
}
