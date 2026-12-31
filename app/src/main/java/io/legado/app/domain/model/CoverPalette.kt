package io.legado.app.domain.model

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import io.legado.app.data.entities.Book
import org.koin.core.context.GlobalContext
import java.io.File
import kotlin.math.abs

/**
 * 书封取色（主题色的第二来源）。
 *
 * 仅当主角没有可用的语义标签（sem）时才启用：从书封中取「主峰色相」当主题色。
 * 四道门槛（对应方案 v5 的头像取色思路，这里用于封面）：
 *  G1 读不到封面/解码失败 → 无信号
 *  G2 灰、白、黑像素（S<0.16 / V>0.94 / V<0.09）剔除
 *  G3 有效像素不足 6% 或主峰桶占比不足 18% → 无信号
 *  G4 只返回色相（0..359），饱和度/明度交给主题色固定配色公式
 *
 * 取色结果只用来定色相，不直接当主题色，保证标题/文字的对比度稳定。
 */
object CoverPalette {

    private const val SAMPLE = 48
    private const val BUCKETS = 36 // 每 10° 一桶

    /** 返回书封主色相（0..359），取不到返回 null。同步 IO，调用方应在 IO 线程。 */
    fun coverHue(book: Book): Int? {
        val urls = listOfNotNull(
            book.getDisplayCover()?.takeIf { it.isNotBlank() },
            book.coverUrl?.takeIf { it.isNotBlank() },
        ).distinct()
        if (urls.isEmpty()) return null
        val ctx = runCatching { GlobalContext.get().get<Context>() }.getOrNull() ?: return null
        for (raw in urls) {
            val bmp = runCatching { decode(ctx, raw) }.getOrNull() ?: continue
            val hue = runCatching { dominantHue(bmp) }.getOrNull()
            runCatching { bmp.recycle() }
            if (hue != null) return hue
        }
        return null
    }

    private fun decode(ctx: Context, raw: String): Bitmap? {
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return when {
            raw.startsWith("content://") ->
                ctx.contentResolver.openInputStream(Uri.parse(raw))?.use {
                    BitmapFactory.decodeStream(it, null, opts)
                }
            raw.startsWith("file://") -> {
                val path = Uri.parse(raw).path ?: return null
                val f = File(path)
                if (!f.exists()) null else f.inputStream().use {
                    BitmapFactory.decodeStream(it, null, opts)
                }
            }
            raw.startsWith("http", ignoreCase = true) -> null
            else -> {
                val f = File(raw)
                if (!f.exists()) null else f.inputStream().use {
                    BitmapFactory.decodeStream(it, null, opts)
                }
            }
        }
    }

    private fun dominantHue(src: Bitmap): Int? {
        if (src.width < 8 || src.height < 8) return null
        val w = SAMPLE
        val h = SAMPLE
        val bmp = Bitmap.createScaledBitmap(src, w, h, false)
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        if (bmp !== src) runCatching { bmp.recycle() }
        val buckets = FloatArray(BUCKETS)
        val hsv = FloatArray(3)
        var valid = 0
        for (p in px) {
            if (((p ushr 24) and 0xFF) < 128) continue
            Color.colorToHSV(p, hsv)
            val hue = hsv[0]
            val sat = hsv[1]
            val v = hsv[2]
            // G2：去掉灰/白/黑
            if (sat < 0.16f || v > 0.94f || v < 0.09f) continue
            valid++
            val idx = (hue / (360f / BUCKETS)).toInt().coerceIn(0, BUCKETS - 1)
            // 饱和一点、明度居中的颜色权重更高
            buckets[idx] += sat * (1f - abs(v - 0.55f)).coerceAtLeast(0.25f)
        }
        // G3：有效像素不足
        if (valid < px.size * 0.06f) return null
        var best = -1
        var bestScore = 0f
        for (i in 0 until BUCKETS) {
            // 红色系横跨 0°：用邻桶加权把 350° 和 0° 合成一个峰
            val score = buckets[(i + BUCKETS - 1) % BUCKETS] * 0.5f + buckets[i] + buckets[(i + 1) % BUCKETS] * 0.5f
            if (score > bestScore) {
                bestScore = score
                best = i
            }
        }
        val total = buckets.sum()
        if (best < 0 || total <= 0f) return null
        // 主峰桶占比不足 18% 视为没有明确主色
        if (buckets[best] / total < 0.18f) return null
        return best * (360 / BUCKETS) + 5
    }
}
