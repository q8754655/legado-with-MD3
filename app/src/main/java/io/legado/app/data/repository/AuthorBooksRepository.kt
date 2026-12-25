package io.legado.app.data.repository

import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import kotlinx.coroutines.flow.Flow

/** 作者作品页的数据入口，避免 UI 层直连 DAO（架构护栏要求）。 */
class AuthorBooksRepository {
    fun flowByAuthor(author: String): Flow<List<Book>> = appDb.bookDao.flowByAuthor(author)
}
