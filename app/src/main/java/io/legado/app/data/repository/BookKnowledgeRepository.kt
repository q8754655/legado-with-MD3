package io.legado.app.data.repository

import io.legado.app.data.dao.BookKnowledgeDao
import io.legado.app.data.entities.BookCharacterEvent
import io.legado.app.data.entities.BookCharacterProfile
import io.legado.app.data.entities.BookCharacterRelation
import io.legado.app.data.entities.BookKnowledgeEntry
import io.legado.app.data.entities.BookOutlineNode
import io.legado.app.domain.gateway.BookKnowledgeGateway
import io.legado.app.help.config.AppConfigStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class BookKnowledgeRepository(
    private val dao: BookKnowledgeDao,
) : BookKnowledgeGateway {

    override suspend fun searchCharacterProfiles(
        bookUrl: String,
        query: String,
        limit: Int,
    ): List<BookCharacterProfile> = withContext(Dispatchers.IO) {
        dao.searchCharacterProfiles(bookUrl, query.trim(), limit.coerceIn(1, 30))
    }

    override suspend fun getCharacterProfiles(
        bookUrl: String,
        limit: Int,
    ): List<BookCharacterProfile> = withContext(Dispatchers.IO) {
        // 上限只用来兜住「调用方传了个没边界的数」：夹到 80 会把调用方明确要的量悄悄砍掉
        // （本书人物配音、人物列表、事记与关系图都按 120~500 要人），列出来的人比库里实际少。
        dao.getCharacterProfiles(bookUrl, limit.coerceIn(1, MAX_CHARACTER_PROFILES))
    }

    override suspend fun getCharacterProfile(
        bookUrl: String,
        idOrName: String,
    ): BookCharacterProfile? = withContext(Dispatchers.IO) {
        dao.getCharacterProfile(bookUrl, idOrName.trim())
    }

    override suspend fun getCharacterEvents(
        bookUrl: String,
        characterId: String?,
        maxChapterIndex: Int?,
        limit: Int,
    ): List<BookCharacterEvent> = withContext(Dispatchers.IO) {
        dao.getCharacterEvents(bookUrl, characterId, maxChapterIndex, limit.coerceIn(1, 80))
    }

    override suspend fun getCharacterRelations(
        bookUrl: String,
        characterId: String,
        limit: Int,
    ): List<BookCharacterRelation> = withContext(Dispatchers.IO) {
        dao.getCharacterRelations(bookUrl, characterId, limit.coerceIn(1, 80))
    }

    override suspend fun getBookCharacterRelations(
        bookUrl: String,
        limit: Int,
    ): List<BookCharacterRelation> = withContext(Dispatchers.IO) {
        dao.getBookCharacterRelations(bookUrl, limit.coerceIn(1, 200))
    }

    override suspend fun searchKnowledgeEntries(
        bookUrl: String,
        query: String,
        type: String?,
        chapterIndex: Int?,
        limit: Int,
    ): List<BookKnowledgeEntry> = withContext(Dispatchers.IO) {
        dao.searchKnowledgeEntries(
            bookUrl = bookUrl,
            query = query.trim(),
            type = type?.trim()?.takeIf { it.isNotBlank() },
            chapterIndex = chapterIndex,
            limit = limit.coerceIn(1, 80),
        )
    }

    override suspend fun getOutlineNodes(
        bookUrl: String,
        chapterIndex: Int?,
        nodeType: String?,
        limit: Int,
    ): List<BookOutlineNode> = withContext(Dispatchers.IO) {
        dao.getOutlineNodes(
            bookUrl = bookUrl,
            chapterIndex = chapterIndex,
            nodeType = nodeType?.trim()?.takeIf { it.isNotBlank() },
            limit = limit.coerceIn(1, 80),
        )
    }

    override suspend fun upsertCharacterProfile(profile: BookCharacterProfile) =
        withContext(Dispatchers.IO) {
            dao.upsertCharacterProfile(profile)
        }

    override suspend fun upsertCharacterEvent(event: BookCharacterEvent) =
        withContext(Dispatchers.IO) {
            dao.upsertCharacterEvent(event)
        }

    override suspend fun upsertCharacterRelation(relation: BookCharacterRelation) =
        withContext(Dispatchers.IO) {
            dao.upsertCharacterRelation(relation)
        }

    override suspend fun upsertKnowledgeEntry(entry: BookKnowledgeEntry) =
        withContext(Dispatchers.IO) {
            dao.upsertKnowledgeEntry(entry)
        }

    override suspend fun upsertOutlineNode(node: BookOutlineNode) = withContext(Dispatchers.IO) {
        dao.upsertOutlineNode(node)
    }

    override suspend fun hasQidianAutoImportTried(bookUrl: String): Boolean =
        withContext(Dispatchers.IO) {
            val key = bookUrl.trim()
            key.isNotEmpty() && AppConfigStore.getStringSet(KEY_QIDIAN_AUTO_TRY).orEmpty().contains(key)
        }

    override suspend fun markQidianAutoImportTried(bookUrl: String) {
        withContext(Dispatchers.IO) {
            val key = bookUrl.trim()
            if (key.isEmpty()) return@withContext
            val old = AppConfigStore.getStringSet(KEY_QIDIAN_AUTO_TRY).orEmpty()
            if (key in old) return@withContext
            val next = (old.toList() + key).takeLast(MAX_QIDIAN_AUTO_TRY_RECORDS).toSet()
            AppConfigStore.putStringSet(KEY_QIDIAN_AUTO_TRY, next)
        }
    }

    override suspend fun getQidianBookId(bookUrl: String): String? =
        withContext(Dispatchers.IO) {
            val key = bookUrl.trim()
            if (key.isEmpty()) return@withContext null
            val prefix = "$key\u0000"
            AppConfigStore.getStringSet(KEY_QIDIAN_BOOK_IDS).orEmpty()
                .firstOrNull { it.startsWith(prefix) }
                ?.substring(prefix.length)
        }

    override suspend fun putQidianBookId(bookUrl: String, bookId: String) {
        withContext(Dispatchers.IO) {
            val key = bookUrl.trim()
            if (key.isEmpty()) return@withContext
            val prefix = "$key\u0000"
            val old = AppConfigStore.getStringSet(KEY_QIDIAN_BOOK_IDS).orEmpty()
            val next = (old.filterNot { it.startsWith(prefix) } + (prefix + bookId.trim()))
                .takeLast(MAX_QIDIAN_BOOK_ID_RECORDS)
                .toSet()
            AppConfigStore.putStringSet(KEY_QIDIAN_BOOK_IDS, next)
        }
    }

    override suspend fun deleteCharacterProfile(
        bookUrl: String,
        characterId: String,
        deleteRelations: Boolean,
        deleteEvents: Boolean,
    ) = withContext(Dispatchers.IO) {
        dao.deleteCharacterProfile(bookUrl, characterId)
        if (deleteRelations) dao.deleteRelationsForCharacter(characterId)
        if (deleteEvents) dao.deleteEventsForCharacter(bookUrl, characterId)
    }

    override suspend fun deleteCharacterRelation(relationId: String) = withContext(Dispatchers.IO) {
        dao.deleteCharacterRelation(relationId)
    }

    override suspend fun deleteKnowledgeEntry(entryId: String) = withContext(Dispatchers.IO) {
        dao.deleteKnowledgeEntry(entryId)
    }

    companion object {
        /** 一本书的人物档案读取上限：与 `appDb.bookKnowledgeDao.getCharacterProfiles(bookUrl, 500)` 那批调用方同一口径。 */
        const val MAX_CHARACTER_PROFILES = 500
        private const val KEY_QIDIAN_AUTO_TRY = "qidian_role_auto_try"
        private const val MAX_QIDIAN_AUTO_TRY_RECORDS = 400
        private const val KEY_QIDIAN_BOOK_IDS = "qidian_role_book_ids"
        private const val MAX_QIDIAN_BOOK_ID_RECORDS = 400
    }
}
