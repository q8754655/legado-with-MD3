package io.legado.app.ui.book.read.sheet

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.legado.app.domain.model.AiMessagePart
import io.legado.app.domain.model.AiMessageRole
import io.legado.app.ui.ai.chat.AiChatMessageUi
import io.legado.app.ui.ai.chat.AiGeneratedMessageContent
import io.legado.app.ui.book.read.AiRecapUiState
import io.legado.app.ui.book.read.ReadBookIntent
import io.legado.app.ui.theme.LegadoTheme
import io.legado.app.ui.widget.components.button.series.SmallTonalButton
import io.legado.app.ui.widget.components.card.NormalCard
import io.legado.app.ui.widget.components.modalBottomSheet.AppModalBottomSheet
import io.legado.app.ui.widget.components.progressIndicator.AppCircularProgressIndicator
import io.legado.app.ui.widget.components.text.AppText
import kotlinx.collections.immutable.toImmutableList

/**
 * AI 前情回顾面板：展示已读章节的剧情回顾，支持进度、失败重试与忽略缓存重新生成。
 */
@Composable
fun AiRecapSheet(
    show: Boolean,
    state: AiRecapUiState,
    onIntent: (ReadBookIntent) -> Unit,
    onDismissRequest: () -> Unit,
) {
    AppModalBottomSheet(
        show = show,
        onDismissRequest = onDismissRequest,
        title = "前情回顾",
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (state.currentChapterIndex > 0) {
                AppText(
                    text = buildString {
                        append("回顾已读章节")
                        if (state.coveredTo >= 0) {
                            append(" · 第 ${state.coveredFrom + 1}-${state.coveredTo + 1} 章")
                        }
                        if (state.incremental) append(" · 增量更新")
                        if (state.fromCache) append(" · 缓存")
                    },
                    color = LegadoTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
            }
            when {
                state.errorMessage != null -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        AppText(
                            text = state.errorMessage,
                            color = LegadoTheme.colorScheme.error,
                        )
                        Spacer(Modifier.height(16.dp))
                        SmallTonalButton(
                            onClick = { onIntent(ReadBookIntent.RetryAiRecap) },
                            text = "重试",
                        )
                    }
                }

                state.isLoading -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            AppCircularProgressIndicator()
                            Spacer(Modifier.height(16.dp))
                            AppText(
                                text = state.progressText.ifBlank { "正在生成前情回顾…" },
                                color = LegadoTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                state.recap.isNotBlank() -> {
                    NormalCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 520.dp)
                            .verticalScroll(rememberScrollState()),
                        containerColor = LegadoTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        AiGeneratedMessageContent(
                            isUser = false,
                            isAssistant = true,
                            isStreaming = false,
                            message = state.toAiChatMessage(),
                            showHeader = false,
                            reasoningAutoExpandWhileStreaming = false,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        SmallTonalButton(
                            onClick = { onIntent(ReadBookIntent.RegenerateAiRecap) },
                            text = "重新生成",
                        )
                        Spacer(Modifier.width(12.dp))
                        SmallTonalButton(
                            onClick = onDismissRequest,
                            text = "关闭",
                        )
                    }
                }

                else -> {
                    AppText(
                        text = "暂无前情可回顾",
                        color = LegadoTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private fun AiRecapUiState.toAiChatMessage(): AiChatMessageUi {
    return AiChatMessageUi(
        id = "read_ai_recap",
        role = AiMessageRole.ASSISTANT,
        parts = listOf(AiMessagePart.Text(recap)).toImmutableList(),
        content = recap,
        reasoning = null,
        toolTrace = null,
        thinkingDuration = 0,
        createdAt = System.currentTimeMillis(),
    )
}
