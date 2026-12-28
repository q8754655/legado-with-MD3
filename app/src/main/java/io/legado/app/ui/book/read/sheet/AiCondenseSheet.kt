package io.legado.app.ui.book.read.sheet

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.legado.app.ui.book.read.ReadBookIntent
import io.legado.app.ui.book.read.ReadCondenseUiState
import io.legado.app.ui.theme.LegadoTheme
import io.legado.app.ui.widget.components.button.series.SmallTonalButton
import io.legado.app.ui.widget.components.modalBottomSheet.AppModalBottomSheet
import io.legado.app.ui.widget.components.text.AppText

/**
 * AI 浓缩灌水章节面板：选择关闭 / 30% / 50% / 70%，查看本章浓缩进度与字数变化，支持重新生成。
 * 只临时替换阅读显示，不改原书文件；同一章节同一比例的浓缩结果会缓存。
 */
@Composable
fun AiCondenseSheet(
    show: Boolean,
    state: ReadCondenseUiState,
    onIntent: (ReadBookIntent) -> Unit,
    onDismissRequest: () -> Unit,
) {
    AppModalBottomSheet(
        show = show,
        onDismissRequest = onDismissRequest,
        title = if (state.chapterTitle.isNotBlank()) {
            "AI 浓缩 · ${state.chapterTitle}"
        } else {
            "AI 浓缩本章"
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 24.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            AppText(
                text = "用 AI 压缩灌水章节：保留主线剧情与关键对白，删减重复描写和拖沓对白。" +
                    "只临时替换阅读显示，不修改原书文件；已浓缩过的章节会缓存，切章不再重复生成。",
                color = LegadoTheme.colorScheme.onSurfaceVariant,
                style = LegadoTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RatioButton("关闭", state.ratioPercent == 0) {
                    onIntent(ReadBookIntent.SetCondenseRatio(0))
                }
                RatioButton("30%", state.ratioPercent == 30) {
                    onIntent(ReadBookIntent.SetCondenseRatio(30))
                }
                RatioButton("50%", state.ratioPercent == 50) {
                    onIntent(ReadBookIntent.SetCondenseRatio(50))
                }
                RatioButton("70%", state.ratioPercent == 70) {
                    onIntent(ReadBookIntent.SetCondenseRatio(70))
                }
            }
            Spacer(Modifier.height(16.dp))
            when {
                state.ratioPercent == 0 -> {
                    AppText(
                        text = "当前显示原书正文，未开启浓缩。",
                        color = LegadoTheme.colorScheme.onSurfaceVariant,
                        style = LegadoTheme.typography.bodyMedium,
                    )
                }

                state.generating -> {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = LegadoTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.size(8.dp))
                            AppText(
                                text = if (state.originalChars > 0) {
                                    "正在浓缩 ${state.ratioPercent}% · 原 ${state.originalChars} 字…"
                                } else {
                                    "正在浓缩 ${state.ratioPercent}%…"
                                },
                                style = LegadoTheme.typography.bodyMedium,
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        AppText(
                            text = "生成期间先显示原文，完成后自动替换为浓缩版。",
                            color = LegadoTheme.colorScheme.onSurfaceVariant,
                            style = LegadoTheme.typography.bodySmall,
                        )
                    }
                }

                state.failed -> {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        AppText(
                            text = "浓缩失败：${state.errorMessage ?: "未知错误"}",
                            color = LegadoTheme.colorScheme.error,
                            style = LegadoTheme.typography.bodyMedium,
                        )
                        Spacer(Modifier.height(12.dp))
                        SmallTonalButton(
                            onClick = { onIntent(ReadBookIntent.RetryCondenseChapter) },
                            text = "重试",
                        )
                    }
                }

                state.ready -> {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        AppText(
                            text = "本章已浓缩：原 ${state.originalChars} 字 → 现 ${state.condensedChars} 字（${state.ratioPercent}%）",
                            style = LegadoTheme.typography.bodyMedium,
                        )
                        Spacer(Modifier.height(12.dp))
                        SmallTonalButton(
                            onClick = { onIntent(ReadBookIntent.RetryCondenseChapter) },
                            text = "重新生成",
                        )
                    }
                }

                else -> {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        AppText(
                            text = "已选择 ${state.ratioPercent}%，本章尚未生成浓缩版（会在进入/重载章节时自动生成）。",
                            color = LegadoTheme.colorScheme.onSurfaceVariant,
                            style = LegadoTheme.typography.bodyMedium,
                        )
                        Spacer(Modifier.height(12.dp))
                        SmallTonalButton(
                            onClick = { onIntent(ReadBookIntent.RetryCondenseChapter) },
                            text = "立即生成",
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RowScope.RatioButton(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    SmallTonalButton(
        onClick = onClick,
        modifier = Modifier.weight(1f),
        selected = selected,
        text = text,
    )
}
