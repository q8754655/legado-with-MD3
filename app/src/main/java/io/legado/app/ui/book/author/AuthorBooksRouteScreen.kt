package io.legado.app.ui.book.author

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import io.legado.app.R
import io.legado.app.data.entities.Book
import io.legado.app.data.repository.AuthorBooksRepository
import io.legado.app.data.repository.AuthorProfile
import io.legado.app.data.repository.AuthorProfileRepository
import io.legado.app.help.book.isLocal
import io.legado.app.ui.main.rankings.RankBookItem
import io.legado.app.ui.main.rankings.RankingAuthors
import io.legado.app.ui.main.rankings.RankingRepository
import io.legado.app.ui.widget.components.modalBottomSheet.AppModalBottomSheet
import io.legado.app.ui.widget.components.image.cover.BookshelfCover
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.koin.compose.koinInject
import java.io.File

/**
 * 作者主页（书籍详情页点作者进入）：
 * - 沿用作者榜/十二天王的档案语言：渐变主视觉卡 + 头像 + 称号徽章 + 展开简介；
 * - 本地书与网文书统一展示：作品卡标出「本地 · EPUB / 来源名」，附进度条与已读章节；
 * - 若作者在作者榜资料库里（如白金/大神/金番/十二天王），自动补全称号与代表作，
 *   代表作可点按直接在已启用书源里搜索；书架外的作品也能一键搜。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AuthorBooksRouteScreen(
    author: String,
    onBack: () -> Unit,
    onOpenBook: (Book) -> Unit,
    onSearchAuthor: (String) -> Unit = {},
    onOpenBookInfo: (name: String, author: String, bookUrl: String, origin: String?, coverPath: String?) -> Unit = { _, _, _, _, _ -> },
) {
    val context = LocalContext.current
    val rankingRepository: RankingRepository = koinInject()
    val scope = rememberCoroutineScope()
    val booksRepository = remember { AuthorBooksRepository() }
    val rawBooks by booksRepository.flowByAuthor(author)
        .collectAsStateWithLifecycle(initialValue = emptyList())
    // 同一本地文件常因路径别名（/sdcard 与 /storage/emulated/0）或重复导入在书架里裂成多条；
    // 作者页按「同一本书」合并展示，优先保留已解析章节 / 有阅读进度的那条
    val books = remember(rawBooks) { dedupeAuthorBooks(rawBooks) }
    var profile by remember(author) { mutableStateOf(AuthorProfile(author = author)) }
    var loading by remember(author) { mutableStateOf(true) }
    var reloadKey by remember(author) { mutableStateOf(0) }
    var showEditProfile by remember(author) { mutableStateOf(false) }
    var manualEdited by remember(author) { mutableStateOf(false) }

    // 作者资料（头像/简介）不依赖"书架里有没有他的书"：网络书详情页点进来的作者也可能不在书架，
    // 这时照样去查资料（有 7 天缓存 + 失败退避，多次进出不会反复抓）。
    // key 只跟 author 走：书架列表变化时不重复触发。
    LaunchedEffect(author, reloadKey) {
        loading = true
        val shelfBooks = runCatching {
            booksRepository.flowByAuthor(author).first()
        }.getOrDefault(emptyList())
        profile = runCatching {
            AuthorProfileRepository.load(context, author, shelfBooks)
        }.getOrDefault(AuthorProfile(author = author))
        manualEdited = runCatching {
            AuthorProfileRepository.loadOverride(context, author).let {
                it.bio.isNotBlank() || it.avatarPath.isNotBlank()
            }
        }.getOrDefault(false)
        loading = false
    }

    val curated = remember(author) { RankingAuthors.findAuthor(author.trim()) }
    val board = remember(author) {
        RankingAuthors.allBoards().firstOrNull { b -> b.authors.any { it.name == author.trim() } }
    }
    val accent = board?.let { Color(it.accent) } ?: Color(0xFF243B55)
    val accentEnd = board?.let { Color(it.accentEnd) } ?: Color(0xFF5B86C9)
    val bioText = profile.bio.ifBlank { curated?.bio.orEmpty() }
    val localCount = books.count { it.isLocal }
    val webCount = books.size - localCount
    val totalChapters = books.sumOf { it.totalChapterNum.coerceAtLeast(0) }
    val readCount = books.count { it.durChapterIndex > 0 || it.durChapterPos > 0 || !it.durChapterTitle.isNullOrBlank() }
    val shelfNames = remember(books) { books.map { it.name.trim() }.toSet() }
    // 同名但确实是两个不同本地文件（例如 东方球王.epub 与 东方球王_navfix.epub）时，
    // 卡片来源行补上文件名，避免两张卡看起来一模一样
    val sharedTitleNames = remember(books) {
        books.groupBy { it.name.trim() }.filterValues { it.size > 1 }.keys
    }
    // 非起点作者（番茄/飞卢/刺猬猫聚合榜）同样有作者资料：按其所属平台解析作品封面与书源定位；
    // 作者不在任何档案里时，按书架里该作者书籍的 origin 推断平台（防止跨平台同名作者/同名书误配）
    val platform = remember(author, curated, books) {
        RankingAuthors.platformOfAuthor(author.trim())
            ?: books.firstNotNullOfOrNull { RankingAuthors.platformOfOrigin(it.origin) }
    }
    var workHints by remember(author) { mutableStateOf<Map<String, String>>(emptyMap()) }
    // 作者不在任何榜单档案里（普通作者）：按作者名在线搜作品，作者页照样有作品卡
    var onlineWorks by remember(author) { mutableStateOf<List<RankBookItem>>(emptyList()) }
    var onlineLoading by remember(author) { mutableStateOf(false) }
    val extraWorks = remember(curated, shelfNames, onlineWorks) {
        (curated?.works.orEmpty() + onlineWorks.map { it.name })
            .filter { it.isNotBlank() && it.trim() !in shelfNames }
            .distinct()
    }
    var workBookMap by remember(author) { mutableStateOf<Map<String, RankBookItem>>(emptyMap()) }
    val extraKey = remember(extraWorks, onlineWorks) {
        extraWorks.joinToString("\u0001") + "\u0002" + onlineWorks.joinToString("\u0001") { it.id }
    }
    LaunchedEffect(author, curated) {
        if (curated != null) {
            onlineWorks = emptyList()
            onlineLoading = false
        } else {
            onlineLoading = true
            onlineWorks = runCatching {
                rankingRepository.searchAuthorWorks(author.trim(), platform)
            }.getOrDefault(emptyList())
            onlineLoading = false
        }
    }
    LaunchedEffect(extraKey, platform) {
        val preset = LinkedHashMap<String, RankBookItem>()
        onlineWorks.forEach { ow ->
            if (ow.name.trim() !in shelfNames) preset[ow.name] = ow
        }
        curated?.workItems?.forEach { wi ->
            preset[wi.name] = RankBookItem(
                id = "authorwork:${author.trim()}:${wi.name}",
                platform = platform ?: io.legado.app.ui.main.rankings.RankingPlatform.QIDIAN,
                name = wi.name,
                author = author.trim(),
                cover = wi.cover,
                resolvedBookUrl = wi.bookUrl.takeIf { it.isNotBlank() },
                resolvedOrigin = wi.origin.takeIf { it.isNotBlank() },
                resolvedTocUrl = wi.tocUrl.takeIf { it.isNotBlank() },
            )
        }
        workBookMap = workBookMap + preset
        // 作者档案缺失且书架也推不出平台时，以在线搜索命中的平台为准
        val effPlatform = platform ?: onlineWorks.firstOrNull()?.platform
        val pending = extraWorks.filter { w ->
            val pre = preset[w]
            pre == null || pre.cover.isBlank() || pre.resolvedBookUrl.isNullOrBlank() || pre.resolvedOrigin.isNullOrBlank()
        }
        if (pending.isEmpty()) {
            workHints = emptyMap()
            return@LaunchedEffect
        }
        coroutineScope {
            val sem = Semaphore(4)
            pending.forEach { w ->
                launch {
                    val item = sem.withPermit {
                        runCatching { rankingRepository.resolveAuthorWork(w, author.trim(), effPlatform) }.getOrNull()
                    }
                    if (item != null) {
                        workBookMap = workBookMap + (w to item)
                    }
                }
            }
        }
        workHints = pending.mapNotNull { w ->
            val cur = workBookMap[w]
            if (cur != null && !cur.resolvedBookUrl.isNullOrBlank()) return@mapNotNull null
            rankingRepository.authorWorkHint(w, author.trim(), effPlatform)?.let { w to it }
        }.toMap()
    }

    fun openRepresentativeWork(work: String) {
        val pre = curated?.workItems?.firstOrNull { it.name == work }
        val mapped = workBookMap[work]
        val bookUrl = mapped?.resolvedBookUrl?.takeIf { it.isNotBlank() } ?: pre?.bookUrl?.takeIf { it.isNotBlank() }
        val origin = mapped?.resolvedOrigin?.takeIf { it.isNotBlank() } ?: pre?.origin?.takeIf { it.isNotBlank() }
        val cover = mapped?.cover?.takeIf { it.isNotBlank() } ?: pre?.cover.orEmpty()
        if (!bookUrl.isNullOrBlank() && !origin.isNullOrBlank()) {
            onOpenBookInfo(mapped?.name?.ifBlank { work } ?: work, author, bookUrl, origin, cover)
            return
        }
        scope.launch {
            val effPlatform = platform ?: onlineWorks.firstOrNull()?.platform
            val item = runCatching { rankingRepository.resolveAuthorWork(work, author.trim(), effPlatform) }.getOrNull()
            if (item != null) {
                val bu = item.resolvedBookUrl
                val og = item.resolvedOrigin
                if (!bu.isNullOrBlank() && !og.isNullOrBlank()) {
                    workBookMap = workBookMap + (work to item)
                    onOpenBookInfo(item.name.ifBlank { work }, item.author.ifBlank { author }, bu, og, item.cover)
                    return@launch
                }
            }
            onSearchAuthor(work)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 12.dp, top = 6.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.back),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = "作者主页",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Black,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = curated?.badge?.takeIf { it.isNotBlank() } ?: "作品 · 简介 · 代表作",
                    fontSize = 10.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                AuthorHeroCard(
                    author = author,
                    avatar = profile.avatar,
                    bio = bioText,
                    curatedTitle = curated?.title.orEmpty(),
                    curatedBadge = curated?.badge.orEmpty(),
                    loading = loading,
                    accent = accent,
                    accentEnd = accentEnd,
                    manualEdited = manualEdited,
                    onEditProfile = { showEditProfile = true },
                )
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AuthorStatCell("书架作品", "${books.size} 部", Modifier.weight(1f))
                    AuthorStatCell("本地 / 网文", "$localCount / $webCount", Modifier.weight(1f))
                    AuthorStatCell("累计章节", if (totalChapters > 10000) "${totalChapters / 10000}.${(totalChapters % 10000) / 1000} 万" else "$totalChapters", Modifier.weight(1f))
                }
            }
            if (extraWorks.isEmpty() && onlineLoading) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        text = "正在按作者名在线查找作品…",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    )
                }
            }
            if (extraWorks.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "代表作",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Black,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "共 ${extraWorks.size} 部 · 点按直接进入书籍详情",
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                items(extraWorks, key = { "rep_$it" }) { work ->
                    val preset = curated?.workItems?.firstOrNull { it.name == work }
                    val mapped = workBookMap[work]
                    val cover = mapped?.cover?.takeIf { it.isNotBlank() } ?: preset?.cover.orEmpty()
                    val mismatch = mapped?.authorMismatch == true && mapped.author.trim().isNotBlank()
                    val hint = if (mapped == null) workHints[work] else null
                    RepresentativeWorkCard(
                        name = work,
                        author = when {
                            mismatch -> "作者名有出入：${mapped?.author.orEmpty()}"
                            hint != null -> hint
                            else -> author
                        },
                        cover = cover,
                        accent = accent,
                        warning = mismatch || hint != null,
                        onClick = { openRepresentativeWork(work) },
                    )
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "书架里的作品",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Black,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "共 ${books.size} 部" + if (readCount > 0) " · 已读 $readCount 部" else "",
                        fontSize = 10.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (books.isEmpty() && !loading) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerLow)
                            .padding(vertical = 26.dp, horizontal = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = "书架里还没有这位作者的书",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(10.dp))
                        Surface(
                            onClick = { onSearchAuthor(author) },
                            shape = RoundedCornerShape(999.dp),
                            color = accent,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Search,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp),
                                    tint = Color.White,
                                )
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    text = "搜索「$author」的书籍",
                                    color = Color.White,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }
                }
            }
            items(books, key = { it.bookUrl }) { book ->
                AuthorBookCard(
                    book = book,
                    showFileName = book.name.trim() in sharedTitleNames,
                    onClick = { onOpenBook(book) },
                )
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                Surface(
                    onClick = { onSearchAuthor(author) },
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                ) {
                    Row(
                        modifier = Modifier.padding(vertical = 12.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                            tint = accent,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "在书源中搜索「$author」的更多作品",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = accent,
                        )
                    }
                }
            }
        }
        if (showEditProfile) {
            AuthorProfileEditSheet(
                author = author,
                currentAvatar = profile.avatar,
                onDismissRequest = { showEditProfile = false },
                onSaved = {
                    showEditProfile = false
                    reloadKey += 1
                },
            )
        }
    }
}

@Composable
private fun AuthorProfileEditSheet(
    author: String,
    currentAvatar: String,
    onDismissRequest: () -> Unit,
    onSaved: () -> Unit,
) {
    val context = LocalContext.current
    val initial = remember(author) { AuthorProfileRepository.loadOverride(context, author) }
    var bio by remember(author) { mutableStateOf(initial.bio) }
    var avatarPath by remember(author) { mutableStateOf(initial.avatarPath) }
    var saving by remember(author) { mutableStateOf(false) }
    val previewAvatar = avatarPath.ifBlank { currentAvatar }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val saved = AuthorProfileRepository.saveAvatarFromUri(context, author, uri)
            if (saved != null) {
                avatarPath = saved
            } else {
                android.widget.Toast.makeText(context, "图片读取失败，请换一张试试", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }
    AppModalBottomSheet(
        show = true,
        onDismissRequest = onDismissRequest,
        title = "编辑作者资料 · $author",
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(68.dp).clip(CircleShape).background(Color(0xFF334155)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(author.take(1), color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Black)
                    if (previewAvatar.isNotBlank()) {
                        AsyncImage(
                            model = if (previewAvatar.startsWith("/")) File(previewAvatar) else previewAvatar,
                            contentDescription = author,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Surface(
                        onClick = { picker.launch("image/*") },
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.primary,
                    ) {
                        Text(
                            "从相册选择照片",
                            color = MaterialTheme.colorScheme.onPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                        )
                    }
                    if (avatarPath.isNotBlank()) {
                        Surface(
                            onClick = { avatarPath = "" },
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ) {
                            Text(
                                "清除手动照片",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }
            Text(
                "自动抓取不到时，可在这里粘贴官方简介或补充作者照片；手动内容优先显示，并保存在本机。",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 16.sp,
            )
            OutlinedTextField(
                value = bio,
                onValueChange = { bio = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("作者简介") },
                placeholder = { Text("粘贴官方简介，或写下这位作者的介绍…") },
                minLines = 4,
                maxLines = 8,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (initial.bio.isNotBlank() || initial.avatarPath.isNotBlank()) {
                    Surface(
                        onClick = {
                            AuthorProfileRepository.clearOverride(context, author)
                            onSaved()
                        },
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        Text(
                            "恢复自动抓取",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                Surface(
                    onClick = {
                        if (!saving) {
                            saving = true
                            runCatching {
                                if (bio.isBlank() && avatarPath.isBlank()) {
                                    AuthorProfileRepository.clearOverride(context, author)
                                } else {
                                    AuthorProfileRepository.saveOverride(context, author, bio, avatarPath)
                                }
                            }.onFailure {
                                saving = false
                                android.widget.Toast.makeText(context, "保存失败：${it.message}", android.widget.Toast.LENGTH_SHORT).show()
                            }.onSuccess {
                                onSaved()
                            }
                        }
                    },
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.primary,
                ) {
                    Text(
                        "保存资料",
                        color = MaterialTheme.colorScheme.onPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun AuthorHeroCard(
    author: String,
    avatar: String,
    bio: String,
    curatedTitle: String,
    curatedBadge: String,
    loading: Boolean,
    accent: Color,
    accentEnd: Color,
    manualEdited: Boolean,
    onEditProfile: () -> Unit,
) {
    var bioExpanded by remember(bio) { mutableStateOf(false) }
    val canExpand = bio.length > 96 || bio.count { it == '\n' } >= 3
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF12161D), accent, accentEnd)
                )
            )
            .padding(16.dp),
    ) {
        // 首字暗纹
        Text(
            text = author.take(1),
            modifier = Modifier.align(Alignment.TopEnd).padding(top = 2.dp, end = 4.dp),
            color = Color.White.copy(alpha = 0.08f),
            fontSize = 76.sp,
            fontWeight = FontWeight.Black,
            maxLines = 1,
        )
        Column(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(68.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.20f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = author.take(1).ifBlank { "作" },
                        color = Color.White,
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Black,
                    )
                    if (avatar.isNotBlank()) {
                        AsyncImage(
                            model = if (avatar.startsWith("/")) File(avatar) else avatar,
                            contentDescription = author,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                        )
                    }
                }
                Spacer(Modifier.width(13.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = author,
                        color = Color.White,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Black,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (curatedTitle.isNotBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = curatedTitle,
                            color = Color.White.copy(alpha = 0.88f),
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (curatedBadge.isNotBlank()) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = Color.White.copy(alpha = 0.20f),
                            ) {
                                Text(
                                    text = curatedBadge,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                    color = Color.White,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                        if (loading && bio.isBlank()) {
                            Text(
                                text = "正在获取作者资料…",
                                color = Color.White.copy(alpha = 0.72f),
                                fontSize = 10.sp,
                            )
                        }
                    }
                }
                Spacer(Modifier.width(8.dp))
                Surface(
                    onClick = onEditProfile,
                    shape = RoundedCornerShape(999.dp),
                    color = Color.White.copy(alpha = 0.18f),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Edit,
                            contentDescription = null,
                            modifier = Modifier.size(11.dp),
                            tint = Color.White,
                        )
                        Spacer(Modifier.width(3.dp))
                        Text(
                            text = if (manualEdited) "已补充 · 编辑" else "编辑资料",
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                    }
                }
            }
            if (bio.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = bio,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = canExpand) { bioExpanded = !bioExpanded },
                    color = Color.White.copy(alpha = 0.92f),
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    maxLines = if (bioExpanded) Int.MAX_VALUE else 4,
                    overflow = if (bioExpanded) TextOverflow.Clip else TextOverflow.Ellipsis,
                )
                if (canExpand) {
                    Text(
                        text = if (bioExpanded) "收起 ▲" else "展开全部 ▼",
                        modifier = Modifier
                            .align(Alignment.End)
                            .padding(top = 3.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { bioExpanded = !bioExpanded }
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                        color = Color.White.copy(alpha = 0.80f),
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

@Composable
private fun AuthorStatCell(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(13.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(vertical = 9.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = value,
            fontSize = 13.sp,
            fontWeight = FontWeight.Black,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(1.dp))
        Text(
            text = label,
            fontSize = 9.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun RepresentativeWorkCard(
    name: String,
    author: String,
    cover: String,
    accent: Color,
    warning: Boolean = false,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = scheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.75f)
                    .background(Brush.verticalGradient(listOf(accent.copy(alpha = 0.85f), Color(0xFF1F2937)))),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    name.take(1),
                    color = Color.White.copy(alpha = 0.9f),
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Black,
                )
                if (cover.isNotBlank()) {
                    AsyncImage(
                        model = cover,
                        contentDescription = name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            Column(Modifier.padding(horizontal = 8.dp, vertical = 7.dp)) {
                Text(
                    text = name,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = scheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 15.sp,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = author,
                    fontSize = 9.sp,
                    color = if (warning) Color(0xFFB45309) else scheme.onSurfaceVariant,
                    maxLines = if (warning) 3 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun AuthorBookCard(book: Book, showFileName: Boolean = false, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val local = book.isLocal
    val format = book.originName.substringAfterLast(".", "").uppercase()
    val total = book.totalChapterNum
    val started = book.durChapterIndex > 0 || book.durChapterPos > 0 || !book.durChapterTitle.isNullOrBlank()
    val progress = if (total > 0) ((book.durChapterIndex + 1).toFloat() / total).coerceIn(0f, 1f) else 0f
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = scheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.75f),
            ) {
                BookshelfCover(
                    name = book.name,
                    author = book.author,
                    path = book.getDisplayCover(),
                    sourceOrigin = book.origin,
                    bookUrl = book.bookUrl,
                    modifier = Modifier.fillMaxSize(),
                )
                if (local) {
                    Surface(
                        modifier = Modifier.align(Alignment.TopStart).padding(5.dp),
                        shape = RoundedCornerShape(5.dp),
                        color = Color(0xCC111827),
                    ) {
                        Text(
                            text = "本地" + if (format.isNotBlank()) " · $format" else "",
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.5.dp),
                            color = Color.White,
                            fontSize = 8.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                    }
                }
            }
            Column(Modifier.padding(horizontal = 8.dp, vertical = 7.dp)) {
                Text(
                    text = book.name,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = scheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 15.sp,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = when {
                        !local -> book.originName.ifBlank { "网络书源" }
                        showFileName && book.originName.isNotBlank() -> "本地 · ${book.originName}"
                        else -> "本地 · ${format.ifBlank { "书籍" }}"
                    },
                    fontSize = 9.sp,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(5.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(scheme.outlineVariant.copy(alpha = 0.35f)),
                ) {
                    if (started) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(progress.coerceIn(0.03f, 1f))
                                .height(3.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(scheme.primary),
                        )
                    }
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    text = when {
                        started -> "第 ${book.durChapterIndex + 1} 章 · ${(progress * 100).toInt()}%"
                        total > 0 -> "尚未开始 · 共 $total 章"
                        else -> "尚未开始 · 章节待解析"
                    },
                    fontSize = 9.sp,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** 本地文件路径归一：/storage/emulated/0 与 /sdcard 是同一条存储的别名，统一成同一 key */
private fun canonicalLocalBookUrl(bookUrl: String): String = bookUrl
    .substringBefore('#')
    .replace("/storage/emulated/0/", "/sdcard/")
    .replace("/storage/self/primary/", "/sdcard/")

/** 同一条记录有多个副本时，优先「读过 > 已解析章节数多 > 章节更完整」的那条 */
private fun localBookRank(book: Book): Long {
    val started = book.durChapterIndex > 0 || book.durChapterPos > 0 || !book.durChapterTitle.isNullOrBlank()
    val parsed = if (book.totalChapterNum > 0) 1L else 0L
    return (if (started) 1L else 0L) * 1_000_000_000L +
        parsed * 10_000_000L +
        book.totalChapterNum.coerceAtLeast(0).toLong() * 1_000L +
        book.durChapterIndex.coerceAtLeast(0)
}

/** 作者页书架作品去重：本地书按归一化路径合并，网络书按 bookUrl 合并，保持原有顺序 */
private fun dedupeAuthorBooks(raw: List<Book>): List<Book> {
    if (raw.size <= 1) return raw
    val merged = LinkedHashMap<String, Book>()
    raw.forEach { book ->
        val key = if (book.isLocal) "local:" + canonicalLocalBookUrl(book.bookUrl) else "net:" + book.bookUrl
        val existing = merged[key]
        if (existing == null || localBookRank(book) > localBookRank(existing)) {
            merged[key] = book
        }
    }
    return merged.values.toList()
}
