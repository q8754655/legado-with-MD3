package io.legado.app.help.autoimport

import android.content.Context
import io.legado.app.constant.AppLog
import io.legado.app.data.appDb
import io.legado.app.data.entities.BookGroup
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.withContext
import splitties.init.appCtx
import java.io.File

/**
 * 本地小说文件夹 -> 书架频道 / 题材分组（自动识别文件夹）。
 *
 * 目录结构：/storage/emulated/0/小说/<频道>/<题材>/ 下的 .epub 文件
 * - 一级频道固定为 起点 / 番茄 / 刺猬猫 / 飞卢 / 非起点：不论本地有没有对应文件夹都会建好频道分组；
 * - 二级题材 = 频道文件夹下的全部子文件夹（不要求里面有书，有几个子文件夹就有几个题材分类）；
 * - 频道下已经不存在的旧分类分组会被清理；用户在分组管理里删掉的分类名记入忽略表，下次不再自动建回；
 * - 内置「本地」分组固定隐藏，不再出现在书架频道条和分组管理的一级列表里。
 */
object LocalFolderGroups {

    const val SCAN_ROOT = "/storage/emulated/0/小说"

    /** 一级频道（顺序即默认展示顺序）。 */
    val CHANNELS = listOf("起点", "番茄", "刺猬猫", "飞卢", "非起点")

    private const val PREFS = "auto_import_state"
    private const val KEY_IGNORED_PREFIX = "ignored_cat_folders_v1|"

    /**
     * 是否属于文件夹驱动的频道：五个固定频道根组（起点/番茄/刺猬猫/飞卢/非起点）
     * 或它们的「频道·题材」分类组。
     * 这些分组始终在书架频道条/题材层展示，不能被「隐藏空分组」过滤掉。
     */
    fun isManagedGroupName(name: String): Boolean =
        name in CHANNELS || CHANNELS.any { name.startsWith("$it·") }

    private fun prefs() = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun channelDir(channel: String): File = File(SCAN_ROOT, channel)

    fun categoryDir(channel: String, category: String): File = File(channelDir(channel), category)

    /** 频道文件夹下的全部子文件夹名（按名称排序）。目录不存在或不可读时返回空列表。 */
    fun categoryFolders(channel: String): List<String> {
        val dir = channelDir(channel)
        if (!dir.isDirectory || !dir.canRead()) return emptyList()
        val files = dir.listFiles() ?: return emptyList()
        return files.filter { it.isDirectory && !it.name.startsWith(".") }
            .map { it.name }
            .sorted()
    }

    private fun ignoredOf(channel: String): MutableSet<String> =
        prefs().getStringSet(KEY_IGNORED_PREFIX + channel, emptySet()).orEmpty().toMutableSet()

    private fun saveIgnored(channel: String, set: Set<String>) {
        prefs().edit().putStringSet(KEY_IGNORED_PREFIX + channel, set).apply()
    }

    /** 分组管理里删除某个题材分类时调用：只记忽略，不删本地文件，下次同步不再自动建回。 */
    fun ignoreCategory(channel: String, category: String) {
        if (channel !in CHANNELS) return
        val name = category.trim()
        if (name.isEmpty()) return
        val set = ignoredOf(channel)
        if (set.add(name)) saveIgnored(channel, set)
    }

    private fun validCategoryName(name: String): Boolean =
        name.isNotEmpty() && name.none { it == '/' || it == '\\' || it == ':' || it == '·' }

    /** 在频道目录下新建题材文件夹（分组管理「新建分类」用）。成功返回 true。 */
    fun createCategoryFolder(channel: String, category: String): Boolean {
        if (channel !in CHANNELS) return false
        val name = category.trim()
        if (!validCategoryName(name)) return false
        val dir = categoryDir(channel, name)
        val ok = if (dir.exists()) dir.isDirectory else dir.mkdirs()
        if (ok) {
            val set = ignoredOf(channel)
            if (set.remove(name)) saveIgnored(channel, set)
        }
        return ok
    }

    /** 题材分类改名：把频道下的旧文件夹改成新名字（旧文件夹不存在时直接新建）。成功返回 true。 */
    fun renameCategoryFolder(channel: String, oldName: String, newName: String): Boolean {
        if (channel !in CHANNELS) return false
        val from = oldName.trim()
        val to = newName.trim()
        if (!validCategoryName(to)) return false
        if (from == to) return true
        val src = categoryDir(channel, from)
        val dst = categoryDir(channel, to)
        if (dst.exists() && src != dst) return false
        if (src.exists()) {
            if (!src.renameTo(dst)) return false
        } else if (!dst.mkdirs() && !dst.isDirectory) {
            return false
        }
        val set = ignoredOf(channel)
        var changed = set.remove(from)
        if (set.remove(to)) changed = true
        if (changed) saveIgnored(channel, set)
        return true
    }

    /**
     * 扫描本地小说文件夹并同步书架分组：
     * 固定频道根组（缺则建） + 频道子文件夹对应的「频道·题材」分类组（缺则建、失效则清）。
     */
    suspend fun sync() = withContext(IO) {
        runCatching {
            val groupDao = appDb.bookGroupDao
            // 1) 「本地」不再作为频道出现（内置「本地」分组只隐藏，不删除）
            groupDao.getByID(BookGroup.IdLocal)?.let { local ->
                if (local.show) groupDao.update(local.copy(show = false))
            }
            var orderCursor = groupDao.maxOrder.coerceAtLeast(0) + 1
            // 2) 五个固定频道根组：没有就建
            for (channel in CHANNELS) {
                if (groupDao.getByName(channel) == null && groupDao.canAddGroup) {
                    val gid = groupDao.getUnusedId()
                    groupDao.insert(
                        BookGroup(
                            groupId = gid,
                            groupName = channel,
                            order = orderCursor++,
                            bookSort = 3,
                            show = true,
                        )
                    )
                    AppLog.put("LocalFolderGroups 建频道组: $channel id=$gid")
                }
            }
            // 3) 频道目录下的子文件夹 -> 题材分类
            val scanRoot = File(SCAN_ROOT)
            if (!scanRoot.isDirectory) {
                // 根目录本身不可用（未挂载/无权限）：整体跳过，避免误删所有分类
                AppLog.put("LocalFolderGroups 跳过分类同步: 根目录不可用")
            } else {
                for (channel in CHANNELS) {
                    val dir = channelDir(channel)
                    // 根目录正常但频道文件夹不存在（被删掉/还没建）：视为 0 个子文件夹，清理该频道旧分类
                    val folders = if (dir.isDirectory && dir.canRead()) categoryFolders(channel) else emptyList()
                    val ignored = ignoredOf(channel)
                    val staleIgnored = ignored.filter { it !in folders }
                    if (staleIgnored.isNotEmpty()) {
                        ignored.removeAll(staleIgnored.toSet())
                        saveIgnored(channel, ignored)
                    }
                    val wanted = folders.filter { it !in ignored }
                    val existing = groupDao.all.filter {
                        it.groupId > 0 && it.groupName.startsWith("$channel·")
                    }
                    val existingCats = existing.map { it.groupName.removePrefix("$channel·") }.toSet()
                    for (cat in wanted) {
                        if (cat !in existingCats && groupDao.canAddGroup) {
                            val gid = groupDao.getUnusedId()
                            groupDao.insert(
                                BookGroup(
                                    groupId = gid,
                                    groupName = "$channel·$cat",
                                    order = orderCursor++,
                                    bookSort = 3,
                                    show = true,
                                )
                            )
                            AppLog.put("LocalFolderGroups 建分类组: $channel·$cat id=$gid")
                        }
                    }
                    val stale = existing.filter { it.groupName.removePrefix("$channel·") !in wanted }
                    if (stale.isNotEmpty()) {
                        groupDao.delete(*stale.toTypedArray())
                        AppLog.put("LocalFolderGroups 清理分类组: ${stale.joinToString { it.groupName }}")
                    }
                }
            }
        }.onFailure {
            AppLog.put("LocalFolderGroups 同步异常: ${it.javaClass.simpleName} ${it.localizedMessage}")
        }
    }
}
