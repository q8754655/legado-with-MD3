package io.legado.app.ui.book.read

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.legado.app.ui.theme.LegadoTheme

/**
 * 阅读页 AI 浓缩状态胶囊：开启浓缩后常驻顶部中间，提示当前章节是浓缩显示；
 * 生成中显示进度，完成后显示字数变化，点击打开浓缩面板（可调档、关闭还原原文、重新生成）。
 */
@Composable
fun CondenseStatusCapsule(
    state: ReadCondenseUiState,
    visible: Boolean,
    onOpen: () -> Unit,
) {
    AnimatedVisibility(
        visible = visible && state.ratioPercent > 0,
        enter = fadeIn(tween(180)) + scaleIn(tween(220), initialScale = 0.88f),
        exit = fadeOut(tween(140)) + scaleOut(tween(180), targetScale = 0.88f),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Surface(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 8.dp)
                    .clickable(onClick = onOpen),
                shape = RoundedCornerShape(999.dp),
                color = LegadoTheme.colorScheme.surfaceContainer.copy(alpha = 0.86f),
                contentColor = LegadoTheme.colorScheme.onSurface,
                tonalElevation = 2.dp,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (state.generating) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(12.dp),
                            strokeWidth = 1.5.dp,
                            color = LegadoTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.size(6.dp))
                    }
                    Text(
                        text = condenseCapsuleText(state),
                        style = LegadoTheme.typography.labelSmall,
                    )
                }
            }
        }
    }
}

private fun condenseCapsuleText(state: ReadCondenseUiState): String = when {
    state.generating -> if (state.originalChars > 0) {
        "AI 浓缩中 ${state.ratioPercent}% · 原 ${state.originalChars} 字"
    } else {
        "AI 浓缩中 ${state.ratioPercent}%…"
    }

    state.failed -> "AI 浓缩失败 · 点击重试"
    state.ready && state.originalChars > 0 && state.condensedChars > 0 ->
        "AI 浓缩 ${state.ratioPercent}% · ${state.originalChars}→${state.condensedChars} 字"

    else -> "AI 浓缩 ${state.ratioPercent}%"
}
