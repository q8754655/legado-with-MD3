package io.legado.app.ui.book.author

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.ui.window.Dialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import io.legado.app.R
import io.legado.app.data.entities.Book
import io.legado.app.data.repository.AuthorBooksRepository
import io.legado.app.data.repository.AuthorProfile
import io.legado.app.data.repository.AuthorProfileRepository
import io.legado.app.ui.widget.components.image.cover.BookshelfCover

/**
 * 作者作品页：作者头像/简介 + 该作者全部书架书籍封面网格。
 * 点击作者由详情页直接进这里，不再落到搜索页。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AuthorBooksRouteScreen(
    author: String,
    onBack: () -> Unit,
    onOpenBook: (Book) -> Unit,
) {
    val context = LocalContext.current
    val booksRepository = remember { AuthorBooksRepository() }
    val books by booksRepository.flowByAuthor(author)
        .collectAsStateWithLifecycle(initialValue = emptyList())
    var profile by remember(author) { mutableStateOf(AuthorProfile(author = author)) }

    LaunchedEffect(author, books) {
        if (books.isEmpty()) return@LaunchedEffect
        profile = AuthorProfileRepository.load(context, author, books)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(text = author.ifBlank { stringResource(R.string.author) }) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back),
                        )
                    }
                },
            )
        },
    ) { padding ->
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 116.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                AuthorHeader(
                    author = author,
                    avatar = profile.avatar,
                    count = books.size,
                    bio = profile.bio,
                )
            }
            items(books, key = { it.bookUrl }) { book ->
                Column(
                    modifier = Modifier.clickable { onOpenBook(book) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    BookshelfCover(
                        name = book.name,
                        author = book.author,
                        path = book.customCoverUrl ?: book.coverUrl,
                        sourceOrigin = book.origin,
                        bookUrl = book.bookUrl,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(0.75f),
                    )
                    Text(
                        text = book.name,
                        modifier = Modifier.padding(top = 5.dp),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun AuthorHeader(
    author: String,
    avatar: String,
    count: Int,
    bio: String,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        var showAvatarDialog by remember { mutableStateOf(false) }
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer)
                .clickable(enabled = avatar.isNotBlank()) { showAvatarDialog = true },
            contentAlignment = Alignment.Center,
        ) {
            if (avatar.isNotBlank()) {
                AsyncImage(
                    model = if (avatar.startsWith("/")) java.io.File(avatar) else avatar,
                    contentDescription = author,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            } else {
                Text(
                    text = author.take(1).ifBlank { stringResource(R.string.author).take(1) },
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
        Text(
            text = author,
            modifier = Modifier.padding(top = 8.dp),
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            text = "书架作品 · $count",
            modifier = Modifier.padding(top = 2.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        var bioExpanded by remember(bio) { mutableStateOf(false) }
        if (bio.isNotBlank()) {
            Text(
                text = bio,
                modifier = Modifier
                    .padding(top = 8.dp)
                    .clickable { bioExpanded = !bioExpanded },
                maxLines = if (bioExpanded) Int.MAX_VALUE else 3,
                overflow = if (bioExpanded) TextOverflow.Clip else TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = if (bioExpanded) "▲ 收起" else "▼ 更多",
                modifier = Modifier
                    .align(Alignment.End)
                    .padding(top = 2.dp, end = 16.dp)
                    .clickable { bioExpanded = !bioExpanded },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        if (showAvatarDialog && avatar.isNotBlank()) {
            Dialog(
                onDismissRequest = { showAvatarDialog = false },
                properties = androidx.compose.ui.window.DialogProperties(
                    usePlatformDefaultWidth = false,
                ),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable { showAvatarDialog = false },
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Surface(
                        modifier = Modifier.padding(top = 64.dp),
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface,
                        tonalElevation = 6.dp,
                    ) {
                        AsyncImage(
                            model = if (avatar.startsWith("/")) java.io.File(avatar) else avatar,
                            contentDescription = author,
                            modifier = Modifier
                                .size(260.dp)
                                .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                                .clickable { showAvatarDialog = false },
                            contentScale = ContentScale.Crop,
                        )
                    }
                }
            }
        }
    }
}
