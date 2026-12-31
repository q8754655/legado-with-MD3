package io.legado.app.domain.usecase

import android.util.Log
import io.legado.app.data.entities.Book
import io.legado.app.help.book.isLocal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext

/**
 * M1 边读边总结的触发桥：阅读器每翻一章调一次 [onChapterOpened]。
 * 后台静默执行（同一章不重复触发；用例内部有全局互斥，不会并发重跑）。
 */
object BookArchiveAuto {

    private const val TAG = "WBArchive"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var lastKey: String? = null

    fun onChapterOpened(book: Book?, chapterIndex: Int) {
        val b = book ?: return
        if (!b.isLocal) return
        val key = b.bookUrl + "#" + chapterIndex
        if (key == lastKey) return
        lastKey = key
        val readChapter = chapterIndex + 1
        scope.launch {
            runCatching {
                val useCase = GlobalContext.get().get<GenerateBookArchiveUseCase>()
                useCase.autoExtend(b, readChapter)
            }.onFailure {
                Log.w(TAG, "autoExtend error: ${it.message}")
            }
        }
    }
}
