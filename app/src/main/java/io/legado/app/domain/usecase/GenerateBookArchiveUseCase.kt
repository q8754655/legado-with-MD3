package io.legado.app.domain.usecase

import android.util.Log
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.legado.app.data.entities.AiArtifact
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.repository.BookRepository
import io.legado.app.domain.gateway.AiArtifactGateway
import io.legado.app.domain.gateway.AiProfileGateway
import io.legado.app.domain.gateway.AiTextGateway
import io.legado.app.domain.model.AiGenerateRequest
import io.legado.app.domain.model.AiMessage
import io.legado.app.domain.model.AiMessageRole
import io.legado.app.domain.model.AiTaskPresetConfig
import io.legado.app.domain.model.AiTaskType
import io.legado.app.domain.model.ArchiveCharacter
import io.legado.app.domain.model.ArchiveDelta
import io.legado.app.domain.model.ArchiveEvent
import io.legado.app.domain.model.ArchivePalette
import io.legado.app.domain.model.ArchiveRelation
import io.legado.app.domain.model.ArchiveStage
import io.legado.app.domain.model.ArchiveTheme
import io.legado.app.domain.model.BookArchive
import io.legado.app.domain.model.CoverPalette
import io.legado.app.domain.model.DeltaChange
import io.legado.app.domain.model.DeltaIntro
import io.legado.app.domain.model.DeltaRel
import io.legado.app.domain.model.ItemState
import io.legado.app.domain.model.RelChange
import io.legado.app.domain.model.StageState
import io.legado.app.domain.model.TechState
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.ContentProcessor
import io.legado.app.help.book.isLocal
import io.legado.app.utils.MD5Utils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * 伴读档案（边读边总结）用例 —— 机制 M1 + 阶段划分 J4（卷界 → AI 弧信号 → 硬边界 20/80 章）。
 *
 * 流程：
 *  1. 本地书按每 10 章切一块；每块让 AI 抽「事件 / 人物变化(境界·功法·物品) / 关系变化 / 新人物 / 弧信号」→ 存 delta（断点续跑）
 *  2. 全部 delta 在代码层折叠出档案：阶段、人物（L2 核心/L1 重点/L0 其他）、关系、时间线、配色
 *  3. 阅读器每翻一章回调 [autoExtend]：已读满一块就后台把这一块分析掉（边读边总结）
 *
 * 存储复用 ai_artifacts：块 delta（archive_delta / chapterIndex=块序）+ 档案终稿（archive_final）。
 */
class GenerateBookArchiveUseCase(
    private val aiProfileGateway: AiProfileGateway,
    private val aiTextGateway: AiTextGateway,
    private val aiArtifactGateway: AiArtifactGateway,
    private val bookRepository: BookRepository,
) {

    data class Progress(
        val stage: String,
        val done: Int = 0,
        val total: Int = 0,
    )

    /** 读取已缓存档案；没有或解析失败返回 null。 */
    suspend fun loadCached(bookUrl: String): BookArchive? {
        val arts = runCatching {
            aiArtifactGateway.observeBookArtifacts(bookUrl, TASK_FINAL).first()
        }.getOrNull().orEmpty()
            .filter { it.status == AiArtifact.STATUS_SUCCESS && !it.output.isNullOrBlank() }
        val latest = arts.maxByOrNull { it.updatedAt }
        if (latest != null && latest.promptHash == AGG_VERSION) {
            runCatching { BookArchive.fromJson(latest.output.orEmpty()) }.getOrNull()?.let { return it }
        }
        // 块缓存（archive_delta）还在：离线重聚合一次，让新的阶段划分/配色/主题色逻辑对旧档案立即生效，不调 AI
        val rebuilt = runCatching { reaggregate(bookUrl) }.getOrNull()
        if (rebuilt != null) return rebuilt
        return latest?.let { runCatching { BookArchive.fromJson(it.output.orEmpty()) }.getOrNull() }
    }

    /** 仅用已缓存的块 delta 重新折叠整档（不调 AI）。 */
    private suspend fun reaggregate(bookUrl: String): BookArchive? = withContext(Dispatchers.IO) {
        val book = bookRepository.getBook(bookUrl) ?: return@withContext null
        if (!book.isLocal) return@withContext null
        val allChapters = bookRepository.getChapters(bookUrl).sortedBy { it.index }
        val chapters = allChapters.filter { !it.isVolume }
        if (chapters.isEmpty()) return@withContext null
        val cached = loadDeltaCache(bookUrl)
        if (cached.isEmpty()) return@withContext null
        val deltas = cached.values.map { it.second }.sortedBy { it.from }
        val volBreaks = allChapters.filter { it.isVolume }.map { it.index }.toSet()
        val archive = buildArchive(deltas, chapters.size, volBreaks, bookUrl, coverHueOf(book))
        persistFinal(bookUrl, "reaggregate", archive)
        Log.i(TAG, "reaggregate analyzedTo=${archive.analyzedTo}/${chapters.size} stages=${archive.stages.size} hue=${archive.theme.hue} src=${archive.theme.source} mode=${archive.theme.mode}")
        archive
    }

    private fun coverHueOf(book: Book): Int? =
        runCatching { CoverPalette.coverHue(book) }.getOrNull()

    /**
     * 生成 / 增量更新档案。
     * @param upTo 分析到第几章（含）；默认整本。只会处理「整块已覆盖」的块，不足一块时至少处理第一块。
     * @param force true = 忽略块缓存重新抽取（重新生成）。
     */
    suspend fun generate(
        book: Book,
        upTo: Int = Int.MAX_VALUE,
        force: Boolean = false,
        forceRange: IntRange? = null,
        onProgress: (Progress) -> Unit = {},
    ): BookArchive = generateMutex.withLock {
        generateLocked(book, upTo, force, forceRange, onProgress)
    }

    /** @param forceRange 只强制重抽与该章节区间有交集的块（「重分析本阶段」），其余块仍吃缓存。 */
    private suspend fun generateLocked(
        book: Book,
        upTo: Int,
        force: Boolean,
        forceRange: IntRange?,
        onProgress: (Progress) -> Unit,
    ): BookArchive = withContext(Dispatchers.IO) {
        if (!book.isLocal) error("伴读档案仅支持本地 EPUB / TXT 书籍")
        val preset = resolvePreset()
            ?: error("还没有配置 AI 模型，请先在「AI 设置」中添加文本模型并设为默认")
        val allChapters = bookRepository.getChapters(book.bookUrl).sortedBy { it.index }
        val chapters = allChapters.filter { !it.isVolume }
        if (chapters.isEmpty()) error("这本书还没有解析出章节，请先打开一次书籍刷新目录后再试")
        val totalCh = chapters.size
        val blocks = buildBlocks(chapters)
        val volBreaks = allChapters.filter { it.isVolume }.map { it.index }.toSet()

        val targets: List<Block> = if (upTo >= Int.MAX_VALUE) blocks
        else blocks.filter { it.to <= upTo }.ifEmpty { listOf(blocks.first()) }

        val cached = loadDeltaCache(book.bookUrl)
        val deltas = ConcurrentHashMap<Int, ArchiveDelta>()
        blocks.forEach { b -> cached[b.order]?.let { deltas[b.order] = it.second } }

        onProgress(Progress("正在读取章节正文…", 0, targets.size))
        var readCount = 0
        targets.forEach { b ->
            readBlockText(book, b)
            readCount++
            if (readCount % 2 == 0 || readCount == targets.size) {
                onProgress(Progress("正在读取章节正文…", readCount, targets.size))
            }
        }

        val readable = targets.filter { it.text.isNotBlank() }
        if (readable.isEmpty()) {
            error("读取不到《${book.name}》的正文：书籍文件的访问权限可能已失效，请先打开这本书，按提示重新授权书籍所在文件夹后再试")
        }
        // 预览残章（每章只有几十字，或正文只有「本章内容暂不可用」占位）：整块正文过短 / 过半章节没有实质正文
        // → 不调 AI，直接记为「已跳过」的空 delta
        val shortBlocks = readable.filter { b ->
            b.text.length < MIN_BLOCK_CHARS || b.realChapters * 2 < b.chapters.size
        }
        val shortOrders = shortBlocks.map { it.order }.toSet()
        shortBlocks.forEach { b ->
            val d = ArchiveDelta(from = b.from, to = b.to, skipped = true)
            deltas[b.order] = d
            runCatching { persistDelta(book.bookUrl, b, preset.model.id, d) }
            Log.i(TAG, "block#${b.order} ${b.from}-${b.to} SKIP 正文过短（${b.text.length} 字，实质章节 ${b.realChapters}/${b.chapters.size}，疑似预览残章），不调 AI")
        }
        val forced = if (forceRange == null) emptySet()
        else readable.filter { b -> b.to >= forceRange.first && b.from <= forceRange.last }.map { it.order }.toSet()
        val todo = readable.filter { b ->
            b.order !in shortOrders && (force || b.order in forced || cached[b.order]?.first != b.hashKey())
        }
        Log.i(TAG, "blocks=${blocks.size} targets=${targets.size} cached=${cached.size} todo=${todo.size} short=${shortBlocks.size} force=$force forceRange=$forceRange readable=${readable.size}")

        val sem = Semaphore(2)
        val doneCount = AtomicInteger(readable.size - todo.size)
        val failedRanges = CopyOnWriteArrayList<String>()
        targets.filter { it.text.isBlank() }.forEach { failedRanges.add("第 ${it.from}–${it.to} 章（读不到正文，请重新授权文件夹）") }
        val lastError = AtomicReference<String?>(null)
        val known = popularNames(deltas.values.toList())

        coroutineScope {
            todo.map { b ->
                async {
                    sem.withPermit {
                        onProgress(Progress("正在分析剧情…（${doneCount.get()}/${readable.size}）", doneCount.get(), readable.size))
                        val delta = extractBlock(preset, book, b, known, lastError)
                        if (delta != null) {
                            deltas[b.order] = delta
                            persistDelta(book.bookUrl, b, preset.model.id, delta)
                            val done = doneCount.incrementAndGet()
                            Log.i(TAG, "block#${b.order} ${b.from}-${b.to} ok ev=${delta.events.size} chg=${delta.changes.size} rel=${delta.rels.size} new=${delta.intros.size} arc=${delta.arcEnd}/${delta.arcName}")
                            onProgress(Progress("正在分析剧情…（$done/${readable.size}）", done, readable.size))
                        } else {
                            failedRanges.add("第 ${b.from}–${b.to} 章")
                            Log.w(TAG, "block#${b.order} ${b.from}-${b.to} FAILED: ${lastError.get()}")
                        }
                    }
                }
            }.forEach { it.await() }
        }

        val ordered = blocks.mapNotNull { deltas[it.order] }.sortedBy { it.from }
        if (ordered.isEmpty()) {
            error("AI 分析失败：${lastError.get()?.takeIf { it.isNotBlank() } ?: "没有返回可用内容"}，请稍后重试")
        }
        val archive = buildArchive(ordered, totalCh, volBreaks, book.bookUrl, coverHueOf(book))
        persistFinal(book.bookUrl, preset.model.id, archive)
        Log.i(TAG, "archive analyzedTo=${archive.analyzedTo}/$totalCh stages=${archive.stages.size} chars=${archive.characters.size} rels=${archive.relations.size} events=${archive.events.size} hero=${archive.theme.protagonist} hue=${archive.theme.hue} sem=${archive.theme.semantic} mode=${archive.theme.mode}")
        if (failedRanges.isNotEmpty()) {
            error("${failedRanges.joinToString("、")}分析失败（${lastError.get()?.takeIf { it.isNotBlank() } ?: "AI 未返回可用内容"}）。已完成的部分已缓存，重试只会补失败的部分。")
        }
        archive
    }

    /**
     * 阅读器翻章回调（M1）：读到足够章节就把已读完的块在后台分析掉。
     * @param readChapter 1-based 章节号（Chapter.index + 1）
     */
    suspend fun autoExtend(book: Book, readChapter: Int): BookArchive? {
        if (!book.isLocal) return null
        if (running.get()) return loadCached(book.bookUrl)
        if (resolvePreset() == null) return null
        running.set(true)
        try {
            val chapters = bookRepository.getChapters(book.bookUrl).filter { !it.isVolume }.sortedBy { it.index }
            if (chapters.isEmpty()) return loadCached(book.bookUrl)
            val blocks = buildBlocks(chapters)
            val target = blocks.filter { it.to <= readChapter }.lastOrNull() ?: return loadCached(book.bookUrl)
            val cached = loadCached(book.bookUrl)
            if (cached != null && cached.analyzedTo >= target.to) return cached
            Log.i(TAG, "autoExtend read=$readChapter target<=${target.to} cachedTo=${cached?.analyzedTo}")
            return runCatching { generate(book, upTo = target.to, force = false) }
                .onFailure { Log.w(TAG, "autoExtend failed: ${it.message}") }
                .getOrNull()
        } finally {
            running.set(false)
        }
    }

    // ---------------------------------------------------------------------
    // 块
    // ---------------------------------------------------------------------

    private data class Block(
        val order: Int,
        val from: Int,
        val to: Int,
        val chapters: List<BookChapter>,
        var text: String = "",
        /** 有实质正文（去占位句/空白后 >= MIN_REAL_CHAPTER_CHARS 字）的章节数 */
        var realChapters: Int = 0,
    ) {
        fun hashKey(): String = MD5Utils.md5Encode("$from-$to\n$text")
    }

    private fun buildBlocks(chapters: List<BookChapter>): List<Block> =
        chapters.chunked(BLOCK_CHAPTERS).mapIndexed { i, group ->
            Block(
                order = i,
                from = group.first().index + 1,
                to = group.last().index + 1,
                chapters = group,
            )
        }

    private suspend fun readBlockText(book: Book, block: Block) {
        if (block.text.isNotEmpty()) return
        var real = 0
        block.text = buildString {
            block.chapters.forEachIndexed { i, ch ->
                val body = readPlainContent(book, ch)
                if (body.isNotBlank()) {
                    if (stripPlaceholder(body).length >= MIN_REAL_CHAPTER_CHARS) real++
                    append("【本段 ${i + 1}】《${ch.title.trim()}》\n")
                    append(body.trim())
                    append("\n\n")
                }
            }
        }.trim()
        block.realChapters = real
    }

    private suspend fun readPlainContent(book: Book, chapter: BookChapter): String {
        var raw = runCatching { BookHelp.getContent(book, chapter) }.getOrNull()
        if (!raw.isNullOrBlank() && isReadFailure(raw)) {
            // 读到的是「获取本地书籍内容失败 / Permission Denial」这类错误文案（多为重装后 SAF 授权丢失被写进章节缓存）：
            // 删掉这份脏缓存重读一次；仍失败就当这一章读不到，绝不把错误文案当正文喂给 AI。
            runCatching { BookHelp.delContent(book, chapter) }
            raw = runCatching { BookHelp.getContent(book, chapter) }.getOrNull()
            if (!raw.isNullOrBlank() && isReadFailure(raw)) return ""
        }
        if (raw.isNullOrBlank()) return ""
        return runCatching {
            ContentProcessor.get(book).getContent(
                book = book,
                chapter = chapter,
                content = raw,
                includeTitle = false,
                useReplace = false,
                chineseConvert = false,
                reSegment = false,
            ).toString()
        }.getOrDefault(raw).trim()
    }

    private fun isReadFailure(raw: String): Boolean =
        raw.contains("获取本地书籍内容失败") ||
            raw.contains("Permission Denial") ||
            raw.contains("requires that you obtain access")

    /** 去掉「本章内容暂不可用」等预览占位句与空白，剩下的才算这一章的实质正文。 */
    private fun stripPlaceholder(body: String): String =
        PLACEHOLDER_REGEX.replace(body, "").replace(Regex("\\s+"), "")

    // ---------------------------------------------------------------------
    // 缓存（ai_artifacts）
    // ---------------------------------------------------------------------

    private suspend fun loadDeltaCache(bookUrl: String): Map<Int, Pair<String, ArchiveDelta>> {
        val list = runCatching {
            aiArtifactGateway.observeBookArtifacts(bookUrl, TASK_DELTA).first()
        }.getOrDefault(emptyList())
        val out = HashMap<Int, Pair<String, ArchiveDelta>>()
        list.filter {
            it.status == AiArtifact.STATUS_SUCCESS && it.chapterIndex != null &&
                !it.output.isNullOrBlank() && it.promptHash == VERSION
        }.sortedBy { it.updatedAt }.forEach { art ->
            val idx = art.chapterIndex ?: return@forEach
            val delta = runCatching { ArchiveDelta.fromJson(art.output.orEmpty()) }.getOrNull() ?: return@forEach
            out[idx] = art.contentHash to delta
        }
        return out
    }

    private suspend fun persistDelta(bookUrl: String, block: Block, modelId: String, delta: ArchiveDelta) {
        val now = System.currentTimeMillis()
        runCatching {
            aiArtifactGateway.upsertArtifact(
                AiArtifact(
                    id = "${bookUrl}_${TASK_DELTA}_${block.order}",
                    taskType = TASK_DELTA,
                    bookUrl = bookUrl,
                    chapterIndex = block.order,
                    contentHash = block.hashKey(),
                    promptHash = VERSION,
                    modelProfileId = modelId,
                    status = AiArtifact.STATUS_SUCCESS,
                    output = delta.toJson(),
                    createdAt = now,
                    updatedAt = now,
                )
            )
        }
    }

    private suspend fun persistFinal(bookUrl: String, modelId: String, archive: BookArchive) {
        val now = System.currentTimeMillis()
        runCatching {
            aiArtifactGateway.upsertArtifact(
                AiArtifact(
                    id = "${bookUrl}_${TASK_FINAL}",
                    taskType = TASK_FINAL,
                    bookUrl = bookUrl,
                    chapterIndex = archive.analyzedTo,
                    contentHash = AGG_VERSION,
                    promptHash = AGG_VERSION,
                    modelProfileId = modelId,
                    status = AiArtifact.STATUS_SUCCESS,
                    output = archive.toJson(),
                    createdAt = now,
                    updatedAt = now,
                )
            )
        }
    }

    // ---------------------------------------------------------------------
    // 单块抽取
    // ---------------------------------------------------------------------

    private suspend fun extractBlock(
        preset: AiTaskPresetConfig,
        book: Book,
        block: Block,
        knownNames: List<String>,
        lastError: AtomicReference<String?>,
    ): ArchiveDelta? {
        if (block.text.isBlank()) return ArchiveDelta(from = block.from, to = block.to)
        val needScore = if (block.chapters.size >= 5) 5 else 1
        var attempt = 0
        var fallback: ArchiveDelta? = null
        var fallbackScore = -1
        while (attempt < 4) {
            attempt++
            val user = buildString {
                append("《").append(book.name).append("》第 ").append(block.from).append("–").append(block.to).append(" 章正文（本段共 ")
                    .append(block.to - block.from + 1).append(" 章；每章开头【本段 k】的 k 就是块内章号，取 1 到 ")
                    .append(block.to - block.from + 1).append("）：\n")
                if (knownNames.isNotEmpty()) {
                    append("（前文已出现的人物，仅供统一姓名用：").append(knownNames.joinToString("、")).append("）\n")
                }
                append(block.text.take(MAX_BLOCK_CHARS))
                if (attempt >= 2) {
                    append("\n\n【输出提醒】上一次提取过于简略。请重新通读全文，完整输出 JSON：")
                    append("ev 写本段所有推动剧情的大事（通常 3–8 条）；")
                    append("chg 写每位有变化的人物，其中 items 必须列出本段出现、获得、失去、送出的每件物品，并尽量带 g（品阶）与 d（15–45 字介绍）；")
                    append("rel 写本段所有人物关系的新建立、变化或决裂；new 写本段首次出场的人物。")
                    append("只输出 JSON，不要解释。")
                } else {
                    append("\n\n（请完整提取，宁多勿漏；只输出 JSON。）")
                }
            }
            val out = callAi(preset, DELTA_SYSTEM_PROMPT, user, 3500, lastError) ?: continue
            val delta = parseDelta(out.text, block.from, block.to)
            if (delta != null) {
                val realChanges = delta.changes.count {
                    it.realm.isNotEmpty() || it.techs.isNotEmpty() || it.items.isNotEmpty()
                }
                val score = delta.events.size * 2 + realChanges * 3 + delta.rels.size * 2 + delta.intros.size * 2
                if (score >= needScore) return delta
                // 模型偷懒返回近乎空的 JSON：先记为兜底，再试一次要更完整的结果
                if (score > fallbackScore) {
                    fallback = delta
                    fallbackScore = score
                }
                Log.w(TAG, "block#${block.order} thin result attempt=$attempt score=$score ev=${delta.events.size} chg=${delta.changes.size} rel=${delta.rels.size} new=${delta.intros.size}")
                if (attempt >= 3) break
                delay(800L)
                continue
            }
            Log.w(TAG, "block#${block.order} parse fail attempt=$attempt head=${out.text.take(120).replace("\n", " ")}")
            delay(600L)
        }
        return fallback
    }

    private suspend fun callAi(
        preset: AiTaskPresetConfig,
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int,
        lastError: AtomicReference<String?>?,
    ): AiOutcome? {
        var attempt = 0
        var lastMessage: String? = null
        while (attempt < 2) {
            attempt++
            val request = AiGenerateRequest(
                model = preset.model,
                messages = listOf(
                    AiMessage(AiMessageRole.SYSTEM, systemPrompt),
                    AiMessage(AiMessageRole.USER, userPrompt),
                ),
                params = preset.params.copy(
                    temperature = 0.2f,
                    maxOutputTokens = maxTokens,
                ),
                timeoutMillis = REQUEST_TIMEOUT_MS,
            )
            val result = runCatching { aiTextGateway.generate(request).getOrThrow() }
            val response = result.getOrNull()
            if (response != null && response.text.isNotBlank()) {
                return AiOutcome(response.text)
            }
            val msg = result.exceptionOrNull()?.message?.takeIf { it.isNotBlank() } ?: "AI 返回了空内容"
            Log.w(TAG, "callAi attempt=$attempt failed: ${msg.take(160)}")
            lastMessage = msg
            if (attempt < 2) {
                val rateLimited = msg.contains("429") || msg.contains("rate", true) ||
                    msg.contains("限流") || msg.contains("too many", true)
                delay(if (rateLimited) 5000L else 1500L)
            }
        }
        if (lastMessage != null) lastError?.set(lastMessage)
        return null
    }

    private data class AiOutcome(val text: String)

    private suspend fun resolvePreset(): AiTaskPresetConfig? =
        aiProfileGateway.getTaskPreset(AiTaskType.SUMMARIZE_BOOK)
            ?: aiProfileGateway.getTaskPreset(AiTaskType.RECAP)
            ?: aiProfileGateway.getTaskPreset(AiTaskType.SUMMARIZE_CHAPTER)
            ?: aiProfileGateway.getTaskPreset(AiTaskType.CHAT)
            ?: aiProfileGateway.getTaskPreset(AiTaskType.TRANSLATE_CHAPTER)

    // ---------------------------------------------------------------------
    // delta 解析
    // ---------------------------------------------------------------------

    private fun parseDelta(text: String, from: Int, to: Int): ArchiveDelta? {
        val json = extractJson(text, '{', '}') ?: return null
        val span = to - from + 1
        // 模型按【本段 k】填块内相对章号 1..span；兼容直接写绝对章号
        fun clampC(raw: Int): Int = when {
            raw in 1..span -> from + raw - 1
            raw in from..to -> raw
            else -> from
        }

        val events = ArrayList<ArchiveEvent>()
        jObjectsOf(json, "ev").forEach { o ->
            val x = o.jStr("x").ifBlank { o.jStr("text") }
            if (x.isNotBlank()) {
                val people = o.jStrList("p").map { cleanName(it) }.filter { it.isNotEmpty() }.distinct().take(4)
                events.add(
                    ArchiveEvent(
                        chapter = clampC(o.jInt("c")),
                        type = o.jStr("ty").ifBlank { "其他" }.take(6),
                        people = people,
                        text = x.take(90),
                    )
                )
            }
        }
        val changes = ArrayList<DeltaChange>()
        jObjectsOf(json, "chg").forEach { o ->
            val who = cleanName(o.jStr("n"))
            if (who.isNotEmpty()) {
                val techs = ArrayList<TechState>()
                o.optArr("tech").forEach { te ->
                    val t = te.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                    val n = t.jStr("n").trim()
                    if (n.isNotEmpty()) {
                        techs.add(
                            TechState(
                                name = n.take(20),
                                level = cleanVal(t.jStr("lv")).take(16),
                                prevLevel = "",
                                chapter = clampC(t.jInt("c")),
                                detail = cleanVal(t.jStr("d")).take(40),
                            )
                        )
                    }
                }
                val items = ArrayList<ItemState>()
                o.optArr("items").forEach { ie ->
                    val t = ie.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                    val n = t.jStr("n").trim()
                    if (n.isNotEmpty()) {
                        items.add(
                            ItemState(
                                name = n.take(20),
                                kind = normalizeKind(t.jStr("k"), n),
                                act = cleanVal(t.jStr("act")).take(4).ifBlank { "得" },
                                chapter = clampC(t.jInt("c")),
                                note = cleanVal(t.jStr("note")).take(24),
                                grade = normalizeGrade(t.jStr("g")),
                                detail = cleanVal(t.jStr("d")).take(80),
                            )
                        )
                    }
                }
                val id = cleanVal(o.jStr("id")).take(30)
                val realm = cleanVal(o.jStr("realm")).take(24)
                val techsD = techs.distinctBy { it.name }.take(6)
                val itemsD = items.distinctBy { it.name }.take(8)
                // 丢掉只有人名、没有任何实质变化（身份/境界/功法/物品全空）的垃圾条目
                if (id.isNotEmpty() || realm.isNotEmpty() || techsD.isNotEmpty() || itemsD.isNotEmpty()) {
                    changes.add(
                        DeltaChange(
                            who = who,
                            identity = id,
                            realm = realm,
                            realmChapter = o.jInt("rc").takeIf { it > 0 }?.let { clampC(it) } ?: 0,
                            techs = techsD,
                            items = itemsD,
                        )
                    )
                }
            }
        }
        val rels = ArrayList<DeltaRel>()
        jObjectsOf(json, "rel").forEach { o ->
            val a = cleanName(o.jStr("a"))
            val b = cleanName(o.jStr("b"))
            if (a.isNotEmpty() && b.isNotEmpty() && a != b) {
                rels.add(
                    DeltaRel(
                        a = a,
                        b = b,
                        kind = cleanVal(o.jStr("k")).take(8).ifBlank { "其他" },
                        change = normalizeRelChange(o.jStr("s")),
                        chapter = clampC(o.jInt("c")),
                        note = o.jStr("note").trim().take(40),
                    )
                )
            }
        }
        val intros = ArrayList<DeltaIntro>()
        jObjectsOf(json, "new").forEach { o ->
            val n = cleanName(o.jStr("n"))
            if (n.isNotEmpty()) {
                intros.add(
                    DeltaIntro(
                        name = n,
                        semantic = ArchivePalette.normalizeSemantic(o.jStr("sem")),
                        temperament = ArchivePalette.normalizeTemperament(o.jStr("tem")),
                        identity = cleanVal(o.jStr("id")).take(30),
                        imp = o.jInt("imp").coerceIn(1, 3),
                    )
                )
            }
        }
        val arc = jObjectsOf(json, "arc").firstOrNull()
        var arcEnd = arc?.jBool("e") ?: false
        var arcName = (arc?.jStr("n") ?: "").trim().take(12)
        if (arc == null) {
            runCatching { JsonParser.parseString(json).asJsonObject }.getOrNull()?.let { root ->
                arcEnd = root.jBool("arcEnd")
                arcName = root.jStr("arcName").trim().take(12)
            }
        }
        if (events.isEmpty() && changes.isEmpty() && rels.isEmpty() && intros.isEmpty()) return null
        return ArchiveDelta(
            from = from,
            to = to,
            events = events.distinctBy { it.chapter to it.text }.take(MAX_EVENTS_PER_BLOCK),
            changes = changes.distinctBy { it.who }.take(10),
            rels = rels.take(10),
            intros = intros.distinctBy { it.name }.take(8),
            arcEnd = arcEnd,
            arcName = arcName,
        )
    }

    private fun normalizeRelChange(raw: String): String {
        val t = raw.trim()
        return when {
            t.contains("断") || t.contains("绝裂") || t.contains("反目") || t.contains("结束") -> "断"
            t.contains("变") || t.contains("改") || t.contains("升") || t.contains("转") -> "变"
            else -> "新"
        }
    }

    /** 把模型爱写的「无 / 未知 / 暂无」等占位值当空处理。 */
    private fun cleanVal(raw: String): String {
        val t = raw.trim().trim('。', '，', ',', '.')
        if (t.isEmpty()) return ""
        if (t in EMPTY_VALS) return ""
        if (t.startsWith("未知")) return ""
        return t
    }

    /** 物品大类归一到受控词表：兵器/防具/饰物/丹药/符箓/秘籍/资产/证件/信物/交通/电子/杂物。 */
    private fun normalizeKind(raw: String, name: String = ""): String {
        val k = cleanVal(raw)
        val byRaw = when {
            k.isEmpty() || k == "杂物" || k == "其他" || k == "其它" -> ""
            k.contains("兵器") || k.contains("武器") || k.contains("法宝") || k.contains("装备") -> "兵器"
            k.contains("防具") || k.contains("护甲") || k.contains("盔甲") -> "防具"
            k.contains("饰") -> "饰物"
            k.contains("丹") || k.contains("药") -> "丹药"
            k.contains("符") -> "符箓"
            k.contains("秘籍") || k.contains("功法") || k.contains("书") || k.contains("卷") -> "秘籍"
            k.contains("资产") || k.contains("房产") -> "资产"
            k.contains("证") || k.contains("照") || k.contains("合同") -> "证件"
            k.contains("信物") || k.contains("礼") -> "信物"
            k.contains("交通") || k.contains("车") -> "交通"
            k.contains("电子") || k.contains("设备") || k.contains("手机") -> "电子"
            else -> ""
        }
        if (byRaw.isNotEmpty()) return byRaw
        // 模型给了「杂物/空」时，按物品名兜底归类（都市物件也能落到正确大类并入格）
        return when {
            nameHas(name, "手机", "电脑", "相机", "平板", "耳机", "手表", "芯片", "钥匙") -> "电子"
            nameHas(name, "车", "摩托", "飞机", "游艇", "单车") -> "交通"
            nameHas(name, "房", "别墅", "楼", "宅", "庄园", "店铺", "公司", "集团", "大厦", "股权", "股份", "股票", "基金", "地产") -> "资产"
            nameHas(name, "证", "照", "合同", "协议", "文凭", "档案", "契约", "成绩单", "奖状", "证明") -> "证件"
            nameHas(name, "信物", "礼", "花", "照片", "情书", "日记", "项链", "戒", "镯", "吊坠") -> "信物"
            nameHas(name, "剑", "刀", "枪", "矛", "弓箭", "弓", "弩", "戟", "棒", "棍", "锤", "鞭", "斧", "杖") -> "兵器"
            nameHas(name, "甲", "铠", "盔", "盾", "袍", "靴", "鞋") -> "防具"
            nameHas(name, "丹", "丸", "药", "散", "膏") -> "丹药"
            nameHas(name, "符", "卷", "册", "经", "诀") -> "符箓"
            else -> "杂物"
        }
    }

    private fun nameHas(text: String, vararg words: String): Boolean = words.any { text.contains(it) }

    /** 品阶归一到 凡品/良品/精良/史诗/传说；模型没给就留空。 */
    private fun normalizeGrade(raw: String): String {
        val g = cleanVal(raw).take(8)
        if (g.isEmpty()) return ""
        return ArchivePalette.GRADE_NAMES[ArchivePalette.gradeTier(g)]
    }

    /** 题材判定：战斗文（装备栏皮肤） vs 都市/日常（随身面板皮肤）。 */
    private fun detectMode(ds: List<ArchiveDelta>): String {
        val sb = StringBuilder()
        ds.forEach { d ->
            d.events.forEach { sb.append(it.text).append(' ') }
            d.changes.forEach { ch ->
                sb.append(ch.identity).append(' ').append(ch.realm).append(' ')
                ch.techs.forEach { sb.append(it.name).append(' ').append(it.level).append(' ').append(it.detail).append(' ') }
                ch.items.forEach { sb.append(it.name).append(' ').append(it.kind).append(' ').append(it.detail).append(' ') }
            }
            d.rels.forEach { sb.append(it.kind).append(' ') }
        }
        val text = sb.toString()
        fun score(words: List<String>): Int = words.sumOf { w ->
            var n = 0
            var i = text.indexOf(w)
            while (i >= 0 && n < 3) {
                n++
                i = text.indexOf(w, i + w.length)
            }
            n
        }
        val combat = score(COMBAT_WORDS)
        val daily = score(DAILY_WORDS)
        val mystery = score(MYSTERY_WORDS)
        return when {
            combat >= 2 && combat >= daily && combat >= mystery -> "combat"
            mystery >= 2 && (mystery > daily || mystery >= 4) -> "mystery"
            else -> "daily"
        }
    }

    private fun extractJson(text: String, open: Char, close: Char): String? {
        val s = text.indexOf(open)
        if (s < 0) return null
        val e = text.lastIndexOf(close)
        if (e <= s) return null
        return text.substring(s, e + 1)
    }

    /**
     * 按 key 从（可能畸形的）模型输出里抠出数组中的所有对象：
     * 容忍重复键（如写了两个 "new"）、尾逗号、多余括号、对象被截断、字符串未闭合。
     */
    private fun jObjectsOf(json: String, key: String): List<JsonObject> {
        val out = ArrayList<JsonObject>()
        var idx = 0
        val needle = "\"$key\""
        while (true) {
            val p = json.indexOf(needle, idx)
            if (p < 0) break
            idx = p + needle.length
            var q = idx
            while (q < json.length && json[q].isWhitespace()) q++
            if (q >= json.length || json[q] != ':') continue
            q++
            while (q < json.length && json[q].isWhitespace()) q++
            if (q >= json.length) continue
            when (json[q]) {
                '[' -> {
                    var depth = 0
                    var inS = false
                    var esc = false
                    var i = q
                    var end = json.length
                    while (i < json.length) {
                        val ch = json[i]
                        if (inS) {
                            if (esc) esc = false else if (ch == '\\') esc = true else if (ch == '"') inS = false
                        } else when (ch) {
                            '"' -> inS = true
                            '[' -> depth++
                            ']' -> {
                                depth--
                                if (depth == 0) {
                                    end = i
                                    break
                                }
                            }
                        }
                        i++
                    }
                    out.addAll(splitTopObjects(json.substring(q + 1, end)))
                }
                '{' -> {
                    val obj = scanObject(json, q)
                    if (obj != null) parseLooseObj(obj)?.let { out.add(it) }
                }
                else -> {}
            }
        }
        return out
    }

    /** 扫描从 start（'{'）开始的一个对象文本；未闭合则截到文本尾。 */
    private fun scanObject(s: String, start: Int): String? {
        var depth = 0
        var inS = false
        var esc = false
        var i = start
        while (i < s.length) {
            val ch = s[i]
            if (inS) {
                if (esc) esc = false else if (ch == '\\') esc = true else if (ch == '"') inS = false
            } else when (ch) {
                '"' -> inS = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return s.substring(start, i + 1)
                }
            }
            i++
        }
        return if (i > start) s.substring(start) else null
    }

    /** 把数组内容按顶层对象切开，逐个宽松解析。 */
    private fun splitTopObjects(content: String): List<JsonObject> {
        val out = ArrayList<JsonObject>()
        var depth = 0
        var inS = false
        var esc = false
        var start = -1
        var i = 0
        while (i < content.length) {
            val ch = content[i]
            if (inS) {
                if (esc) esc = false else if (ch == '\\') esc = true else if (ch == '"') inS = false
            } else when (ch) {
                '"' -> inS = true
                '{' -> {
                    if (depth == 0) start = i
                    depth++
                }
                '}' -> {
                    if (depth > 0) {
                        depth--
                        if (depth == 0 && start >= 0) {
                            parseLooseObj(content.substring(start, i + 1))?.let { out.add(it) }
                            start = -1
                        }
                    }
                }
            }
            i++
        }
        if (depth > 0 && start >= 0) parseLooseObj(content.substring(start))?.let { out.add(it) }
        return out
    }

    private fun parseLooseObj(raw: String): JsonObject? {
        val t = raw.trim()
        if (t.isEmpty() || t[0] != '{') return null
        return parseLenient(t)
    }

    /** 宽松解析：先直接解析；被截断（max_tokens 截断）时补全引号/括号再试一次。 */
    private fun parseLenient(json: String): JsonObject? {
        runCatching { JsonParser.parseString(json).asJsonObject }.getOrNull()?.let { return it }
        var s = json.trimEnd()
        while (s.isNotEmpty() && (s.endsWith(",") || s.endsWith(":") || s.endsWith("[") || s.endsWith("{"))) {
            s = s.dropLast(1).trimEnd()
        }
        var inStr = false
        var esc = false
        val stack = ArrayList<Char>()
        for (ch in s) {
            if (inStr) {
                if (esc) esc = false
                else if (ch == '\\') esc = true
                else if (ch == '"') inStr = false
            } else {
                when (ch) {
                    '"' -> inStr = true
                    '{' -> stack.add('}')
                    '[' -> stack.add(']')
                    '}', ']' -> if (stack.isNotEmpty() && stack.last() == ch) stack.removeAt(stack.lastIndex)
                }
            }
        }
        var t = s
        if (inStr) t += "\""
        // 截断可能停在半截 key 或半截字符串上：逐级回退到上一个逗号再补齐
        var prevBody = t
        for (cut in intArrayOf(0, 1, 2, 3)) {
            var body = prevBody
            if (cut > 0) {
                var idx = body.length - 1
                var found = -1
                while (idx >= 0) {
                    val c = body[idx]
                    if (c == ',' ) { found = idx; break }
                    idx--
                }
                if (found < 0) break
                body = body.substring(0, found)
                prevBody = body
            }
            var b = body.trimEnd()
            while (b.endsWith(",") || b.endsWith(":") || b.endsWith("[")) b = b.dropLast(1).trimEnd()
            var inS = false
            var es = false
            val st = ArrayList<Char>()
            for (ch in b) {
                if (inS) {
                    if (es) es = false else if (ch == '\\') es = true else if (ch == '"') inS = false
                } else {
                    when (ch) {
                        '"' -> inS = true
                        '{' -> st.add('}')
                        '[' -> st.add(']')
                        '}', ']' -> if (st.isNotEmpty() && st.last() == ch) st.removeAt(st.lastIndex)
                    }
                }
            }
            val sb = StringBuilder(b)
            if (inS) sb.append('"')
            for (i in st.indices.reversed()) sb.append(st[i])
            runCatching { JsonParser.parseString(sb.toString()).asJsonObject }.getOrNull()?.let { return it }
        }
        return null
    }

    // ---------------------------------------------------------------------
    // 聚合（代码折叠 delta → 档案）
    // ---------------------------------------------------------------------

    private fun buildArchive(
        deltas: List<ArchiveDelta>,
        totalCh: Int,
        volBreaks: Set<Int>,
        seed: String,
        coverHue: Int? = null,
    ): BookArchive {
        val ds = deltas.sortedBy { it.from }
        val analyzedTo = ds.maxOf { it.to }.coerceAtMost(totalCh)
        // 跳过块（预览残章）只占进度范围，不参与阶段切分，否则会凭空切出一堆空阶段
        val realDs = ds.filter { !it.skipped }

        // ---------- 1) 阶段（J4 混合） ----------
        val stageList = ArrayList<ArchiveStage>()
        var start = 1
        var pendingArc = ""
        // 本段内有没有出现过卷界 / AI 弧信号：都没有时按 MID_STAGE 兜底切段，避免整本只剩一个阶段
        var segSignal = false
        realDs.forEach { d ->
            val len = d.to - start + 1
            if (d.arcName.isNotBlank()) pendingArc = d.arcName
            val crossVol = volBreaks.any { it in start until d.to }
            val arcHit = d.arcEnd && len >= MIN_STAGE
            val volHit = crossVol && len >= MIN_STAGE
            val signal = d.arcEnd || d.arcName.isNotBlank() || crossVol
            val hardHit = len >= MAX_STAGE || (len >= MID_STAGE && !segSignal && !signal)
            if (arcHit || hardHit || volHit) {
                val name = pendingArc.ifBlank { "第 ${stageList.size + 1} 阶段" }
                stageList.add(ArchiveStage(stageList.size, name.take(14), start, d.to, open = false))
                start = d.to + 1
                pendingArc = ""
                segSignal = false
            } else if (signal) {
                segSignal = true
            }
        }
        if (realDs.isEmpty() && analyzedTo >= start) {
            stageList.add(ArchiveStage(0, "预览残章", start, analyzedTo, open = false))
            start = analyzedTo + 1
        }
        if (start <= analyzedTo) {
            val name = pendingArc.ifBlank { "第 ${stageList.size + 1} 阶段" }
            stageList.add(ArchiveStage(stageList.size, name.take(14), start, analyzedTo, open = false))
        }
        val stages = stageList.mapIndexed { i, s ->
            if (i == stageList.lastIndex && s.to < totalCh) s.copy(open = true) else s
        }
        fun stageIdx(ch: Int): Int = stages.indexOfLast { ch >= it.from }.coerceAtLeast(0)

        // ---------- 2) 人物简介 ----------
        val introMap = LinkedHashMap<String, DeltaIntro>()
        fun pushIntro(raw: DeltaIntro) {
            val n = cleanName(raw.name)
            if (n.isEmpty()) return
            val sem = ArchivePalette.normalizeSemantic(raw.semantic)
            val tem = ArchivePalette.normalizeTemperament(raw.temperament)
            val old = introMap[n]
            introMap[n] = if (old == null) {
                raw.copy(name = n, semantic = sem, temperament = tem)
            } else {
                old.copy(
                    semantic = if (old.semantic.isBlank() || old.semantic == "无") sem else old.semantic,
                    temperament = old.temperament.ifBlank { tem },
                    identity = old.identity.ifBlank { raw.identity.trim() },
                    imp = maxOf(old.imp, raw.imp),
                )
            }
        }
        ds.forEach { d -> d.intros.forEach { pushIntro(it) } }

        // ---------- 3) 事件 ----------
        val allEvents = ArrayList<ArchiveEvent>()
        ds.forEach { d ->
            d.events.forEach { ev ->
                val text = ev.text.trim()
                if (text.isBlank()) return@forEach
                val c = ev.chapter.takeIf { it in d.from..d.to } ?: d.from
                val people = ev.people.map { cleanName(it) }.filter { it.isNotEmpty() }.distinct()
                allEvents.add(
                    ArchiveEvent(
                        chapter = c,
                        type = ev.type.trim().ifBlank { "其他" },
                        people = people,
                        text = text.take(80),
                        stage = stageIdx(c),
                    )
                )
            }
        }
        val events = allEvents.sortedBy { it.chapter }.distinctBy { it.chapter to it.text.take(12) }

        // ---------- 4) 人物集合 ----------
        val names = LinkedHashSet<String>()
        introMap.keys.forEach { names.add(it) }
        ds.forEach { d ->
            d.changes.forEach {
                val n = cleanName(it.who)
                val substantive = it.identity.isNotBlank() || it.realm.isNotBlank() ||
                    it.techs.isNotEmpty() || it.items.isNotEmpty()
                if (n.isNotEmpty() && substantive) names.add(n)
            }
            d.rels.forEach {
                val a = cleanName(it.a); val b = cleanName(it.b)
                if (a.isNotEmpty()) names.add(a)
                if (b.isNotEmpty()) names.add(b)
            }
            d.events.forEach { ev -> ev.people.forEach { val n = cleanName(it); if (n.isNotEmpty()) names.add(n) } }
        }
        if (names.isEmpty()) names.add("主角")

        // ---------- 5) 关系 ----------
        val relMap = LinkedHashMap<String, ArchiveRelation>()
        ds.forEach { d ->
            d.rels.forEach { r ->
                val a = cleanName(r.a)
                val b = cleanName(r.b)
                if (a.isEmpty() || b.isEmpty() || a == b) return@forEach
                val key = if (a < b) "$a|$b" else "$b|$a"
                val c = r.chapter.takeIf { it in d.from..d.to } ?: d.from
                val kind = r.kind.trim().ifBlank { "其他" }
                val old = relMap[key]
                relMap[key] = if (old == null) {
                    ArchiveRelation(
                        a = a, b = b, kind = kind, note = r.note.trim().take(40),
                        since = c, until = if (r.change == "断") c else 0,
                        active = r.change != "断", stage = stageIdx(c),
                    )
                } else {
                    old.copy(
                        kind = kind.ifBlank { old.kind },
                        note = r.note.trim().ifBlank { old.note }.take(40),
                        active = when (r.change) {
                            "断" -> false
                            "新", "变" -> true
                            else -> old.active
                        },
                        until = when (r.change) {
                            "断" -> c
                            "新", "变" -> 0
                            else -> old.until
                        },
                    )
                }
            }
        }
        val relations = relMap.values.toList()

        // ---------- 6) 主角 ----------
        val identityLatest = HashMap<String, String>()
        ds.forEach { d ->
            d.changes.forEach { ch ->
                val n = cleanName(ch.who)
                if (n.isNotEmpty() && ch.identity.isNotBlank()) identityLatest[n] = ch.identity.trim()
            }
        }
        val hero = introMap.entries.firstOrNull { it.value.identity.contains("主角") }?.key
            ?: identityLatest.entries.firstOrNull { it.value.contains("主角") }?.key
            ?: names.maxByOrNull { n -> events.count { it.people.contains(n) } }
            ?: names.first()

        fun relKindOf(name: String): String {
            val list = relations.filter { (it.a == name && it.b == hero) || (it.b == name && it.a == hero) }
            return (list.firstOrNull { it.active } ?: list.lastOrNull())?.kind.orEmpty()
        }

        // ---------- 7) 人物 + 分层 ----------
        val rawChars = names.map { name ->
            val intro = introMap[name]
            val role = identityLatest[name]?.ifBlank { intro?.identity } ?: intro?.identity.orEmpty()
            val evs = events.filter { it.people.contains(name) }
            val rk = relKindOf(name)
            val relChapters = relations.filter { it.a == name || it.b == name }.map { it.since }
            val changeChapters = ds.filter { d -> d.changes.any { cleanName(it.who) == name } }.map { it.from }
            val firstCh = (evs.map { it.chapter } + relChapters + changeChapters).minOrNull() ?: 1
            val stageSpan = if (evs.isNotEmpty()) evs.maxOf { it.stage } - evs.minOf { it.stage } + 1 else 1
            val score = ArchivePalette.relWeight(rk) + evs.size + stageSpan * 2 + (intro?.imp ?: 0) * 3
            ArchiveCharacter(
                name = name,
                role = role.take(24),
                tier = 0,
                semantic = intro?.semantic?.takeIf { it.isNotBlank() } ?: "无",
                temperament = intro?.temperament.orEmpty(),
                oneLine = "",
                imp = intro?.imp ?: 0,
                relKind = rk,
                firstChapter = firstCh,
                score = score,
            )
        }
        val ranked = rawChars.sortedWith(
            compareByDescending<ArchiveCharacter> { it.name == hero }
                .thenByDescending { it.score }
                .thenBy { it.firstChapter }
        )
        val tierMap = HashMap<String, Int>()
        ranked.forEachIndexed { idx, c ->
            tierMap[c.name] = when {
                c.name == hero -> 2
                idx in 1..L2_MAX && c.score >= 5 -> 2
                c.score >= 3 -> 1
                else -> 0
            }
        }
        val withTier = ranked.map { it.copy(tier = tierMap[it.name] ?: 0) }

        // ---------- 8) 主题色 + 人物色 ----------
        val heroIntro = introMap[hero]
        val heroSem = ArchivePalette.normalizeSemantic(heroIntro?.semantic.orEmpty())
        val hasSem = ArchivePalette.bandOf(heroSem) != null
        // 主题色链：主角语义 → 书封取色（仅当没有语义时启用）→ 书名哈希预设
        val themeHue = when {
            hasSem -> ArchivePalette.themeHue(heroSem, seed)
            coverHue != null -> coverHue
            else -> ArchivePalette.themeHue(heroSem, seed)
        }
        val theme = ArchiveTheme(
            hue = themeHue,
            semantic = if (hasSem) heroSem else "",
            protagonist = hero,
            source = when {
                hasSem -> "semantic"
                coverHue != null -> "cover"
                else -> "fallback"
            },
            mode = detectMode(ds),
        )
        val colored = ArchivePalette.assignColors(withTier, themeHue, hero)

        // ---------- 9) 各人物按阶段的状态 ----------
        val characters = colored.map { c ->
            if (c.tier < 1) {
                c
            } else {
                c.copy(states = buildStageStates(c.name, stages, ds, introMap[c.name]?.identity.orEmpty(), stageIdx(c.firstChapter)))
            }
        }.sortedWith(compareByDescending<ArchiveCharacter> { it.tier }.thenByDescending { it.score }.thenBy { it.firstChapter })

        return BookArchive(
            theme = theme,
            analyzedTo = analyzedTo,
            totalChapters = totalCh,
            stages = stages,
            characters = characters,
            relations = relations,
            events = events,
            shortBlocks = ds.filter { it.skipped }.map {
                "第 ${it.from.coerceAtMost(totalCh)}–${it.to.coerceAtMost(totalCh)} 章"
            },
        )
    }

    private fun buildStageStates(
        name: String,
        stages: List<ArchiveStage>,
        ds: List<ArchiveDelta>,
        introIdentity: String,
        appearStage: Int,
    ): List<StageState> {
        val out = ArrayList<StageState>()
        var identity = introIdentity
        var realm = ""
        var realmCh = 0
        val techMap = LinkedHashMap<String, TechState>()
        // 累计库存：得 → 放入；失/毁/送 → 移出；重复提到同一件物品时合并新的品阶/介绍
        val bagMap = LinkedHashMap<String, ItemState>()
        stages.forEach { st ->
            val stageItems = ArrayList<ItemState>()
            val stageRels = ArrayList<RelChange>()
            ds.forEach { d ->
                if (d.to < st.from || d.from > st.to) return@forEach
                d.changes.forEach { ch ->
                    if (cleanName(ch.who) != name) return@forEach
                    if (ch.identity.isNotBlank()) identity = ch.identity.trim()
                    if (ch.realm.isNotBlank()) {
                        realm = ch.realm.trim()
                        realmCh = ch.realmChapter.takeIf { it in d.from..d.to } ?: d.from
                    }
                    ch.techs.forEach { t ->
                        if (t.name.isBlank()) return@forEach
                        val prev = techMap[t.name]?.level.orEmpty()
                        val ch2 = t.chapter.takeIf { it in d.from..d.to } ?: d.from
                        val oldDetail = techMap[t.name]?.detail.orEmpty()
                        techMap[t.name] = TechState(t.name.trim().take(20), t.level.trim().take(16), prev, ch2, t.detail.ifBlank { oldDetail })
                    }
                    ch.items.forEach { item ->
                        if (item.name.isBlank()) return@forEach
                        val it2 = item.copy(
                            name = item.name.trim().take(20),
                            chapter = item.chapter.takeIf { it in d.from..d.to } ?: d.from,
                        )
                        stageItems.add(it2)
                        val key = it2.name
                        if (it2.act == "失" || it2.act == "毁" || it2.act == "送") {
                            bagMap.remove(key)
                        } else {
                            val old = bagMap[key]
                            bagMap[key] = it2.copy(
                                act = "得",
                                chapter = old?.chapter ?: it2.chapter,
                                grade = it2.grade.ifBlank { old?.grade.orEmpty() },
                                detail = it2.detail.ifBlank { old?.detail.orEmpty() },
                            )
                        }
                    }
                }
                d.rels.forEach { r ->
                    val a = cleanName(r.a)
                    val b = cleanName(r.b)
                    if (a == name || b == name) {
                        val other = if (a == name) b else a
                        if (other.isNotBlank()) {
                            stageRels.add(
                                RelChange(
                                    other = other,
                                    kind = r.kind.trim().ifBlank { "其他" },
                                    change = r.change.trim().ifBlank { "新" },
                                    chapter = r.chapter.takeIf { it in d.from..d.to } ?: d.from,
                                )
                            )
                        }
                    }
                }
            }
            if (st.index >= appearStage) {
                out.add(
                    StageState(
                        stage = st.index,
                        identity = identity,
                        realm = realm,
                        realmChapter = realmCh,
                        techs = techMap.values.toList(),
                        items = stageItems.distinctBy { it.name + it.act },
                        rels = stageRels.distinctBy { it.other + it.kind + it.change },
                        bag = bagMap.values.toList(),
                    )
                )
            }
        }
        return out
    }

    private fun popularNames(deltas: List<ArchiveDelta>): List<String> {
        val counter = HashMap<String, Int>()
        deltas.forEach { d ->
            d.intros.forEach { val n = cleanName(it.name); if (n.isNotEmpty()) counter[n] = (counter[n] ?: 0) + 3 }
            d.events.forEach { ev -> ev.people.forEach { val n = cleanName(it); if (n.isNotEmpty()) counter[n] = (counter[n] ?: 0) + 1 } }
            d.rels.forEach {
                val a = cleanName(it.a); val b = cleanName(it.b)
                if (a.isNotEmpty()) counter[a] = (counter[a] ?: 0) + 1
                if (b.isNotEmpty()) counter[b] = (counter[b] ?: 0) + 1
            }
        }
        return counter.entries.sortedByDescending { it.value }.take(30).map { it.key }
    }

    private fun cleanName(raw: String): String {
        val n = raw.trim().substringBefore("（").substringBefore("(").trim()
        // 模型偶尔把角色说明写进人名（如「主角·老板」）：统一归到「主角」，避免出现带前缀的怪名字
        if (n.startsWith("主角·") || n.startsWith("主角:")) return "主角"
        return n
    }

    // ---------------------------------------------------------------------
    // 私有 JSON 扩展
    // ---------------------------------------------------------------------

    private fun JsonObject.jStr(key: String): String {
        val el = get(key) ?: return ""
        if (el.isJsonNull) return ""
        return runCatching { el.asString }.getOrDefault("").trim()
    }

    private fun JsonObject.jInt(key: String): Int {
        val el = get(key) ?: return 0
        if (el.isJsonNull) return 0
        return runCatching {
            if (el.isJsonPrimitive && el.asJsonPrimitive.isString) {
                el.asString.trim().toIntOrNull() ?: 0
            } else {
                el.asInt
            }
        }.getOrDefault(0)
    }

    private fun JsonObject.jBool(key: String): Boolean {
        val el = get(key) ?: return false
        if (el.isJsonNull) return false
        return runCatching {
            if (el.isJsonPrimitive && el.asJsonPrimitive.isString) el.asString == "true" else el.asBoolean
        }.getOrDefault(false)
    }

    private fun JsonObject.optArr(key: String): List<com.google.gson.JsonElement> {
        val el = get(key) ?: return emptyList()
        if (!el.isJsonArray) return emptyList()
        return runCatching { el.asJsonArray.toList() }.getOrDefault(emptyList())
    }

    private fun JsonObject.jStrList(key: String): List<String> {
        val el = get(key) ?: return emptyList()
        if (el.isJsonArray) {
            return runCatching {
                el.asJsonArray.mapNotNull { item ->
                    item.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asString }.getOrNull() }?.trim()
                        ?.takeIf { it.isNotEmpty() }
                }
            }.getOrDefault(emptyList())
        }
        if (el.isJsonPrimitive) {
            val s = runCatching { el.asString }.getOrDefault("").trim()
            return if (s.isBlank()) emptyList() else s.split("、", ",", "，").map { it.trim() }.filter { it.isNotEmpty() }
        }
        return emptyList()
    }

    private val generateMutex = Mutex()

    companion object {
        private const val TAG = "WBArchive"
        const val VERSION = "archive_v5"
        /** 整档聚合逻辑版本：只影响最终档案（阶段划分/主题色/题材面板），升级时可离线重聚合、不重调 AI。 */
        const val AGG_VERSION = "agg_v6"
        /** 单块正文少于此字数（10 章合计）视为预览残章，跳过不调 AI。 */
        private const val MIN_BLOCK_CHARS = 800
        /** 单章去掉占位句后至少要有这么多字才算「有实质正文」；不足一半章节有实质正文的块同样按预览残章跳过。 */
        private const val MIN_REAL_CHAPTER_CHARS = 100
        private val PLACEHOLDER_REGEX = Regex(
            "本章内容暂不可用|本章内容暂时不可用|本章节内容暂不可用|本章内容正在手打中?|本章内容正在更新中?|" +
                "本章节内容正在手打中?|内容正在更新中?|本章尚未发布|本章内容缺失|内容加载失败|请稍后刷新|敬请期待",
        )
        private const val TASK_FINAL = "archive_final"
        private const val TASK_DELTA = "archive_delta"
        private const val BLOCK_CHAPTERS = 10
        private const val MIN_STAGE = 20
        private const val MAX_STAGE = 80
        /** 本段内没有卷界、也没有 AI 弧信号时的兜底硬切粒度（在 20–80 之间取中值）。 */
        private const val MID_STAGE = 40
        private const val L2_MAX = 7
        private const val MAX_EVENTS_PER_BLOCK = 10
        private val EMPTY_VALS = setOf("无", "暂无", "未知", "未提及", "没有", "none", "null", "n/a", "-", "—", "／", "/")
        private const val MAX_BLOCK_CHARS = 30000
        private const val REQUEST_TIMEOUT_MS = 180_000L
        private val running = AtomicBoolean(false)

        /** 题材判定词表：战斗/修仙/网游 → 装备栏皮肤；都市/职场/日常 → 随身面板皮肤。 */
        private val COMBAT_WORDS = listOf(
            "兵器", "法宝", "丹药", "符箓", "秘籍", "功法", "境界", "修士", "灵气", "宗门",
            "灵根", "筑基", "金丹", "元婴", "武魂", "魂环", "修仙", "修真", "灵兽", "妖兽",
            "丹炉", "练气", "炼气", "武技", "内力", "真气", "斗气", "魔核", "战技", "剑修",
            "剑", "刀", "枪", "斧", "戟", "法宝", "灵器", "仙门", "洞府",
        )
        private val DAILY_WORDS = listOf(
            "公司", "集团", "总裁", "董事", "经理", "主管", "老板", "项目", "合同", "股权",
            "股份", "上市", "融资", "投资", "股票", "房价", "别墅", "豪车", "跑车", "手机",
            "大学", "学校", "医院", "娱乐圈", "明星", "导演", "综艺", "律师", "警察", "案件",
            "记者", "直播", "网红", "同事", "相亲", "创业", "收购", "职场", "办公室", "楼盘",
            "签约", "经纪人", "专辑", "演唱会", "票房", "剧本", "剧组", "资本", "市值",
            "同学", "班主任", "课堂", "高考", "外卖", "奶茶", "结婚", "离婚", "前任", "房东",
            "房租", "工资", "加班", "面试", "简历", "老板", "上班", "打工", "市民", "小区",
        )

        /** 悬疑 / 规则怪谈 / 无限流 / 惊悚 → 线索面板皮肤。 */
        private val MYSTERY_WORDS = listOf(
            "规则", "怪谈", "诡异", "诡", "副本", "惊悚", "恐怖", "悬疑", "灵异", "鬼",
            "尸体", "诅咒", "禁忌", "守则", "校规", "禁区", "解谜", "线索", "失踪", "密室",
            "逃生", "无限流", "玩家", "通关", "存档", "系统提示", "npc", "血字", "污染",
            "异变", "收容", "仪式", "调查", "破案", "凶手", "真相",
        )

        private val DELTA_SYSTEM_PROMPT = """
你是小说剧情档案整理员。下面会给你一部小说的一段正文，每章以【本段 k】《章节标题》开头，k 是这块里的章号（1、2、3…）。
请只提取这段正文里明确写到的事实，输出一个 JSON 对象（不要 markdown 代码块、不要任何解释）。

输出格式（键名固定）：
{"chg":[{"n":"人名","id":"身份不超过12字","realm":"境界或地位不超过10字","rc":章号,"tech":[{"n":"功法或本事名","lv":"层数或等级","c":章号,"d":"效果或特点"}],"items":[{"n":"物品名","k":"兵器|防具|饰物|丹药|符箓|秘籍|资产|证件|信物|交通|电子|杂物","act":"得|失|送|毁","c":章号,"g":"品阶","d":"详细介绍"}]}],
 "rel":[{"a":"甲","b":"乙","k":"师徒|道侣|同门|亲族|盟友|仇敌|主仆|同事|上司|下属|同学|朋友|恋人|家人|合作|竞争|对手|其他","s":"新|变|断","c":章号,"note":"不超过20字"}],
 "new":[{"n":"人名","sem":"火|木|毒|水|冰|剑|雷|暗|魅|风|土|光|阵|无","tem":"冷峻|炽烈|沉静|温润|狡黠|霸气|孤僻|神秘|开朗|阴鸷|洒脱|阴郁","id":"身份","imp":1}],
 "ev":[{"c":章号,"ty":"突破|习得|获得|失去|结识|反目|战斗|其他","p":["人名"],"x":"事件,不超过35字"}],
 "arc":{"e":false,"n":""}}

硬性规则：
1. c、rc、tech.c、items.c 全部填该章开头【本段 k】里的 k（阿拉伯数字 1 到本段章数），不要填章节标题里的数字，不要写字母。
2. ev 最多 10 条，只写推动剧情的大事（突破、得宝、学功法、结识重要人物、反目、大战、揭秘），每条 x 不超过 35 字；不要重复同一条事件。
3. n 字段只写原文里的人物真名（如「江遇」「夏天」），绝对不要把「主角·」或身份写进 n；只有 id 字段必须以「主角·」开头（如「主角·外门弟子」「主角·实习医生」）。主角的 sem 从上面词表选一个最核心的能力或风格词。
4. new 只列这一段第一次出场的人物，最多 6 个；sem、tem 必须从上面词表原样选一个词；imp：1 路人、2 重要、3 核心。
5. chg 只写有变化的人：只要本段出现境界突破、修为提升或身份/职位变化，realm 就必须填（如「练气三层」「筑基初期」「高中生」「咖啡店老板」「主管」，不超过 10 字），这是必填；确实没有任何变化才省略该字段，不要写「无」。新学功法或本事、层数提升才写 tech（lv 写「三层」「第3层」「入门」这类）；得到、失去、送出或损毁物品才写 items。
6. 每件物品都要尽量带 g（品阶）和 d（详细介绍）：
   - g 必须从「凡品|良品|精良|史诗|传说」里选一个；原文没明说就按剧情分量估：普通杂物=凡品，日常用品或一般好东西=良品，小有名气的好物=精良，重要装备或核心道具=史诗，全书级的至宝=传说。同一件物品每次出现用同一品阶。
   - d 写 15–45 字介绍：是什么、什么来历、有什么用途或效果、外形特点。正文明确写了功能/效果/限制的（如「能挡一次致命伤」「每月只能用一次」）必须写进去；正文没写的不要编造功效，也不要把「未知」「无」写进 d。
   - 都市/现代背景的物品（手机、车、房产、合同、证件、信物、礼物等）同样要写 g 和 d；k 按上面词表选最贴切的一类：车=交通，房/股权/合同=资产，手机/电脑=电子，证件=证件，礼物/信物=信物，首饰=饰物。
   - 法宝、兵器、防具、丹药分别归 兵器/防具/饰物/丹药；功法秘籍归 秘籍；符箓归 符箓；说不上来的归 杂物。
7. tech 的 d 写 10–30 字：这门功法或本事有什么用、特点是什么（如「炼体功法，共九层，练成后肉身如铁」）；原文没写就不写 d。
8. rel 只写两人之间的关系变化：新建立 s=新、类型改变 s=变、决裂 s=断；k 必须从给定词里选；敌人不能写成同门，职场里用 同事/上司/下属/合作/竞争。
9. arc.e 只有这一段结尾明显进入新的剧情阶段才写 true，并在 arc.n 给 4 到 8 字的阶段名；否则 false、n 空字符串。
10. 所有文字用简体中文，不要编造原文没有的内容；输出必须是完整合法的 JSON（以 { 开头、以 } 结尾）。
""".trimIndent()
    }
}
