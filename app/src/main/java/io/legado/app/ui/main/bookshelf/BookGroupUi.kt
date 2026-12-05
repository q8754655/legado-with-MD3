package io.legado.app.ui.main.bookshelf

import androidx.compose.runtime.Stable
import io.legado.app.data.entities.BookGroup

@Stable
data class BookGroupUi(
    val groupId: Long,
    val groupName: String,
    /** 文件夹卡片短名：分类组「频道·分类」只显示分类；频道组含不出 · 时显示原名 */
    val displayName: String get() = groupName.substringAfter('·', groupName),
    val cover: String?,
    val order: Int,
    val enableRefresh: Boolean,
    val show: Boolean,
    val bookSort: Int,
    val isPrivate: Boolean
)

fun BookGroup.toBookGroupUi() = BookGroupUi(
    groupId = groupId,
    groupName = groupName,
    cover = cover,
    order = order,
    enableRefresh = enableRefresh,
    show = show,
    bookSort = bookSort,
    isPrivate = isPrivate
)
