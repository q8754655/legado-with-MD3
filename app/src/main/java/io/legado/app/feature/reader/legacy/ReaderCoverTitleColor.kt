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

    /** 取封面主色；失败返回 null 让调用方回落到原配色。 */
    fun resolve(coverUrl: String?): Int? {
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
                darkenIfTooLight(small.extractSeedColor())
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

    /** 掌阅规范：标题不用浅色/亮色，过亮则按比例压暗保证可读。 */
    private fun darkenIfTooLight(argb: Int): Int {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(argb, hsl)
        if (hsl[2] > 0.58f) {
            hsl[2] = 0.42f
            return ColorUtils.HSLToColor(hsl)
        }
        return argb
    }
}
