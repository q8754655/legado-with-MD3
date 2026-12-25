package io.legado.app.feature.reader.legacy

import android.graphics.BitmapFactory
import android.util.Log
import androidx.core.graphics.ColorUtils
import io.legado.app.ui.theme.extractSeedColor
import java.util.concurrent.ConcurrentHashMap

/**
 * 章节标题色跟随当前书封面主色调（掌阅排版规范：标题色取封面主色）。
 * 取色结果按 coverUrl 缓存，避免每次重排都解码封面。
 */
object ReaderCoverTitleColor {
    private const val TAG = "ReaderCoverTitleColor"
    private val cache = ConcurrentHashMap<String, Int>()
    private const val SAMPLE_SIZE = 96

    /**
     * 取封面主色并按阅读背景作可读性适配；失败返回 null 让调用方回落到原配色。
     * @param bgColorArgb 当前阅读背景色（ARGB），用于判断深色/浅色背景；null 时按浅色背景处理。
     */
    fun resolve(coverUrl: String?, bgColorArgb: Int? = null): Int? {
        val raw = resolveRaw(coverUrl) ?: return null
        return adaptToBackground(raw, bgColorArgb)
    }

    /** 封面原始主色（不做背景适配），用于整屏封面铺底等场景。 */
    fun resolveRaw(coverUrl: String?): Int? {
        if (coverUrl.isNullOrBlank()) return null
        cache[coverUrl]?.let { return it }
        val color = try {
            // 先只读取尺寸，避免解码整张大图占用内存。
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(coverUrl, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val sampleSize = maxOf(
                1,
                (maxOf(bounds.outWidth, bounds.outHeight) / SAMPLE_SIZE).coerceAtLeast(1),
            )
            val opts = BitmapFactory.Options().apply {
                inJustDecodeBounds = false
                inSampleSize = sampleSize
            }
            val small = BitmapFactory.decodeFile(coverUrl, opts) ?: return null
            try {
                small.extractSeedColor()
            } finally {
                if (!small.isRecycled) small.recycle()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "extract cover color failed: $coverUrl", t)
            null
        }
        if (color != null) cache[coverUrl] = color
        return color
    }

    /**
     * 掌阅规范：亮底时标题不用浅色/亮色，过亮则压暗；深色背景（夜间/深色主题）下则要保证足够亮，
     * 否则从深色封面取出来的主色在黑色背景上几乎看不见。
     */
    private fun adaptToBackground(argb: Int, bgColorArgb: Int?): Int {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(argb, hsl)
        val bgLuminance = if (bgColorArgb != null) {
            ColorUtils.calculateLuminance(bgColorArgb)
        } else {
            1.0
        }
        if (bgLuminance < 0.35) {
            // 深色背景：把标题色提到浅色区（保留色相），并限制上限避免刺眼
            val minL = 0.72f
            val maxL = 0.88f
            if (hsl[2] < minL) {
                hsl[2] = minL
                return ColorUtils.HSLToColor(hsl)
            }
            if (hsl[2] > maxL) {
                hsl[2] = maxL
                return ColorUtils.HSLToColor(hsl)
            }
            return argb
        }
        if (hsl[2] > 0.58f) {
            hsl[2] = 0.42f
            return ColorUtils.HSLToColor(hsl)
        }
        return argb
    }
}
