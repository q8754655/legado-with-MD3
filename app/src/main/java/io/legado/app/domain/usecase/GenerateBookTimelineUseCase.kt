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
import io.legado.app.domain.model.BookArchive
import io.legado.app.domain.model.BookTimeline
import io.legado.app.domain.model.BookTimelineEra
import io.legado.app.domain.model.BookTimelineEvent
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.ContentProcessor
import io.legado.app.help.book.isLocal
import io.legado.app.utils.MD5Utils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * 全本总结（整体时间线）生成用例。
 *
 * 定位：只面向本地 EPUB / TXT 书籍。把整本书正文按「章节块」切分，四段流水线：
 *  1. 逐块抽取事件（每块 ≤ 11k 字，输出紧凑事件 JSON；结果按块缓存，可断点续跑）
 *  2. 每 6 块归并一次（压缩重复事件、保留主线，事件数受限）
 *  3. 事件总量仍大于上限时继续多级归并
 *  4. 最终整编：按「故事世界内真实发生时间」排序（含回溯/前传/因果闭环），划分年代段、精选主线事件
 *
 * 模型调用复用 App 现有 AI 配置（优先 SUMMARIZE_BOOK 预设，未配置时回落到其它文本预设）。
 * 最终结果整体存 [AiArtifact]（taskType = [TASK_FINAL]），块结果存 [AiArtifact]（taskType = [TASK_CHUNK]）。
 */
class GenerateBookTimelineUseCase(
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

    /**
     * 读取已缓存的全本总结；没有时尝试复用同一本书的伴读档案（共享抽取，不额外调 AI）。
     */
    suspend fun loadCached(bookUrl: String): BookTimeline? {
        val art = runCatching {
            aiArtifactGateway.observeBookArtifacts(bookUrl, TASK_FINAL).first()
        }.getOrNull().orEmpty()
            .filter { it.status == AiArtifact.STATUS_SUCCESS && !it.output.isNullOrBlank() && it.promptHash == PROMPT_VERSION }
            .maxByOrNull { it.updatedAt }
        if (art != null) {
            val timeline = runCatching { BookTimeline.fromJson(art.output.orEmpty()) }.getOrNull()
            if (timeline != null && (timeline.events.isNotEmpty() || timeline.span.isNotBlank())) return timeline
        }
        return loadFromArchive(bookUrl)
    }

    /**
     * 共享抽取：伴读档案（archive_final）已经按 10 章一块抽过事件，直接转成时间线展示并写回全本总结缓存，
     * 避免同一本书为了「全本总结」再整本调一次 AI。用户点「重新生成」仍会走完整 AI 流程。
     */
    private suspend fun loadFromArchive(bookUrl: String): BookTimeline? {
        val art = runCatching {
            aiArtifactGateway.observeBookArtifacts(bookUrl, ARCHIVE_TASK_FINAL).first()
        }.getOrNull().orEmpty()
            .filter { it.status == AiArtifact.STATUS_SUCCESS && !it.output.isNullOrBlank() }
            .maxByOrNull { it.updatedAt } ?: return null
        val archive = runCatching { BookArchive.fromJson(art.output.orEmpty()) }.getOrNull() ?: return null
        val timeline = archiveToTimeline(archive) ?: return null
        val now = System.currentTimeMillis()
        runCatching {
            aiArtifactGateway.upsertArtifact(
                AiArtifact(
                    id = "${bookUrl}_$TASK_FINAL",
                    taskType = TASK_FINAL,
                    bookUrl = bookUrl,
                    chapterIndex = archive.analyzedTo,
                    contentHash = MD5Utils.md5Encode("book_timeline|archive|${archive.analyzedTo}|${timeline.events.size}"),
                    promptHash = PROMPT_VERSION,
                    modelProfileId = "archive_share",
                    status = AiArtifact.STATUS_SUCCESS,
                    output = timeline.toJson(),
                    createdAt = now,
                    updatedAt = now,
                )
            )
        }
        Log.i(TAG, "share from archive analyzedTo=${archive.analyzedTo}/${archive.totalChapters} events=${timeline.events.size} eras=${timeline.eras.size}")
        return timeline
    }

    /** 伴读档案 → 全本总结时间线（阶段=年代段，档案事件=时间线事件）。 */
    private fun archiveToTimeline(a: BookArchive): BookTimeline? {
        val evs = a.events.filter { it.text.isNotBlank() }
        if (evs.isEmpty()) return null
        val stages = a.stages
        val eras = if (stages.isNotEmpty()) {
            stages.map { s ->
                BookTimelineEra(
                    name = s.name.ifBlank { "第${s.from}–${s.to}章" },
                    scene = "第${s.from}–${s.to}章",
                )
            }
        } else {
            listOf(BookTimelineEra("已分析章节", "第1–${a.analyzedTo}章"))
        }
        val maxEra = eras.lastIndex
        val events = evs.map { e ->
            val text = e.text.trim()
            val long = text.length > 26
            val title = if (long) text.take(26).trimEnd('，', '。', '、', '；', ' ', ',') + "…" else text
            val era = when {
                stages.isEmpty() -> 0
                else -> stages.indexOfLast { e.chapter >= it.from }.takeIf { it >= 0 }
                    ?: e.stage.coerceIn(0, stages.lastIndex)
            }.coerceIn(0, maxEra)
            BookTimelineEvent(
                time = "",
                title = title,
                people = e.people,
                summary = if (long) text else "",
                impact = "",
                fromChapter = e.chapter.coerceAtLeast(1),
                toChapter = e.chapter.coerceAtLeast(1),
                backfill = e.backfill,
                revealChapter = e.reveal.takeIf { it > 0 },
                era = era,
            )
        }.sortedWith(compareBy<BookTimelineEvent> { it.fromChapter }.thenBy { it.backfill })
        val span = buildString {
            append("第 1–${a.analyzedTo.coerceAtLeast(1)} 章")
            if (a.totalChapters > a.analyzedTo && a.totalChapters > 0) {
                append("（全书 ${a.totalChapters} 章，已分析至第 ${a.analyzedTo} 章）")
            }
            append(" · 复用伴读档案抽取结果")
        }
        return BookTimeline(span = span, eras = eras, events = events)
    }

    /**
     * 生成（或重新生成）整本书的时间线。
     * @param force true = 忽略块缓存与旧结果，从头重新分析；false = 复用到内容未变的块缓存。
     */
    suspend fun generate(
        book: Book,
        force: Boolean = false,
        onProgress: (Progress) -> Unit = {},
    ): BookTimeline = withContext(Dispatchers.IO) {
        if (!book.isLocal) error("全本总结仅支持本地 EPUB / TXT 书籍")
        val preset = resolvePreset()
            ?: error("还没有配置 AI 模型，请先在「AI 设置」中添加文本模型并设为默认")
        val chapters = bookRepository.getChapters(book.bookUrl)
            .filter { !it.isVolume }
            .sortedBy { it.index }
        if (chapters.isEmpty()) error("这本书还没有解析出章节，请先打开一次书籍刷新目录后再试")
        val totalCh = chapters.size
        // 章节号用 BookChapter.index + 1（含卷目录占位，与阅读页跳转口径一致）
        val chapterNoMax = chapters.maxOf { it.index } + 1

        // ---------- 读取章节正文 ----------
        onProgress(Progress("正在读取章节正文…", 0, totalCh))
        val sections = ArrayList<Pair<BookChapter, String>>(totalCh)
        chapters.forEachIndexed { i, ch ->
            val text = readPlainContent(book, ch)
            if (text.isNotBlank()) sections.add(ch to text)
            if ((i + 1) % 8 == 0 || i == chapters.lastIndex) {
                onProgress(Progress("正在读取章节正文…", i + 1, totalCh))
            }
        }
        if (sections.isEmpty()) error("没有读到可用的章节正文，无法生成全本总结")
        Log.i(TAG, "sections=${sections.size}/$totalCh")
        sections.forEachIndexed { i, (ch, body) ->
            if (i < 2 || i == sections.size / 2 || i == sections.lastIndex) {
                Log.i(TAG, "sec[$i] idx=${ch.index} title=${ch.title} len=${body.length} head=${body.take(60).replace("\n", "/")}")
            }
        }

        // ---------- 分块 ----------
        val chunks = buildChunks(sections)
        if (chunks.isEmpty()) error("章节内容过短，无法生成全本总结")
        chunks.forEach { ck ->
            Log.i(TAG, "chunk#${ck.order} ${ck.fromChapter}-${ck.toChapter} len=${ck.text.length} hash=${ck.hash} head=${ck.text.take(90).replace("\n", "/")}")
        }
        val chunkCache = if (force) emptyMap() else loadChunkCache(book.bookUrl)

        // ---------- 阶段 1：逐块抽取事件 ----------
        val chunkResults = arrayOfNulls<List<RawEvent>>(chunks.size)
        val lastError = AtomicReference<String?>(null)
        val done1 = AtomicInteger(0)
        val sem1 = Semaphore(CONCURRENCY)
        onProgress(Progress("分析剧情事件…", 0, chunks.size))
        coroutineScope {
            chunks.forEachIndexed { idx, ck ->
                launch {
                    try {
                        val cached = chunkCache[ck.order]?.takeIf { it.first == "${ck.hash}|$PROMPT_VERSION" }?.second
                        val events: List<RawEvent>? = if (cached != null) {
                            parseRawEvents(cached).also { Log.i(TAG, "chunk#${ck.order} cacheHit events=${it?.size}") }
                        } else {
                            extractChunkEvents(preset, book, ck, totalCh, sem1, lastError)?.also { evs ->
                                persistChunk(book.bookUrl, ck, preset.model.id, evs)
                            }
                        }
                        if (events != null) {
                            chunkResults[idx] = clampEvents(events, ck.fromChapter, ck.toChapter)
                            Log.i(TAG, "chunk#${ck.order} ok events=${events.size}")
                        } else {
                            Log.w(TAG, "chunk#${ck.order} FAILED err=${lastError.get()}")
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        lastError.set(e.message)
                        Log.w(TAG, "chunk#${ck.order} EX ${e.message}")
                    } finally {
                        onProgress(Progress("分析剧情事件…", done1.incrementAndGet(), chunks.size))
                    }
                }
            }
        }
        // 第一轮未成功的块：串行补跑（避免并发限流），仍失败则明确报错，不拿残缺结果硬出时间线
        if (chunkResults.any { it == null }) {
            Log.w(TAG, "first pass missing=${chunkResults.count { it == null }}, retrying sequentially")
            for (idx in chunks.indices) {
                if (chunkResults[idx] != null) continue
                val ck = chunks[idx]
                var evs: List<RawEvent>? = null
                var attempt = 0
                while (evs == null && attempt < 2) {
                    attempt++
                    if (attempt > 1) delay(2500L)
                    evs = extractChunkEvents(preset, book, ck, totalCh, Semaphore(1), lastError)
                    if (evs != null) {
                        evs = clampEvents(evs, ck.fromChapter, ck.toChapter)
                        persistChunk(book.bookUrl, ck, preset.model.id, evs)
                        chunkResults[idx] = evs
                    }
                }
                Log.i(TAG, "retry chunk#${ck.order} attempt=$attempt -> ${evs?.size ?: -1}")
            }
        }
        val okChunks = chunkResults.count { it != null }
        if (okChunks == 0) {
            val reason = lastError.get()?.takeIf { it.isNotBlank() }
            error(if (reason != null) "AI 分析失败：$reason" else "AI 没有返回可用的剧情事件，请检查模型配置后重试")
        }
        val missing = chunks.indices.filter { chunkResults[it] == null }
        if (missing.isNotEmpty()) {
            val ranges = missing.joinToString("、") { "第 ${chunks[it].fromChapter}-${chunks[it].toChapter} 章" }
            val reason = lastError.get()?.takeIf { it.isNotBlank() }
            error("部分章节分析失败：$ranges" + (reason?.let { "（$it）" } ?: "") + "。已完成的段落已缓存，重试将只补失败部分。")
        }

        // ---------- 阶段 2：分组归并 ----------
        val groups = chunks.indices.chunked(GROUP_SIZE)
        val units = arrayOfNulls<List<RawEvent>>(groups.size)
        val done2 = AtomicInteger(0)
        val sem2 = Semaphore(CONCURRENCY)
        onProgress(Progress("归并阶段事件…", 0, groups.size))
        coroutineScope {
            groups.forEachIndexed { gi, idxs ->
                launch {
                    try {
                        val groupChunks = idxs.map { chunks[it] }
                        val groupEvents = idxs.map { i -> chunkResults[i].orEmpty() }
                        val lo = groupChunks.first().fromChapter
                        val hi = groupChunks.last().toChapter
                        val flat = groupEvents.flatten()
                        // 回溯/前史事件不参与归并（模型归并时几乎总会把它们当次要事件删掉），归并完再原样拼回
                        val backs = flat.filter { it.backfill }
                        val mains = flat.filter { !it.backfill }
                        val mergedMains: List<RawEvent> = if (mains.size <= DIRECT_PASS_EVENTS) {
                            mains
                        } else {
                            val lines = mains.map { it.toLine() }
                            sem2.withPermit {
                                mergeEventsLines(preset, book, lines, lo, hi, "分段抽取的事件")
                            } ?: mains
                        }
                        units[gi] = mergedMains + backs
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        units[gi] = idxs.flatMap { i -> chunkResults[i].orEmpty() }
                    } finally {
                        onProgress(Progress("归并阶段事件…", done2.incrementAndGet(), groups.size))
                    }
                }
            }
        }
        var unitList: List<List<RawEvent>> = units.map { it ?: emptyList() }.filter { it.isNotEmpty() }
        if (unitList.isEmpty()) error("未能整理出剧情事件，请重试")

        // ---------- 阶段 3：若总量仍超上限，继续多级归并 ----------
        var mergeRound = 0
        while (unitList.size > 1 && unitList.sumOf { it.size } > MAX_FINAL_INPUT && mergeRound < 6) {
            mergeRound++
            val batches = unitList.chunked(MERGE_FACTOR)
            onProgress(Progress("压缩合并事件清单（第 $mergeRound 轮）…", 0, batches.size))
            val next = arrayOfNulls<List<RawEvent>>(batches.size)
            val doneM = AtomicInteger(0)
            val semM = Semaphore(CONCURRENCY)
            coroutineScope {
                batches.forEachIndexed { bi, batch ->
                    launch {
                        try {
                            val flat = batch.flatten()
                            val backs = flat.filter { it.backfill }
                            val mains = flat.filter { !it.backfill }
                            val lo = mains.minOfOrNull { it.from } ?: 1
                            val hi = mains.maxOfOrNull { it.to } ?: lo
                            next[bi] = if (batch.size == 1 || mains.size <= DIRECT_PASS_EVENTS) {
                                flat
                            } else {
                                semM.withPermit {
                                    mergeEventsLines(preset, book, mains.map { it.toLine() }, lo, hi, "归并后的事件")
                                }?.let { it + backs } ?: flat
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            next[bi] = batch.flatten()
                        } finally {
                            onProgress(Progress("压缩合并事件清单（第 $mergeRound 轮）…", doneM.incrementAndGet(), batches.size))
                        }
                    }
                }
            }
            unitList = next.map { it ?: emptyList() }.filter { it.isNotEmpty() }
        }

        // ---------- 阶段 4：最终整编成时间线 ----------
        val candidates: List<Pair<String, RawEvent>> = unitList.flatten().mapIndexed { i, ev ->
            "E${i + 1}" to ev
        }
        onProgress(Progress("整编全书时间线…", 0, 1))
        var timeline = requestFinalTimeline(preset, book, candidates, chapterNoMax, FINAL_MAX_EVENTS)
        if (timeline == null) {
            // 输出被截断 / JSON 不完整时，减少事件上限重试一次
            timeline = requestFinalTimeline(preset, book, candidates, chapterNoMax, FINAL_RETRY_EVENTS)
        }
        // 最后兜底：直接使用归并后的候选事件（按章节顺序，单年代）
        // 章节号对齐到真实章节（有卷目录占位时，模型给出的号可能落在卷目录的 index 上）
        val resolved = timeline ?: fallbackTimeline(candidates.map { it.second }, chapterNoMax)
        var result = snapTimelineChapterNos(resolved, chapters.map { it.index + 1 }.toSet())
        // 回溯事件兜底：整编模型若仍漏掉回溯候选，补回时间线最前面（归到第 0 个年代）
        val missingBacks = candidates.map { it.second }.filter { bk ->
            bk.backfill && bk.time.isNotBlank() && result.events.none { ev ->
                ev.title == bk.title || ev.title.contains(bk.title) || bk.title.contains(ev.title)
            }
        }
        if (missingBacks.isNotEmpty()) {
            val patched = missingBacks.map { bk ->
                BookTimelineEvent(
                    time = bk.time,
                    title = bk.title,
                    people = bk.people,
                    summary = bk.summary,
                    impact = bk.impact,
                    fromChapter = bk.from.coerceIn(0, chapterNoMax),
                    toChapter = bk.to.coerceIn(0, chapterNoMax),
                    backfill = true,
                    revealChapter = (bk.reveal ?: bk.from).coerceIn(1, chapterNoMax),
                    era = 0,
                )
            }
            result = result.copy(events = patched + result.events)
            Log.i(TAG, "patched ${patched.size} missing backfill: ${patched.joinToString("；") { "${it.time}|${it.title}" }}")
        }
        result = normalizeEras(result)
        Log.i(TAG, "final ok=${timeline != null} candidates=${candidates.size} events=${result.events.size} eras=${result.eras.size} people=${result.people.size} span=${result.span}")

        // ---------- 写最终结果缓存 ----------
        val now = System.currentTimeMillis()
        val contentHash = MD5Utils.md5Encode("book_timeline|$totalCh|${chapters.first().title}|${chapters.last().title}")
        runCatching {
            aiArtifactGateway.upsertArtifact(
                AiArtifact(
                    id = "${book.bookUrl}_$TASK_FINAL",
                    taskType = TASK_FINAL,
                    bookUrl = book.bookUrl,
                    chapterIndex = totalCh,
                    contentHash = contentHash,
                    promptHash = PROMPT_VERSION,
                    modelProfileId = preset.model.id,
                    status = AiArtifact.STATUS_SUCCESS,
                    output = result.toJson(),
                    createdAt = now,
                    updatedAt = now,
                )
            )
        }
        onProgress(Progress("完成", 1, 1))
        result
    }

    // ---------------------------------------------------------------------
    // 读取 / 分块 / 缓存
    // ---------------------------------------------------------------------

    private suspend fun readPlainContent(book: Book, chapter: BookChapter): String {
        val raw = runCatching { BookHelp.getContent(book, chapter) }.getOrNull()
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

    private data class Chunk(
        val order: Int,
        /** 1-based，含。 */
        val fromChapter: Int,
        /** 1-based，含。 */
        val toChapter: Int,
        val text: String,
        val hash: String,
    )

    private fun buildChunks(sections: List<Pair<BookChapter, String>>): List<Chunk> {
        val out = ArrayList<Chunk>()
        val items = ArrayList<Pair<BookChapter, String>>()
        var chars = 0
        fun flush() {
            if (items.isEmpty()) return
            val from = items.first().first.index + 1
            val to = items.last().first.index + 1
            val text = buildString {
                items.forEach { (ch, body) ->
                    append("第 ${ch.index + 1} 章 《${ch.title.trim()}》\n")
                    append(body.trim())
                    append("\n\n")
                }
            }.trim()
            out.add(Chunk(out.size, from, to, text, MD5Utils.md5Encode(text)))
            items.clear()
            chars = 0
        }
        sections.forEach { (ch, body) ->
            val pieceLen = body.length + ch.title.length + 16
            val wouldExceed = chars + pieceLen > MAX_CHARS_PER_CHUNK
            val chaptersFull = items.size >= MAX_CHAPTERS_PER_CHUNK
            if (items.isNotEmpty() && (wouldExceed || chaptersFull)) flush()
            items.add(ch to body)
            chars += pieceLen
        }
        flush()
        return out
    }

    private suspend fun loadChunkCache(bookUrl: String): Map<Int, Pair<String, String>> {
        val list = runCatching {
            aiArtifactGateway.observeBookArtifacts(bookUrl, TASK_CHUNK).first()
        }.getOrDefault(emptyList())
        return list
            .filter { it.status == AiArtifact.STATUS_SUCCESS && it.chapterIndex != null && !it.output.isNullOrBlank() }
            .associate { (it.chapterIndex ?: -1) to (it.contentHash to it.output.orEmpty()) }
    }

    private suspend fun persistChunk(bookUrl: String, chunk: Chunk, modelId: String, events: List<RawEvent>) {
        val now = System.currentTimeMillis()
        runCatching {
            aiArtifactGateway.upsertArtifact(
                AiArtifact(
                    id = "${bookUrl}_${TASK_CHUNK}_${chunk.order}",
                    taskType = TASK_CHUNK,
                    bookUrl = bookUrl,
                    chapterIndex = chunk.order,
                    contentHash = "${chunk.hash}|$PROMPT_VERSION",
                    promptHash = PROMPT_VERSION,
                    modelProfileId = modelId,
                    status = AiArtifact.STATUS_SUCCESS,
                    output = eventsToJson(events),
                    createdAt = now,
                    updatedAt = now,
                )
            )
        }
    }

    // ---------------------------------------------------------------------
    // 各阶段 AI 调用
    // ---------------------------------------------------------------------

    private suspend fun extractChunkEvents(
        preset: AiTaskPresetConfig,
        book: Book,
        chunk: Chunk,
        totalCh: Int,
        sem: Semaphore,
        lastError: AtomicReference<String?>,
    ): List<RawEvent>? {
        val base = buildString {
            append("以下是《${book.name}》第 ${chunk.fromChapter}-${chunk.toChapter} 章（全书共 $totalCh 章）的正文节选：\n\n")
            append(chunk.text.take(MAX_INPUT_CHARS_PER_CHUNK))
            append("\n\n请提取事件并输出 JSON 数组。")
        }
        return sem.withPermit {
            val out = callAi(preset, CHUNK_SYSTEM_PROMPT, base, 4096, lastError)
            var main: List<RawEvent>? = null
            if (out != null) {
                main = parseEventsText(out.text)
                if (main.isNullOrEmpty()) {
                    // 解析失败：追加一句要求重发纯 JSON，再试一次
                    val strict = base + "\n\n注意：上一次输出不是合法 JSON。这次只输出一个 JSON 数组本身，不要任何解释或代码块标记。"
                    val out2 = callAi(preset, CHUNK_SYSTEM_PROMPT, strict, 4096, lastError)
                    if (out2 != null) {
                        main = parseEventsText(out2.text)
                    }
                }
            }
            if (main.isNullOrEmpty()) return@withPermit null
            // 没有时间的事件（模型对抒情/过场句的误抽）直接丢弃，避免时间线出现「未注明」垃圾事件
            val mainClamped = clampEvents(main, chunk.fromChapter, chunk.toChapter)
                .filter { it.time.isNotBlank() }
                .ifEmpty { clampEvents(main, chunk.fromChapter, chunk.toChapter) }
            // 主线抽取通常会把卷首/回忆/遗言里的前史大事并进当前事件，这里单独补扫一遍「前史/回溯事件」
            val backfill = runCatching {
                extractBackfillEvents(preset, book, chunk, totalCh, mainClamped)
            }.getOrElse {
                Log.w(TAG, "chunk#${chunk.order} backfill scan error: ${it.message}")
                emptyList()
            }
            if (backfill.isNotEmpty()) {
                Log.i(TAG, "chunk#${chunk.order} backfill +${backfill.size}: ${backfill.joinToString("；") { "${it.time}|${it.title}|rv${it.reveal}" }}")
            }
            clampEvents(mainClamped + backfill, chunk.fromChapter, chunk.toChapter)
        }
    }

    /**
     * 补扫「前史/回溯事件」：只在前史线索命中时多调用一次模型；结果再按年代（必须早于本块主线事件的最早年份）
     * 与标题去重过滤，避免把当前主线事件误标成回溯。
     */
    private suspend fun extractBackfillEvents(
        preset: AiTaskPresetConfig,
        book: Book,
        chunk: Chunk,
        totalCh: Int,
        mainEvents: List<RawEvent>,
    ): List<RawEvent> {
        if (!BACKFILL_CUE.containsMatchIn(chunk.text)) return emptyList()
        val user = buildString {
            append("以下是《${book.name}》第 ${chunk.fromChapter}-${chunk.toChapter} 章（全书共 $totalCh 章）的正文节选（只找前史/回溯事件）：\n\n")
            append(chunk.text.take(MAX_INPUT_CHARS_PER_CHUNK))
            append("\n\n请输出 JSON 数组。")
        }
        val out = callAi(preset, BACKFILL_SYSTEM_PROMPT, user, 2048, null) ?: return emptyList()
        val json = extractJson(out.text, '[', ']') ?: return emptyList()
        val arr = runCatching { JsonParser.parseString(json).asJsonArray }.getOrNull() ?: return emptyList()
        val baseYear = mainEvents.mapNotNull { parseYearNumber(it.time) }.minOrNull()
        val mainTitles = mainEvents.map { it.title }
        val kept = ArrayList<RawEvent>()
        arr.forEach { el ->
            val o = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
            val title = o.str("ti").ifBlank { o.str("title") }
            if (title.isBlank()) return@forEach
            val f = o.intOrFirst("f").let { if (it > 0) it else o.intOrFirst("from") }
            val rv = o.intOrFirst("rv").let { if (it > 0) it else f }
            val ev = RawEvent(
                time = o.str("t").ifBlank { o.str("time") }.take(24),
                title = title.take(24),
                people = o.stringArray("p").map { it.take(20) }.filter { it.isNotBlank() }.distinct().take(5),
                summary = o.str("s").ifBlank { o.str("summary") }.take(200),
                impact = o.str("im").ifBlank { o.str("impact") }.take(100),
                from = f,
                to = if (f > 0) f else o.intOrFirst("to"),
                backfill = true,
                reveal = rv.takeIf { it > 0 },
            )
            val y = parseYearNumber(ev.time)
            val okYear = when {
                y != null && baseYear != null -> y < baseYear
                y != null -> true
                baseYear == null -> true
                else -> false // 有绝对纪年而这条没写清过去年份 → 不可靠，丢弃
            }
            val dupTitle = mainTitles.any { t -> t == ev.title || t.contains(ev.title) || ev.title.contains(t) }
            if (okYear && !dupTitle && ev.time.isNotBlank()) kept.add(ev)
        }
        return kept.take(4)
    }

    private fun JsonObject.intOrFirst(key: String): Int {
        val el = get(key) ?: return 0
        if (el.isJsonNull) return 0
        if (el.isJsonArray) {
            val first = el.asJsonArray.firstOrNull { it.isJsonPrimitive } ?: return 0
            return runCatching { first.asInt }.getOrDefault(0)
        }
        return runCatching { el.asInt }.getOrDefault(0)
    }

    /** 从「大陆纪一百三十八年」「三百年前」「崇祯三年」等时间里取出数字年份；取值时优先取带「年」的汉字数字段。 */
    private fun parseYearNumber(time: String): Int? {
        val t = time.trim()
        if (t.isEmpty()) return null
        val cnMatch = Regex("[零〇○一二两三四五六七八九十百千万]+(?=年)").find(t)?.value
        if (cnMatch != null) return cnToInt(cnMatch)
        val arabic = Regex("\\d{1,4}(?=\\s*年)").find(t)?.value?.toIntOrNull()
        if (arabic != null) return arabic
        // 纯数字时间（如「1015」）
        return Regex("^\\d{1,4}$").find(t)?.value?.toIntOrNull()
    }

    private fun cnToInt(s: String): Int? {
        val digits = mapOf(
            '零' to 0, '〇' to 0, '○' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3,
            '四' to 4, '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9,
        )
        val units = mapOf('十' to 10, '百' to 100, '千' to 1000, '万' to 10000)
        if (s.none { it in units }) {
            // 逐位读法：「一零零七」「一九九八」
            var v = 0
            for (ch in s) {
                val d = digits[ch] ?: return null
                v = v * 10 + d
            }
            return v
        }
        var total = 0
        var section = 0
        var num = 0
        for (ch in s) {
            val d = digits[ch]
            if (d != null) {
                num = d
            } else {
                val u = units[ch] ?: return null
                if (u == 10000) {
                    total += (section + num) * u
                    section = 0
                    num = 0
                } else {
                    section += (if (num == 0) 1 else num) * u
                    num = 0
                }
            }
        }
        return total + section + num
    }

    /**
     * 把若干条事件清单文本归并成更精炼的一批事件（≤ [MERGE_GROUP_MAX] 条）。
     * 返回 null 表示调用或解析失败（上层会退回原始清单）。
     */
    private suspend fun mergeEventsLines(
        preset: AiTaskPresetConfig,
        book: Book,
        lines: List<String>,
        lo: Int,
        hi: Int,
        label: String,
    ): List<RawEvent>? {
        if (lines.isEmpty()) return emptyList()
        val user = buildString {
            append("《${book.name}》第 $lo-$hi 章的$label（共 ${lines.size} 条，按章节顺序）：\n\n")
            lines.forEach { append(it).append('\n') }
            append("\n请归并去重后输出 JSON 对象 {\"events\":[...]}。")
        }
        val out = callAi(preset, mergeSystemPrompt(), user, 4096, null) ?: return null
        val obj = extractJson(out.text, '{', '}')?.let {
            runCatching { JsonParser.parseString(it).asJsonObject }.getOrNull()
        }
        val arr: JsonArray = obj?.get("events")?.takeIf { it.isJsonArray }?.asJsonArray
            ?: extractJson(out.text, '[', ']')?.let {
                runCatching { JsonParser.parseString(it).asJsonArray }.getOrNull()
            }
            ?: return null
        val events = parseRawEvents(arr.toString()) ?: return null
        if (events.isEmpty()) return null
        return clampEvents(events, lo, hi)
            .distinctBy { it.title + "|" + it.from }
            .take(MERGE_GROUP_MAX)
    }

    private suspend fun requestFinalTimeline(
        preset: AiTaskPresetConfig,
        book: Book,
        candidates: List<Pair<String, RawEvent>>,
        totalCh: Int,
        maxEvents: Int,
    ): BookTimeline? {
        if (candidates.isEmpty()) return null
        val user = buildString {
            append("《${book.name}》共 $totalCh 章。候选事件清单如下（按章节顺序，不是时间顺序）：\n\n")
            candidates.forEach { (id, ev) -> append(id).append(" | ").append(ev.toLine()).append('\n') }
            append("\n请整编为按故事内真实时间排序的最终时间线，输出 JSON 对象。")
        }
        val out = callAi(preset, finalSystemPrompt(maxEvents, totalCh), user, 4096, null) ?: return null
        if (out.truncated) return null
        return parseFinalTimeline(out.text, candidates, totalCh)
    }

    private fun parseFinalTimeline(
        text: String,
        candidates: List<Pair<String, RawEvent>>,
        totalCh: Int,
    ): BookTimeline? {
        val json = extractJson(text, '{', '}') ?: return null
        val root = runCatching { JsonParser.parseString(json).asJsonObject }.getOrNull() ?: return null
        val byId = candidates.toMap()
        val eras = ArrayList<BookTimelineEra>()
        root.get("eras")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { el ->
            val o = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
            val name = o.str("name").ifBlank { o.str("label") }
            if (name.isNotBlank()) {
                eras.add(BookTimelineEra(name.take(16), o.str("scene").take(24)))
            }
        }
        if (eras.isEmpty()) eras.add(BookTimelineEra("全书"))
        val events = ArrayList<BookTimelineEvent>()
        root.get("events")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { el ->
            val o = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
            val idRaw = o.str("id").ifBlank { o.str("e") }.ifBlank { o.str("ref") }
            val refs = idRaw.split("+", ",", "，", "、", " ")
                .map { it.trim().uppercase() }
                .filter { it.isNotEmpty() }
            val matched = refs.mapNotNull { byId[it] }
            val base = matched.firstOrNull()
            val title = o.str("ti").ifBlank { o.str("title") }.ifBlank { base?.title.orEmpty() }.trim()
            if (title.isBlank()) return@forEach
            val from = matched.minOfOrNull { it.from } ?: base?.from ?: 0
            val to = matched.maxOfOrNull { it.to } ?: base?.to ?: from
            val people = o.stringArray("p").ifEmpty { base?.people.orEmpty() }.distinct().take(6)
            val firstBack = matched.firstOrNull { it.backfill }
            val backfill = o.bool("b") || firstBack != null
            val rvRaw = o.int("rv").takeIf { it > 0 }
                ?: if (backfill) (firstBack?.reveal ?: firstBack?.from ?: base?.reveal ?: base?.from) else null
            val era = o.int("era").coerceIn(0, eras.lastIndex)
            events.add(
                BookTimelineEvent(
                    time = o.str("t").ifBlank { base?.time.orEmpty() }.take(24),
                    title = title.take(24),
                    people = people,
                    summary = o.str("s").ifBlank { base?.summary.orEmpty() }.take(200),
                    impact = o.str("im").ifBlank { base?.impact.orEmpty() }.take(100),
                    fromChapter = from.coerceIn(0, totalCh),
                    toChapter = to.coerceIn(0, totalCh),
                    backfill = backfill,
                    revealChapter = rvRaw?.coerceIn(1, totalCh),
                    era = era,
                )
            )
        }
        if (events.isEmpty()) return null
        return BookTimeline(
            span = root.str("span").take(60),
            eras = eras,
            events = events,
        )
    }

    /**
     * 修正年代归属：模型偶尔把大量事件都标到同一个年代、留下空年代。
     * 能按「事件时间里的年份 == 年代名里的年份」唯一匹配时以代码为准；再去掉没有任何事件的空年代并重排下标。
     */
    private fun normalizeEras(tl: BookTimeline): BookTimeline {
        if (tl.eras.isEmpty() || tl.events.isEmpty()) return tl
        val eraYears = tl.eras.map { parseYearNumber(it.name) }
        val mapped = tl.events.map { ev ->
            val y = parseYearNumber(ev.time)
            val idx = if (y != null) eraYears.indexOfFirst { it == y } else -1
            if (idx >= 0) ev.copy(era = idx) else ev.copy(era = ev.era.coerceIn(0, tl.eras.lastIndex))
        }
        val used = mapped.map { it.era }.toSet()
        if (used.isEmpty() || used.size == tl.eras.size) return tl.copy(events = mapped)
        val keepIdx = tl.eras.indices.filter { it in used }
        val remap = keepIdx.withIndex().associate { (newI, oldI) -> oldI to newI }
        val newEras = keepIdx.map { tl.eras[it] }
        val newEvents = mapped.map { ev -> ev.copy(era = remap[ev.era] ?: 0) }
        Log.i(TAG, "normalizeEras dropped ${tl.eras.size - newEras.size} empty eras")
        return tl.copy(eras = newEras, events = newEvents)
    }

    private fun snapTimelineChapterNos(timeline: BookTimeline, chapterNos: Set<Int>): BookTimeline {
        if (chapterNos.isEmpty()) return timeline
        val sorted = java.util.TreeSet(chapterNos)
        fun snap(no: Int): Int {
            if (no <= 0) return sorted.first()
            if (sorted.contains(no)) return no
            val lower = sorted.floor(no)
            val higher = sorted.ceiling(no)
            return when {
                lower == null -> higher ?: no
                higher == null -> lower
                no - lower <= higher - no -> lower
                else -> higher
            }
        }
        return timeline.copy(
            events = timeline.events.map { ev ->
                val f = snap(ev.fromChapter)
                val t = snap(ev.toChapter)
                ev.copy(
                    fromChapter = minOf(f, t),
                    toChapter = maxOf(f, t),
                    revealChapter = ev.revealChapter?.let { snap(it) },
                )
            }
        )
    }

    private fun fallbackTimeline(events: List<RawEvent>, totalCh: Int): BookTimeline {
        val sorted = events.sortedWith(compareBy({ it.from }, { it.to })).take(FALLBACK_MAX_EVENTS)
        return BookTimeline(
            span = "共 $totalCh 章",
            eras = listOf(BookTimelineEra("全书")),
            events = sorted.map { ev ->
                BookTimelineEvent(
                    time = ev.time,
                    title = ev.title,
                    people = ev.people,
                    summary = ev.summary,
                    impact = ev.impact,
                    fromChapter = ev.from.coerceIn(0, totalCh),
                    toChapter = ev.to.coerceIn(0, totalCh),
                    backfill = ev.backfill,
                    revealChapter = ev.reveal,
                    era = 0,
                )
            },
        )
    }

    // ---------------------------------------------------------------------
    // AI 基础调用
    // ---------------------------------------------------------------------

    private data class AiOutcome(val text: String, val truncated: Boolean)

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
                val truncated = runCatching {
                    val raw = response.rawBody.orEmpty()
                    Regex("\"finish_reason\"\\s*:\\s*\"(length|max_tokens)\"").containsMatchIn(raw)
                }.getOrDefault(false)
                return AiOutcome(response.text, truncated)
            }
            val msg = result.exceptionOrNull()?.message?.takeIf { it.isNotBlank() } ?: "AI 返回了空内容"
            Log.w(TAG, "callAi attempt=$attempt failed: ${msg.take(200)}")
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

    private suspend fun resolvePreset(): AiTaskPresetConfig? =
        aiProfileGateway.getTaskPreset(AiTaskType.SUMMARIZE_BOOK)
            ?: aiProfileGateway.getTaskPreset(AiTaskType.RECAP)
            ?: aiProfileGateway.getTaskPreset(AiTaskType.SUMMARIZE_CHAPTER)
            ?: aiProfileGateway.getTaskPreset(AiTaskType.CHAT)
            ?: aiProfileGateway.getTaskPreset(AiTaskType.TRANSLATE_CHAPTER)

    // ---------------------------------------------------------------------
    // 事件 JSON 解析 / 序列化
    // ---------------------------------------------------------------------

    private data class RawEvent(
        val time: String = "",
        val title: String = "",
        val people: List<String> = emptyList(),
        val summary: String = "",
        val impact: String = "",
        val from: Int = 0,
        val to: Int = 0,
        val backfill: Boolean = false,
        val reveal: Int? = null,
    ) {
        fun toJson(): JsonObject = JsonObject().apply {
            addProperty("t", time)
            addProperty("ti", title)
            add("p", JsonArray().apply { people.forEach { add(it) } })
            addProperty("s", summary)
            addProperty("im", impact)
            addProperty("f", from)
            addProperty("to", to)
            addProperty("b", backfill)
            if (reveal != null) addProperty("rv", reveal) else add("rv", com.google.gson.JsonNull.INSTANCE)
        }

        fun toLine(): String {
            val bf = if (backfill) {
                "是" + (reveal?.let { "（正文第${it}章揭示）" } ?: "")
            } else {
                "否"
            }
            return "第${from}-${to}章 | 时间：${time.ifBlank { "未注明" }} | 标题：$title | " +
                "人物：${people.joinToString("、").ifBlank { "无" }} | 经过：$summary | " +
                "影响：${impact.ifBlank { "无" }} | 回溯：$bf"
        }
    }

    private fun eventsToJson(events: List<RawEvent>): String =
        JsonArray().apply { events.forEach { add(it.toJson()) } }.toString()

    private fun parseEventsText(text: String): List<RawEvent>? {
        val json = extractJson(text, '[', ']') ?: return null
        return parseRawEvents(json)
    }

    private fun parseRawEvents(jsonText: String): List<RawEvent>? {
        val arr = runCatching { JsonParser.parseString(jsonText).asJsonArray }.getOrNull() ?: return null
        val out = ArrayList<RawEvent>(arr.size())
        arr.forEach { el ->
            val o = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
            val title = o.str("ti").ifBlank { o.str("title") }
            if (title.isBlank()) return@forEach
            out.add(
                RawEvent(
                    time = o.str("t").ifBlank { o.str("time") }.take(24),
                    title = title.take(24),
                    people = o.stringArray("p").map { it.take(20) }.filter { it.isNotBlank() }.distinct().take(5),
                    summary = o.str("s").ifBlank { o.str("summary") }.take(200),
                    impact = o.str("im").ifBlank { o.str("impact") }.take(100),
                    from = o.int("f").let { if (it > 0) it else o.int("from") },
                    to = o.int("to").let { if (it > 0) it else o.int("end") },
                    backfill = o.bool("b"),
                    reveal = o.int("rv").takeIf { it > 0 },
                )
            )
        }
        return if (out.isEmpty()) null else out
    }

    private fun clampEvents(events: List<RawEvent>, lo: Int, hi: Int): List<RawEvent> {
        if (lo <= 0 || hi < lo) return events
        return events.map { ev ->
            var f = ev.from.takeIf { it > 0 } ?: lo
            var t = ev.to.takeIf { it > 0 } ?: f
            if (f > t) {
                val tmp = f; f = t; t = tmp
            }
            f = f.coerceIn(lo, hi)
            t = t.coerceIn(lo, hi)
            ev.copy(
                from = f,
                to = t,
                reveal = if (ev.backfill) (ev.reveal ?: f).coerceIn(lo, hi) else null,
            )
        }
    }

    private fun extractJson(text: String, open: Char, close: Char): String? {
        var t = text.trim()
        if (t.startsWith("```")) {
            t = t.removePrefix("```json").removePrefix("```").removePrefix("JSON").removePrefix("Json")
            val end = t.lastIndexOf("```")
            if (end >= 0) t = t.substring(0, end)
            t = t.trim()
        }
        val start = t.indexOf(open)
        val end = t.lastIndexOf(close)
        if (start < 0 || end <= start) return null
        return t.substring(start, end + 1)
    }

    private fun JsonObject.str(key: String): String {
        val el = get(key) ?: return ""
        if (el.isJsonNull) return ""
        return runCatching { el.asString }.getOrDefault("").trim()
    }

    private fun JsonObject.int(key: String): Int {
        val el = get(key) ?: return 0
        if (el.isJsonNull) return 0
        return runCatching { el.asInt }.getOrDefault(0)
    }

    private fun JsonObject.bool(key: String): Boolean {
        val el = get(key) ?: return false
        if (el.isJsonNull) return false
        return runCatching { el.asBoolean }.getOrDefault(false)
    }

    private fun JsonObject.stringArray(key: String): List<String> =
        get(key)?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { el ->
            el.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asString }.getOrNull() }
                ?.trim()?.takeIf { it.isNotEmpty() }
        } ?: emptyList()

    // ---------------------------------------------------------------------
    // 提示词
    // ---------------------------------------------------------------------

    private fun mergeSystemPrompt(): String = MERGE_SYSTEM_PROMPT.replace("{{MAX}}", MERGE_GROUP_MAX.toString())

    private fun finalSystemPrompt(maxEvents: Int, totalCh: Int): String =
        FINAL_SYSTEM_PROMPT
            .replace("{{MAX_EVENTS}}", maxEvents.toString())
            .replace("{{TOTAL_CH}}", totalCh.toString())

    companion object {
        /** 块抽取结果缓存（ai_artifacts.taskType）。 */
        const val TASK_CHUNK = "book_timeline_chunk"
        /** 最终时间线缓存（ai_artifacts.taskType）。 */
        const val TASK_FINAL = "book_timeline"

        /** 伴读档案最终结果（GenerateBookArchiveUseCase.TASK_FINAL），用于共享抽取 */
        private const val ARCHIVE_TASK_FINAL = "archive_final"

        private const val PROMPT_VERSION = "book_timeline_v3"
        private const val TAG = "WBSummary"
        private const val MAX_CHARS_PER_CHUNK = 11000
        private const val MAX_CHAPTERS_PER_CHUNK = 20
        private const val MAX_INPUT_CHARS_PER_CHUNK = 16000
        private const val CONCURRENCY = 3
        private const val GROUP_SIZE = 6
        private const val MERGE_FACTOR = 4
        private const val MERGE_GROUP_MAX = 32
        private const val DIRECT_PASS_EVENTS = 40
        private const val MAX_FINAL_INPUT = 220
        private const val FINAL_MAX_EVENTS = 50
        private const val FINAL_RETRY_EVENTS = 22
        private const val FALLBACK_MAX_EVENTS = 80
        private const val REQUEST_TIMEOUT_MS = 240_000L

        private val CHUNK_SYSTEM_PROMPT = """
            你是小说剧情时间线整理助手。用户会给出一段小说正文节选（含章节号）。请从中提取「对全书时间线有意义的事件」，输出 JSON。

            输出格式：只输出一个 JSON 数组，数组每个元素是一个事件对象：
            {"t":"故事内时间","ti":"事件标题","p":["人物A","人物B"],"s":"经过","im":"影响","f":起始章号,"to":结束章号,"b":false,"rv":null}

            字段说明：
            - t：事件在故事世界内发生的时间。原文有纪年/年号/日期（如「大陆纪 100 年」「崇祯三年」）必须原样使用；没有则用相对时间（如「开篇前三年」「主角少年时」）；判断不出可留空字符串。
            - ti：事件标题，不超过 12 个字。
            - p：主要人物姓名数组（最多 4 个），没有则空数组。
            - s：事件经过，客观概括：谁做了什么、结果如何，不超过 45 个字。
            - im：对主线/主角的影响或后续意义，不超过 25 个字，无则空字符串。
            - f / to：该事件在原书发生/涉及的起始、结束章节号（正整数，必须在本次给出的章节范围内；不确定就填当前段落所在章号）。
            - b：布尔值。若这段文字讲的是「早于正文开篇时间」的前传、回忆、回溯、上古/前世往事，则为 true；若是「未来的人物回到过去、造成了现在/开篇的某件事」（因果闭环，如穿越者回到过去让自己穿越），同样为 true，否则 false。
            - rv：当 b 为 true 时，填揭示该往事的正文章节号（正整数，在本次给出的章节范围内）；否则 null。

            规则：
            1. 按原文叙述顺序输出；同一件事只保留一条；严禁编造原文没有的情节、人物或时间。
            2. 不要提取日常琐碎细节，只保留推动主线、改变人物命运、揭示世界观/身世/因果的事件。
            3. 文中以卷首记载、回忆、对话转述等方式明确讲到的上古/前传大事（如「某年某祖师封印魔渊」「某年大灾」），也要各自单独列为事件，b 填 true、rv 填当前揭示它的章号，不要只当成背景一笔带过。
            4. 输出 3-10 条事件。
            5. 只输出 JSON 数组本身，不要 Markdown 代码块、不要解释文字。
            6. 使用与原文相同的语言。
        """.trimIndent()

        private val BACKFILL_CUE = Regex(
            "记载|卷首|遗言|壁画|碑文|碑|传说|相传|上古|远古|千年|百年|多年前|当年|回忆|回想|记得|曾经|祖先|祖师|前世|预言|坐化|回到.*年前|穿越|重生|时轮"
        )

        private val BACKFILL_SYSTEM_PROMPT = """
            你是小说时间线助手，只负责找出「前史/回溯事件」，不负责整理主线剧情。

            前史/回溯事件 = 发生在正文开篇年代之前（或明显早于本节所处年代），且由以下方式被转述出来的往事：
            1. 卷首/残卷/古籍/碑文/壁画/遗言/记载 中写明的某年某事；
            2. 人物回忆、对话、传说、预言、旁白 中讲到的「过去某年」发生的大事；
            3. 穿越/重生/时间循环中「从未来回到过去」的那次穿越。

            严格排除（常见错误，务必避免）：
            - 本节正在发生、正在推进的主线事件，即使它在后文被回忆、被证实、被解释，也不是前史事件。
            - 本节人物当下正在经历的危机、战斗、死亡、预言应验，都不是前史事件。
            - 拿不准是否属于前史时，不要输出。

            每条必须带原文明确写出的过去年份（如 t="大陆纪一百年"、「三百年前」），且该年份必须早于本节当前所处的年代；写不出明确过去年份的不要输出。
            输出格式：只输出 JSON 数组本身，元素为：
            {"t":"过去的年份","ti":"标题不超过12字","p":["人物"],"s":"经过不超过45字","im":"影响不超过25字，可空","f":12,"to":12,"b":true,"rv":12}
            其中 f、to、rv 都填当前给出的章号（单个整数，不要写成数组），不是过去年份对应的章号；b 固定为 true。
            如果本节没有明确的前史/回溯事件，只输出 []。
        """.trimIndent()

        private val MERGE_SYSTEM_PROMPT = """
            你是小说剧情时间线整理助手。下面是《同一条时间线》按章节顺序抽取出来的若干条事件清单。请把它们归并去重成更精炼的事件清单，输出 JSON 对象：
            {"events":[{"t":"故事内时间","ti":"事件标题","p":["人物"],"s":"经过","im":"影响","f":起始章号,"to":结束章号,"b":false,"rv":null}]}

            规则：
            1. 合并描述同一件事的条目：保留最完整的表述，章号范围取并集（最小值-最大值）；合并后的人物取并集。
            2. 最多保留 {{MAX}} 条最重要的事件（推动主线、改变人物命运、揭示世界观/身世/因果），删掉琐碎日常。
            3. 必须覆盖整个输入范围：清单开头（最早章节）和结尾（最晚章节、大结局）的重大事件都必须保留；删减时只删重复和次要事件，严禁只保留前半部分。
            4. 字段含义与输入相同：t 故事内时间、ti 标题、p 人物数组、s 经过、im 影响、f/to 章节范围（整数）、b 是否回溯/前传、rv 揭示章节号（b=true 时） 。
            5. 按事件在原文中的先后顺序输出；不要编造原文没有的信息；不要输出解释或 Markdown。
            6. 只输出 JSON 对象本身。
        """.trimIndent()

        private val FINAL_SYSTEM_PROMPT = """
            你是小说《全本时间线》的总编。用户给出《书名》（共 {{TOTAL_CH}} 章）的候选事件清单（编号 E1、E2…，每条含章节范围、故事内时间、标题、人物、经过、影响、是否回溯）。请把它们整编成一条「按故事世界内真实发生时间从最早到最晚排序」的完整时间线，输出 JSON 对象：

            {"span":"时间跨度","eras":[{"name":"年代/阶段标签","scene":"地点或舞台"}],"events":[{"id":"E12","era":0,"t":"故事内时间","ti":"事件标题","p":["人物"],"s":"经过","im":"影响","b":false,"rv":null}]}

            规则：
            1. 排序依据是故事内真实发生时间，不是章节顺序：先发生的事排前面，最后是结局。事件必须覆盖整条时间线：从最早的起因一直到全书结局，结尾的重大事件（决战、结局、尾声）绝不能丢失。来自全书最后几章（结局/尾声）的候选事件必须保留，即使候选清单里它排在最末尾或时间写得很晚。
            2. 回溯/前传/回忆/上古往事（清单里「回溯：是」，或时间明显早于正文开篇）必须排到它真实发生的时间点；若它在正文是以回忆方式揭示，保留 b=true 且 rv=揭示它的正文章节号。候选清单里标有「回溯：是」的事件必须全部保留在最终时间线里（除非两条回溯事件内容重复），不得删除、不得改成 b=false，它们按时间通常排在最前面。
            3. 因果闭环：若剧情存在「未来的主角/某人回到过去、安排了过去的事」这类循环因果（例如重生成妖里「穿越后的主角回到过去让自己穿越」），要把「回到过去」这个最初的起因放时间线最前面（时间用回到的那个过去时间，或注明「回溯」），标 b=true、rv=揭示它的正文章节号，并保持事件之间的因果先后。
            4. span：一句话概括时间跨度（如「大陆纪 100 年 → 10008 年」或「开篇三年前 → 终局」）。
            5. eras：把时间线划分为 3-8 个年代/阶段，按时间先后排列；name ≤ 8 字，尽量是刻度式短标签（如「108 年」「七玄门」「乱星海」「终局」）；scene 为地点/舞台（≤ 10 字，可为空字符串）。年代跨度很不均匀也可以。
            6. events：从候选事件中精选主线事件，按时间先后排序，总数不超过 {{MAX_EVENTS}} 条，书越长越多；每条用 id 引用候选事件的编号（如 "E12"；合并多条可写 "E12+E15"），不要引用不存在的编号，不要编造新事件；同一件事在候选里出现多次（措辞或章号不同）只保留一条，优先用描述最完整的那条。
            7. 每条事件补全：era=所属年代序号（从 0 开始，对应 eras 数组下标）；t=规范后的故事内时间（原文有纪年必须使用，如「大陆纪 108 年」；没有则用「开篇前 X 年」「第一章时期」等相对时间）；ti=标题 ≤ 14 字；p=主要人物数组 ≤ 5 个；s=经过 ≤ 55 字；im=影响 ≤ 26 字（无则空字符串）；b=是否回溯/前传；rv=揭示章节号（b=true 时必须给，否则 null）。
            8. 只输出 JSON 对象本身，不要 Markdown 代码块、不要任何解释文字。
        """.trimIndent()
    }
}
