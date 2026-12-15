package io.legado.app.help.autoimport

import androidx.core.net.toUri
import io.legado.app.data.appDb
import io.legado.app.data.entities.BookGroup
import io.legado.app.model.localBook.LocalBook
import io.legado.app.constant.AppLog
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 自动导入 + 按小说文件夹结构自动建书架分组（MD3 位掩码版）。
 *
 * 目录规则（动态，不写死任何频道名）：
 *   /storage/emulated/0/小说/一级/二级/ 下的 .epub 文件
 * 每建一个 一级/二级 目录组合，就自动建一个名为「一级·二级」的分组；
 * 一级文件夹本身也建一个同名分组（频道组）。
 * 新建文件夹 -> 下一次扫描（10 分钟内）自动出现对应分类，无需改代码。
 */
object AutoImport {

    private val scanDirs = listOf("/storage/emulated/0/小说", "/sdcard/小说")
    private const val FIRST_DELAY_MS = 15_000L
    private const val INTERVAL_MS = 10 * 60 * 1000L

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
        // path -> 「一级·二级」组名
        val pathGroup = LinkedHashMap<String, String>()
        // 一级频道名 -> 该频道下的 epub 路径
        val channelPaths = LinkedHashMap<String, MutableList<String>>()
        for (dir in scanDirs) {
            val root = File(dir)
            if (!root.exists() || !root.isDirectory) continue
            val channels = root.listFiles()?.filter { it.isDirectory } ?: continue
            for (channel in channels) {
                val cats = channel.listFiles()?.filter { it.isDirectory } ?: continue
                for (cat in cats) {
                    val groupName = "${channel.name}·${cat.name}"
                    cat.listFiles()?.forEach { f ->
                        if (f.isFile && f.name.endsWith(".epub", true)) {
                            pathGroup[f.absolutePath] = groupName
                            channelPaths.getOrPut(channel.name) { mutableListOf() }.add(f.absolutePath)
                        }
                    }
                }
            }
        }
        AppLog.put("AutoImport 扫描到 ${pathGroup.size} 本, ${pathGroup.values.distinct().size} 个分类, ${channelPaths.size} 个频道")
        if (pathGroup.isEmpty()) return@withContext

        // 去重：MD3 BookDao 用 has(bookUrl) 逐本判断（兼容 file:// 变体）
        val fresh = pathGroup.keys.filter { path ->
            !appDb.bookDao.has(path) && !appDb.bookDao.has("file://$path") && !appDb.bookDao.has("file:$path")
        }
        AppLog.put("AutoImport 新书=${fresh.size}")
        if (fresh.isNotEmpty()) {
            runCatching { LocalBook.importFiles(fresh.map { File(it).toUri() }) }
                .onFailure { AppLog.put("AutoImport 导入异常: ${it.localizedMessage}") }
        }

        runCatching {
            val groupDao = appDb.bookGroupDao
            // 隐藏内置「本地」组
            groupDao.getByID(BookGroup.IdLocal)?.let { local ->
                if (local.show) {
                    local.show = false
                    groupDao.update(local)
                }
            }
            var idx = 0
            // 建一级频道组
            for ((channel, _) in channelPaths) {
                var group = groupDao.getByName(channel)
                if (group == null && groupDao.canAddGroup) {
                    val gid = groupDao.getUnusedId()
                    group = BookGroup(groupId = gid, groupName = channel, order = -20 + idx, bookSort = 3, show = true)
                    groupDao.insert(group)
                    AppLog.put("AutoImport 建频道组: $channel id=$gid")
                }
                idx++
            }
            // 建二级分类组（一级·二级）
            val byGroup = LinkedHashMap<String, MutableList<String>>()
            for ((path, g) in pathGroup) byGroup.getOrPut(g) { mutableListOf() }.add(path)
            for ((name, _) in byGroup) {
                var group = groupDao.getByName(name)
                if (group == null && groupDao.canAddGroup) {
                    val gid = groupDao.getUnusedId()
                    group = BookGroup(groupId = gid, groupName = name, order = groupDao.maxOrder + 1)
                    groupDao.insert(group)
                    AppLog.put("AutoImport 建分类组: $name id=$gid")
                }
                group?.let { g ->
                    g.show = true
                    g.bookSort = 3
                    groupDao.update(g)
                }
            }
        }.onFailure { AppLog.put("AutoImport 打组异常: ${it.javaClass.simpleName} ${it.localizedMessage}") }

        // 逐本打组：MD3 的 book.group 是位掩码，取当前值 or 目标位后写回
        runCatching {
            // 路径 -> 分类组位；频道名 -> 频道组位
            val catBit = HashMap<String, Long>()
            val chBit = HashMap<String, Long>()
            for (g in appDb.bookGroupDao.all) {
                if (g.groupId <= 0) continue
                if (g.groupName.contains('·')) catBit[g.groupName] = g.groupId
                else chBit[g.groupName] = g.groupId
            }
            for ((path, name) in pathGroup) {
                val bits = mutableListOf<Long>()
                catBit[name]?.let { bits.add(it) }
                val ch = name.substringBefore('·', "")
                chBit[ch]?.let { bits.add(it) }
                if (bits.isEmpty()) continue
                val book = appDb.bookDao.getBook(path)
                    ?: appDb.bookDao.getBook("file://$path")
                    ?: appDb.bookDao.getBook("file:$path")
                    ?: continue
                var mask = book.group
                bits.forEach { mask = mask or it }
                if (mask != book.group) {
                    book.group = mask
                    appDb.bookDao.update(book)
                }
            }
        }.onFailure { AppLog.put("AutoImport 书籍打位异常: ${it.javaClass.simpleName} ${it.localizedMessage}") }
        AppLog.put("AutoImport 完成")
    }
}
