package io.legado.app.feature.reader.legacy

import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookSource
import io.legado.app.data.entities.HighlightRule
import io.legado.app.feature.reader.core.cast.CastCapsuleGeometry
import io.legado.app.feature.reader.core.cast.CastMarkers
import io.legado.app.feature.reader.core.source.ReaderChapterInlineSource
import io.legado.app.feature.reader.core.layout.ParagraphCommentGeometry
import io.legado.app.feature.reader.core.layout.ReaderCastOptions
import io.legado.app.feature.reader.core.layout.ReaderChapterBlockMeasurer
import io.legado.app.feature.reader.core.layout.ReaderChapterMeasureMetrics
import io.legado.app.feature.reader.core.layout.ReaderChapterMeasureResult
import io.legado.app.feature.reader.core.layout.ReaderChapterMeasureStyle
import io.legado.app.feature.reader.core.layout.ReaderImageDimensions
import io.legado.app.feature.reader.core.layout.ReaderImageLayoutMode
import io.legado.app.feature.reader.core.layout.ReaderPaginationConfig
import io.legado.app.feature.reader.core.layout.ReaderPaginationMetrics
import io.legado.app.feature.reader.core.layout.ReaderPaginationSession
import io.legado.app.feature.reader.core.layout.ReaderTextAlignment
import io.legado.app.feature.reader.core.layout.ReaderTextShaperFactory
import io.legado.app.feature.reader.core.model.ReaderPage
import io.legado.app.feature.reader.core.source.ReaderChapterSourceBlock
import io.legado.app.feature.reader.core.source.ReaderChapterSource
import io.legado.app.feature.reader.platform.AndroidReaderHtmlSourceResolver
import io.legado.app.feature.reader.platform.AndroidReaderTextShaper
import io.legado.app.feature.reader.platform.ReaderAndroidPaginationStyle
import io.legado.app.feature.reader.platform.ReaderAndroidPaintFactory
import io.legado.app.feature.reader.platform.ReaderPerfTrace
import io.legado.app.help.book.BookContent
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.model.ReadBook
import io.legado.app.feature.reader.core.model.ReaderChapterHeader
import io.legado.app.help.config.ReadStyleResolver
import io.legado.app.model.ImageProvider
import io.legado.app.utils.dpToPx
import kotlinx.coroutines.CancellationException

sealed interface LegacyReaderChapterPaginationResult {
    data class Success(val pages: List<ReaderPage>) : LegacyReaderChapterPaginationResult
    data class Unsupported(val reason: String) : LegacyReaderChapterPaginationResult
}

data class LegacyReaderPaginationBatch(
    val pages: List<ReaderPage>,
    val unsupportedChapters: Map<Int, String>,
    val hasCurrentChapter: Boolean,
)

/** Every chapter-side input that can change measured page geometry or image resolution. */
data class LegacyReaderChapterLayoutIdentity(
    val chapterIndex: Int,
    val chapterUrl: String,
    val chapterBaseUrl: String,
    val displayTitle: String,
    val isVolume: Boolean,
    val contentHash: Int,
    val contentProcessesHash: Int,
    val sourceHash: Int,
    val bookUrl: String,
    val bookOrigin: String,
    val bookSourceHash: Int,
    /** 多角色分配开关 + 变声器徽记：正文不变也要重排的唯一来源，缺了它胶囊不实时更新。 */
    val castRenderHash: Int = 0,
)

/**
 * Keeps a malformed adjacent chapter from cancelling pagination of the current chapter.
 * Cancellation is control flow and must still stop the whole generation.
 */
suspend fun paginateLegacyReaderChapterSafely(
    paginate: suspend () -> LegacyReaderChapterPaginationResult,
): LegacyReaderChapterPaginationResult = try {
    paginate()
} catch (error: CancellationException) {
    throw error
} catch (error: Exception) {
    LegacyReaderChapterPaginationResult.Unsupported(
        // 把 message 与栈顶带进 reason：越界类异常的 message 就是
        // `begin/end/length`，只留类名等于把唯一的定位信息丢掉。
        "exception:${error::class.simpleName ?: "unknown"}: ${error.message}\n" +
            error.stackTrace.take(8).joinToString("\n") { it.toString() },
    )
}

fun collectLegacyReaderPaginationBatch(
    currentChapterIndex: Int,
    results: List<Pair<Int, LegacyReaderChapterPaginationResult>>,
): LegacyReaderPaginationBatch {
    val pages = mutableListOf<ReaderPage>()
    val unsupported = linkedMapOf<Int, String>()
    var hasCurrentChapter = false
    results.forEach { (chapterIndex, result) ->
        when (result) {
            is LegacyReaderChapterPaginationResult.Success -> {
                pages += result.pages
                if (chapterIndex == currentChapterIndex) hasCurrentChapter = true
            }
            is LegacyReaderChapterPaginationResult.Unsupported -> unsupported[chapterIndex] = result.reason
        }
    }
    return LegacyReaderPaginationBatch(
        pages = pages,
        unsupportedChapters = unsupported,
        hasCurrentChapter = hasCurrentChapter,
    )
}

/**
 * 去掉第一章正文开头书源自带的封面图（cover.jpeg 等）：首页已有全屏封面，
 * 第二页再显示缩略封面属重复。只过滤首个 Paragraph 中紧挨段首的 cover 图片；
 * 其余图片与文字原样保留。semanticContent 不变，进度/朗读锚点不受影响。
 */
private fun dropLeadingCoverImage(source: ReaderChapterSource): ReaderChapterSource {
    var removed = false
    val blocks = source.blocks.map { block ->
        if (!removed && block is ReaderChapterSourceBlock.Paragraph) {
            val items = block.items
            val firstImageIndex = items.indexOfFirst { it is ReaderChapterInlineSource.Image }
            // 段首常有全角空格 Text（"　　<img src=cover.jpeg>"），允许前置空白文本
            if (firstImageIndex >= 0) {
                val leadingBlank = items.take(firstImageIndex).all {
                    it is ReaderChapterInlineSource.Text && it.value.isBlank()
                }
                val img = items[firstImageIndex] as ReaderChapterInlineSource.Image
                val name = img.source.substringAfterLast('/').substringAfterLast('\\').lowercase()
                if (leadingBlank && name.startsWith("cover")) {
                    removed = true
                    val rest = items.filterIndexed { idx, _ -> idx != firstImageIndex }
                    if (rest.isEmpty()) null else block.copy(items = rest)
                } else block
            } else block
        } else block
    }.filterNotNull()
    return if (removed) source.copy(blocks = blocks) else source
}

fun LegacyReaderPaginationBatch.failureReasonFor(chapterIndex: Int): String? =
    unsupportedChapters[chapterIndex]

/**
 * Temporary Android configuration adapter. Output pages belong entirely to the new reader core;
 * this bridge can be deleted once reader settings and chapter source have dedicated gateways.
 */
object LegacyReaderChapterPaginator {
    suspend fun paginate(
        book: Book,
        bookSource: BookSource?,
        chapter: BookChapter,
        displayTitle: String,
        content: BookContent,
        source: ReaderChapterSource,
        revision: Long,
        viewportWidthPx: Int,
        viewportHeightPx: Int,
        contentPaddingLeftPx: Int = 0,
        contentPaddingTopPx: Int = 0,
        contentPaddingRightPx: Int = 0,
        contentPaddingBottomPx: Int = 0,
        paginationStyle: ReaderAndroidPaginationStyle,
        highlightRules: List<HighlightRule>,
        /**
         * 高亮规则的深浅颜色与 [ReadStyleResolver] 选出的阅读背景配色一致。
         */
        isNightTheme: Boolean = ReadStyleResolver.currentMode() ==
            ReadStyleResolver.ReadStyleMode.Night,
        /** 多角色分配渲染选项（默认关闭）。 */
        castOptions: ReaderCastOptions = ReaderCastOptions.Disabled,
        /** 每页成型即回调（对照旧 View `TextChapterLayout` 的 `channel.trySend`）；为空表示只要整章批次。 */
        onPage: ((ReaderPage) -> Unit)? = null,
        titleMode: Int = ReadBookConfig.titleMode,
        paragraphIndent: String = ReadBookConfig.paragraphIndent,
        textFullJustify: Boolean = ReadBookConfig.textFullJustify,
        headerExtentPx: Float = LegacyReaderPageDecorationFactory.headerExtentPx(),
        footerExtentPx: Float = LegacyReaderPageDecorationFactory.footerExtentPx(),
    ): LegacyReaderChapterPaginationResult {
        if (viewportWidthPx <= 0 || viewportHeightPx <= 0) {
            return LegacyReaderChapterPaginationResult.Unsupported("viewport")
        }
        val tracing = ReaderPerfTrace.isEnabled()
        val preparationStartNs = if (tracing) System.nanoTime() else 0L
        val measureMetrics = if (tracing) ReaderChapterMeasureMetrics(System::nanoTime) else null
        val bookImageStyle = book.getImageStyle()?.uppercase()
        val imageLayoutMode = when (bookImageStyle) {
            Book.imgStyleText -> ReaderImageLayoutMode.INLINE
            Book.imgStyleFull -> ReaderImageLayoutMode.FULL_WIDTH
            Book.imgStyleSingle -> ReaderImageLayoutMode.SINGLE_PAGE
            else -> ReaderImageLayoutMode.AUTO
        }
        // 旧 `setTypeImage` 的整图对齐也认书级 `LEFT`/`RIGHT`（单图 style 缺失时的回落）。
        val imageAlignment = when (bookImageStyle) {
            "LEFT" -> ReaderTextAlignment.START
            "RIGHT" -> ReaderTextAlignment.END
            else -> null
        }
        val singleImage = imageLayoutMode == ReaderImageLayoutMode.SINGLE_PAGE
        val layoutSource = source.withTitleVisibility(
            titleMode != 2 || chapter.isVolume || content.textList.isEmpty(),
            paginationStyle.titleSegmentation,
        )
        // 全书首页已是整屏封面；第一章正文开头书源自带的 <img src="cover.jpeg"> 会造成
        // 第二页又出现一张缩小封面，重复且难看。这里只在排版输入里去掉首个封面图 block，
        // 不动 semanticContent / characterCount，朗读与进度映射保持不变。
        val hasDisplayCover = ReadBook.book?.getDisplayCover().orEmpty().isNotBlank()
        val effectiveSource = if (chapter.index == 0 && hasDisplayCover) {
            dropLeadingCoverImage(layoutSource)
        } else layoutSource
        val styleRanges = LegacyReaderStyleRangeMapper.map(
            source = effectiveSource,
            rules = highlightRules,
            processes = content.effectiveContentProcesses,
            // 角色自己设的气泡：同一句上它赢过高亮规则的气泡那两栏，其余字段仍归规则
            castBubbles = castOptions.bubbles,
            isNightTheme = isNightTheme,
        )
        val bodyPaint = paginationStyle.bodyPaint
        val titlePaint = paginationStyle.titlePaint
        val bodyStyle = paginationStyle.bodyStyle
        val titleStyle = paginationStyle.titleStyle
        // 多角色分配：胶囊几何随字号缩放；锚点跟踪器章级共享（与注入侧同规则）
        val castTracker = if (castOptions.enabled) CastMarkers.CastQuoteTracker() else null
        // 头像位移会改胶囊宽度，量出来必须和画出来用的是同一份样式
        val roleCapsuleStyle = io.legado.app.help.readaloud.cast.CastCapsuleStyleStore
            .current(io.legado.app.help.readaloud.cast.CastCapsuleStyleStore.ROLE)
        val placeholderCapsuleStyle = io.legado.app.help.readaloud.cast.CastCapsuleStyleStore
            .current(io.legado.app.help.readaloud.cast.CastCapsuleStyleStore.PLACEHOLDER)
        val castLabelPaint = if (castOptions.enabled) android.graphics.Paint(bodyPaint).apply {
            textSize = bodyPaint.textSize * CastCapsuleGeometry.textScale
        } else null
        val castPoolPaint = if (castOptions.enabled) android.graphics.Paint(bodyPaint).apply {
            textSize = bodyPaint.textSize * CastCapsuleGeometry.textScale * CastCapsuleGeometry.poolScale
        } else null
        fun castWidthOf(
            name: String,
            poolLabel: String,
            withAvatar: Boolean,
            withEffect: Boolean,
        ): Float {
            val labelPaint = castLabelPaint ?: return 0f
            val poolPaint = castPoolPaint ?: return 0f
            return CastCapsuleGeometry.widthOf(
                bodyPaint.textSize,
                labelPaint.measureText(name),
                if (poolLabel.isEmpty()) 0f else poolPaint.measureText(poolLabel),
                withAvatar,
                withEffect,
                roleCapsuleStyle,
            )
        }

        // 背景音乐胶囊：♪ + 声音池名，与角色胶囊同款几何（池名即场景，必须看得见）。
        val bgmEnabled = source.blocks.any { block ->
            block is ReaderChapterSourceBlock.Paragraph &&
                block.items.any { it is ReaderChapterInlineSource.BgmScene }
        }
        val bgmLabelPaint = if (bgmEnabled) android.graphics.Paint(bodyPaint).apply {
            textSize = bodyPaint.textSize * CastCapsuleGeometry.textScale
        } else null

        fun bgmWidthOf(pool: String, track: String): Float {
            val paint = bgmLabelPaint ?: return 0f
            return CastCapsuleGeometry.bgmWidthPx(
                bodyPaint.textSize,
                paint.measureText(CastCapsuleGeometry.bgmLabel(pool)),
            )
        }
        // 段末本章说气泡：数字胶囊，几何与绘制侧共用 ParagraphCommentGeometry。
        val commentEnabled = source.blocks.any { block ->
            block is ReaderChapterSourceBlock.Paragraph &&
                block.items.any { it is ReaderChapterInlineSource.ParagraphComment }
        }
        android.util.Log.d("CmtDiag", "paginate ch=${chapter.index} srcCh=${source.chapterIndex} commentEnabled=$commentEnabled blocks=${source.blocks.size}")
        val commentLabelPaint = if (commentEnabled) android.graphics.Paint(bodyPaint).apply {
            textSize = bodyPaint.textSize * ParagraphCommentGeometry.TEXT_SCALE
        } else null

        fun commentWidthOf(count: Int): Float {
            val paint = commentLabelPaint ?: return 0f
            return ParagraphCommentGeometry.widthPx(
                bodyPaint.textSize,
                paint.measureText(ParagraphCommentGeometry.label(count)),
            )
        }
        val measurer = ReaderChapterBlockMeasurer(
            bodyShaper = AndroidReaderTextShaper(bodyPaint),
            titleShaper = AndroidReaderTextShaper(titlePaint),
            imageDimensionsResolver = { imageSource ->
                try {
                    ImageProvider.getImageSize(book, imageSource, bookSource)?.let {
                        ReaderImageDimensions(it.width.toFloat(), it.height.toFloat())
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    null
                }
            },
            textShaperFactory = ReaderTextShaperFactory { textStyle ->
                AndroidReaderTextShaper(ReaderAndroidPaintFactory.createTextPaint(textStyle))
            },
            htmlSourceResolver = AndroidReaderHtmlSourceResolver(
                baseTextSizePx = bodyPaint.textSize,
                density = paginationStyle.density,
            ),
            imageOptionsResolver = LegacyReaderImageOptionsResolver,
            metrics = measureMetrics,
            castTracker = castTracker,
            castCapsuleWidthPx = ::castWidthOf,
            castCapsuleHeightPx =
                if (castOptions.enabled) CastCapsuleGeometry.heightPx(bodyPaint.textSize) else 0f,
            castPlaceholderWidthPx = {
                CastCapsuleGeometry.placeholderWidthPx(bodyPaint.textSize, placeholderCapsuleStyle)
            },
            castHasVoiceEffect = { name, ordinal -> castOptions.hasVoiceEffect(name, ordinal) },
            bgmCapsuleWidthPx = ::bgmWidthOf,
            bgmCapsuleHeightPx =
                if (bgmEnabled) CastCapsuleGeometry.heightPx(bodyPaint.textSize) else 0f,
            paragraphCommentWidthPx = ::commentWidthOf,
            paragraphCommentHeightPx =
                if (commentEnabled) ParagraphCommentGeometry.heightPx(bodyPaint.textSize) else 0f,
        )
        // 分页会话先于测量建立：块一到就推进排版游标，页成型即经 [onPage] 流出
        // （旧 View `TextChapterLayout` 也是边排版边 `channel.trySend`）。
        // 章首封面：有封面时第一页正文整体下移，给右上角封面让位（掌阅布局）。
        val chapterCoverContentWidth = (viewportWidthPx -
                paginationStyle.paddingLeftPx - contentPaddingLeftPx -
                paginationStyle.paddingRightPx - contentPaddingRightPx)
            .coerceAtLeast(1).toFloat()
        // 全书首页封面整屏覆盖正文，无需让位；其余章首右上角小卡仍需正文下移让位。
        val chapterCoverInset = if (chapter.index == 0) {
            0f
        } else if (hasDisplayCover) {
            ReaderChapterHeader.topInsetPx(chapterCoverContentWidth, 1f.dpToPx())
        } else 0f
        val paginationConfig = ReaderPaginationConfig(
            chapterIndex = chapter.index,
            chapterTitle = displayTitle,
            firstPageTopInsetPx = chapterCoverInset,
            // 全书首页纯封面：正文从第二页开始，第一页只有封面 decoration。
            coverOnlyFirstPage = chapter.index == 0 && hasDisplayCover,

            columnCount = paginationStyle.columnCount(viewportWidthPx, viewportHeightPx),
            viewportWidthPx = viewportWidthPx,
            viewportHeightPx = viewportHeightPx,
            paddingLeftPx = (paginationStyle.paddingLeftPx + contentPaddingLeftPx).toFloat(),
            paddingTopPx = (paginationStyle.paddingTopPx + contentPaddingTopPx).toFloat() +
                    headerExtentPx,
            paddingRightPx = (paginationStyle.paddingRightPx + contentPaddingRightPx).toFloat(),
            paddingBottomPx = (paginationStyle.paddingBottomPx + contentPaddingBottomPx).toFloat() +
                    footerExtentPx,
            lineHeightPx = paginationStyle.bodyTextHeightPx,
            baselineOffsetPx = paginationStyle.bodyBaselineOffsetPx,
            lineSpacingMultiplier = paginationStyle.lineSpacingExtra,
            continuousScroll = paginationStyle.isScroll,
            singleImageStyle = singleImage,
            chapterEndPaddingPx = CHAPTER_END_PADDING_DP.dpToPx(),
            inlineImagesPreserveScrollLine = imageLayoutMode == ReaderImageLayoutMode.INLINE,
            textBottomJustify = paginationStyle.textBottomJustify,
            pageUnderline = paginationStyle.pageUnderline,
            emphasisUnderlineStyle = paginationStyle.emphasisUnderlineStyle,
            castOptions = castOptions,
            paragraphSpacingPx = paginationStyle.bodyTextHeightPx * paginationStyle.paragraphSpacing / 10f,
            titleTopSpacingPx = paginationStyle.titleTopSpacingPx,
            titleBottomSpacingPx = paginationStyle.titleBottomSpacingPx,
            // 旧 `TextChapterLayout.kt:977-1010` 的居中只发生在"空正文"（`emptyContent`）与
            // `imgStyleSingle` 两种情形；**卷章有正文时旧版不居中**（走 `durY + titleTopSpacing`），
            // 所以这里不并入 `chapter.isVolume`。
            titlePageCenterVertical = content.textList.isEmpty() || singleImage,
            titleParagraphSpacingPx = paginationStyle.titleTextHeightPx * paginationStyle.paragraphSpacing / 10f,
            titleSegmentSpacingPx = paginationStyle.titleTextHeightPx * paginationStyle.titleLineSpacingSub,
            letterSpacingPx = bodyPaint.letterSpacing * bodyPaint.textSize,
            revision = revision,
        )
        val paginationMetrics = if (tracing) ReaderPaginationMetrics() else null
        val paginationSession = ReaderPaginationSession(paginationConfig, paginationMetrics)
        paginationSession.onPage = onPage
        if (tracing) {
            ReaderPerfTrace.counter(
                "pagination.prepare.us",
                (System.nanoTime() - preparationStartNs) / 1_000
            )
            ReaderPerfTrace.counter("pagination.style-ranges", styleRanges.size.toLong())
        }
        var acceptNs = 0L
        var acceptedBlocks = 0L
        val measureStartNs = if (tracing) System.nanoTime() else 0L
        val measured = ReaderPerfTrace.section("pagination.measure") {
            measurer.measure(
            effectiveSource,
            ReaderChapterMeasureStyle(
                bodyStyle = bodyStyle,
                titleStyle = titleStyle,
                bodyIndentCharacters = paragraphIndent.length,
                bodyIndentText = paragraphIndent,
                bodyAlignment = if (textFullJustify) ReaderTextAlignment.JUSTIFY else ReaderTextAlignment.START,
                // 旧 TextChapterLayout 让 `imgStyleSingle` 的章标题同样居中（水平，见
                // `addCharsToLineNatural` 的 startX；垂直见 setTypeText 的 durY 分支）。
                titleAlignment = if (titleMode == 1 || chapter.isVolume ||
                    content.textList.isEmpty() || singleImage
                ) ReaderTextAlignment.CENTER else ReaderTextAlignment.START,
                imagePageBreakBefore = singleImage,
                imagePageBreakAfter = singleImage,
                titlePageBreakAfter = singleImage && content.textList.isNotEmpty(),
                imageLayoutMode = imageLayoutMode,
                imageAlignment = imageAlignment,
                excludeActionImages = paginationStyle.excludeActionImages,
                localImageDensity = paginationStyle.density,
                imageAvailableWidthPx = (
                    viewportWidthPx / paginationStyle.columnCount(viewportWidthPx, viewportHeightPx) -
                        paginationStyle.paddingLeftPx - paginationStyle.paddingRightPx -
                        contentPaddingLeftPx - contentPaddingRightPx
                    ).coerceAtLeast(0).toFloat(),
                bodyLineHeightPx = paginationStyle.bodyTextHeightPx,
                bodyBaselineOffsetPx = paginationStyle.bodyBaselineOffsetPx,
                titleLineHeightPx = paginationStyle.titleTextHeightPx,
                titleBaselineOffsetPx = paginationStyle.titleBaselineOffsetPx,
                bodyLineSpacingMultiplier = paginationStyle.lineSpacingExtra,
                titleLineSpacingMultiplier = paginationStyle.titleLineSpacingExtra,
                letterSpacingEm = bodyPaint.letterSpacing,
                styleRanges = styleRanges,
            ),
                onBlock = { block ->
                    if (tracing) {
                        val startNs = System.nanoTime()
                        try {
                            paginationSession.accept(block)
                        } finally {
                            acceptNs += System.nanoTime() - startNs
                            acceptedBlocks++
                        }
                    } else {
                        paginationSession.accept(block)
                    }
                },
            )
        }
        if (tracing) {
            val measureNs = System.nanoTime() - measureStartNs
            ReaderPerfTrace.counter("pagination.chapter-index", chapter.index.toLong())
            ReaderPerfTrace.counter("pagination.accept.us", acceptNs / 1_000)
            ReaderPerfTrace.counter(
                "pagination.measure-other.us",
                (measureNs - acceptNs).coerceAtLeast(0) / 1_000
            )
            ReaderPerfTrace.counter("pagination.blocks", acceptedBlocks)
            ReaderPerfTrace.counter(
                "pagination.shape.us",
                measureMetrics?.shapingNs?.div(1_000) ?: 0
            )
            ReaderPerfTrace.counter(
                "pagination.style-lookup.us",
                measureMetrics?.styleLookupNs?.div(1_000) ?: 0
            )
            ReaderPerfTrace.counter("pagination.shape-calls", measureMetrics?.shapingCalls ?: 0)
            ReaderPerfTrace.counter("pagination.style-lookups", measureMetrics?.styleLookups ?: 0)
            ReaderPerfTrace.counter(
                "pagination.line-break.us",
                paginationMetrics?.lineBreakNs?.div(1_000) ?: 0
            )
            ReaderPerfTrace.counter(
                "pagination.line-refine.us",
                paginationMetrics?.lineRefineNs?.div(1_000) ?: 0
            )
            ReaderPerfTrace.counter(
                "pagination.line-placement.us",
                paginationMetrics?.linePlacementNs?.div(1_000) ?: 0
            )
            ReaderPerfTrace.counter(
                "pagination.inline-paragraphs",
                paginationMetrics?.inlineParagraphs ?: 0
            )
        }
        if (measured is ReaderChapterMeasureResult.Unsupported) {
            // 测量失败说明这一章的页不可信：已流出的部分页由调用方按 Unsupported 丢弃。
            return LegacyReaderChapterPaginationResult.Unsupported(measured.reason)
        }
        // 测量与分页现在交错进行，"pagination.pages" 只剩收尾（章末页）的开销，两者之和不变。
        val pages = ReaderPerfTrace.section("pagination.pages") { paginationSession.finish() }
        return LegacyReaderChapterPaginationResult.Success(pages)
    }
}

/** 旧 `TextChapterLayout.setTypeText` 收尾时给章末页加的留白（20dp）。 */
private const val CHAPTER_END_PADDING_DP = 20f
