package io.legado.app.ui.main.rankings

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.gson.JsonParser
import io.legado.app.help.http.BackstageWebView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import splitties.init.appCtx
import java.io.File
import java.util.Calendar
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 榜单数据「App 内每日定时抓取」：
 * - 每天 07:30（本地时区）自动抓一次起点「白金 / 大神作家」官方名单页
 *   （www.qidian.com/dashen/authors/，页面 SSR 数据要求执行页面 JS，用 BackstageWebView 加载后取 pageContext）；
 * - 名单落盘到 filesDir/rankings/authors_live.json，[RankingAuthors] 读取时优先用它（无需重新发版）；
 * - 每次顺带轮转抓取 12 位作家的起点作者页，补全/更新「全部作品」并写入本地作品缓存；
 * - 触发时机：App 启动时若今天 07:30 的节点还没更新过就立刻补抓；进程存活时由 Handler 定时触发；
 *   App 未运行时由 AlarmManager（setAndAllowWhileIdle，无需精确闹钟权限）每日触发广播补抓。
 * 常规书榜（作品榜）本来就由 App 打开榜单时实时抓取，不走这里。
 */
object RankingAutoRefresh {

    internal const val TAG = "RankingAutoRefresh"

    private const val PREFS = "ranking_auto_refresh_v1"
    private const val ACTION_DAILY = "io.legado.app.action.RANKING_DAILY_REFRESH"
    private const val REFRESH_HOUR = 7
    private const val REFRESH_MINUTE = 30
    private const val WEB_TIMEOUT_MS = 60_000L
    private const val AUTHOR_FETCH_TIMEOUT_SEC = 9L
    private const val ROTATE_AUTHORS_PER_DAY = 12
    private const val ALARM_REQUEST_CODE = 0x5241
    private const val FAIL_COOLDOWN_MS = 30L * 60 * 1000
    private const val DAY_MS = 24L * 3600 * 1000

    private const val KEY_LAST_ATTEMPT = "last_attempt_at"
    private const val KEY_LAST_OK = "last_ok_at"
    private const val KEY_LAST_MSG = "last_msg"
    private const val KEY_PLATINUM_COUNT = "platinum_count"
    private const val KEY_MASTERS_COUNT = "masters_count"
    private const val WORKS_CACHE_FILE = "rankings/works_cache.json"

    private const val UA_MOBILE =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    data class Status(
        val lastOkAt: Long,
        val lastAttemptAt: Long,
        val message: String,
        val platinumCount: Int,
        val mastersCount: Int,
        val liveUpdatedAt: Long,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = AtomicBoolean(false)
    private val mutex = Mutex()
    private val handler = Handler(Looper.getMainLooper())
    private val timerRunnable = Runnable {
        runCatching { launchRefresh(appCtx, "timer", force = true) }
    }

    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(AUTHOR_FETCH_TIMEOUT_SEC, TimeUnit.SECONDS)
            .readTimeout(AUTHOR_FETCH_TIMEOUT_SEC + 4, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---------------- 时间节点 ----------------

    private fun todaySlot(now: Long): Long {
        val c = Calendar.getInstance()
        c.timeInMillis = now
        c.set(Calendar.HOUR_OF_DAY, REFRESH_HOUR)
        c.set(Calendar.MINUTE, REFRESH_MINUTE)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }

    private fun nextSlot(now: Long): Long {
        val today = todaySlot(now)
        return if (now < today) today else today + DAY_MS
    }

    /** 今天 07:30 的节点是否还没成功更新过（失败后 30 分钟内不重复尝试）。 */
    fun dueNow(now: Long = System.currentTimeMillis()): Boolean {
        val p = prefs(appCtx)
        val lastOk = p.getLong(KEY_LAST_OK, 0L)
        val slot = todaySlot(now)
        if (lastOk >= slot) return false
        val lastAttempt = p.getLong(KEY_LAST_ATTEMPT, 0L)
        if (lastAttempt > 0L && now - lastAttempt < FAIL_COOLDOWN_MS) return false
        // 今天的节点已过 → 该更新；或距上次成功已超过 26 小时（兜底跨天漏抓）
        return now >= slot || (lastOk > 0L && now - lastOk >= 26L * 3600 * 1000)
    }

    // ---------------- 调度入口 ----------------

    /** App 启动时调用：安排今日/次日 07:30 定时，并在今天节点未更新时立即补抓。 */
    fun schedule(context: Context) {
        val app = context.applicationContext
        runCatching {
            rescheduleNext(app)
            launchRefresh(app, "app-start")
        }.onFailure { Log.w(TAG, "schedule fail: ${it.message}") }
    }

    /** 立即尝试刷新（force=true 跳过「今天是否已更新」判断）。返回任务 Job；被跳过时返回 null。 */
    fun launchRefresh(context: Context, reason: String, force: Boolean = false): Job? {
        val app = context.applicationContext
        if (!force && !dueNow()) {
            Log.d(TAG, "skip refresh ($reason): not due")
            rescheduleNext(app)
            return null
        }
        if (!running.compareAndSet(false, true)) {
            Log.d(TAG, "skip refresh ($reason): already running")
            return null
        }
        return scope.launch {
            try {
                mutex.withLock { doRefresh(app, reason) }
            } catch (t: Throwable) {
                Log.w(TAG, "refresh fail ($reason): ${t.message}")
                val now = System.currentTimeMillis()
                runCatching {
                    prefs(app).edit()
                        .putLong(KEY_LAST_ATTEMPT, now)
                        .putString(KEY_LAST_MSG, "更新失败：" + (t.message ?: t.javaClass.simpleName))
                        .apply()
                }
            } finally {
                running.set(false)
                runCatching { rescheduleNext(app) }
            }
        }
    }

    private fun rescheduleNext(app: Context) {
        runCatching {
            handler.removeCallbacks(timerRunnable)
            val now = System.currentTimeMillis()
            val delay = (nextSlot(now) - now).coerceAtLeast(1000L)
            handler.postDelayed(timerRunnable, delay)
        }
        scheduleAlarm(app)
    }

    private fun scheduleAlarm(app: Context) {
        runCatching {
            val am = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val next = nextSlot(System.currentTimeMillis()) + 60_000L
            val intent = Intent(app, RankingAutoRefreshReceiver::class.java).setAction(ACTION_DAILY)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val pi = PendingIntent.getBroadcast(app, ALARM_REQUEST_CODE, intent, flags)
            // 非精确闹钟（无需 SCHEDULE_EXACT_ALARM 权限），系统大致在 07:31 触发即可
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi)
        }.onFailure { Log.w(TAG, "scheduleAlarm fail: ${it.message}") }
    }

    fun status(context: Context): Status {
        val p = prefs(context)
        return Status(
            lastOkAt = p.getLong(KEY_LAST_OK, 0L),
            lastAttemptAt = p.getLong(KEY_LAST_ATTEMPT, 0L),
            message = p.getString(KEY_LAST_MSG, "").orEmpty(),
            platinumCount = p.getInt(KEY_PLATINUM_COUNT, 0),
            mastersCount = p.getInt(KEY_MASTERS_COUNT, 0),
            liveUpdatedAt = runCatching { RankingAuthors.liveUpdatedAt() }.getOrDefault(0L),
        )
    }

    // ---------------- 刷新主流程 ----------------

    private suspend fun doRefresh(app: Context, reason: String) {
        val p = prefs(app)
        val attemptAt = System.currentTimeMillis()
        p.edit().putLong(KEY_LAST_ATTEMPT, attemptAt).apply()
        Log.i(TAG, "refresh start ($reason)")

        val pageJson = fetchQidianAuthorPage()
            ?: error("起点白金大神页未取到数据（可能被风控或网络异常）")
        val root = JSONObject(pageJson)

        val oldLive = runCatching {
            val f = RankingAuthors.liveFile(app)
            if (f.exists()) JSONObject(f.readText(Charsets.UTF_8)) else null
        }.getOrNull()
        val seedWorks = buildSeedWorks(app, oldLive)
        val worksCache = loadWorksCache(app).toMutableMap()

        val platinum = buildQidianEntries(root.optJSONArray("baijin"), false, worksCache, seedWorks)
        val masters = buildQidianEntries(root.optJSONArray("dashen"), true, worksCache, seedWorks)
        if (platinum.size < 50 || masters.size < 200) {
            error("起点名单异常（白金 ${platinum.size} / 大神 ${masters.size}）")
        }

        // 每天轮转 12 位作家，抓作者页补全/更新全部作品
        rotateAuthorWorks(platinum + masters, worksCache)
        saveWorksCache(app, worksCache)

        val now = System.currentTimeMillis()
        val live = JSONObject()
            .put("updatedAt", now)
            .put("source", "qidian-dashen")
            .put("platinum", JSONArray().also { arr -> platinum.forEach { arr.put(it) } })
            .put("masters", JSONArray().also { arr -> masters.forEach { arr.put(it) } })
        writeAtomic(RankingAuthors.liveFile(app), live.toString())
        RankingAuthors.reload()

        p.edit()
            .putLong(KEY_LAST_OK, now)
            .putString(KEY_LAST_MSG, "更新成功：白金 ${platinum.size} · 大神 ${masters.size}")
            .putInt(KEY_PLATINUM_COUNT, platinum.size)
            .putInt(KEY_MASTERS_COUNT, masters.size)
            .apply()
        Log.i(TAG, "refresh ok ($reason): platinum=${platinum.size} masters=${masters.size}")
    }

    // ---------------- 起点官方名单页（BackstageWebView 执行页面 JS 取 pageContext） ----------------

    private suspend fun fetchQidianAuthorPage(): String? {
        val js = """
            (function() {
              try {
                var el = document.getElementById('vite-plugin-ssr_pageContext');
                if (!el) return null;
                var ctx = JSON.parse(el.textContent || '{}');
                var pc = ctx.pageContext || ctx;
                var pd = (pc.pageProps && pc.pageProps.pageData) || {};
                function pick(list) {
                  var out = [];
                  (list || []).forEach(function(g) {
                    (g.authors || []).forEach(function(a) {
                      var mw = [];
                      (a.masterworks || []).forEach(function(w) { if (w && w.bookName) mw.push(w.bookName); });
                      out.push([
                        String(a.authorName || '').trim(),
                        a.bjUpgradeYearAt || 0,
                        a.dsUpgradeYearAt || 0,
                        a.headImage || '',
                        a.intro || '',
                        a.authorId || 0,
                        mw
                      ]);
                    });
                  });
                  return out;
                }
                var r = { baijin: pick(pd.baijin), dashen: pick(pd.dashen) };
                if (!r.baijin.length || !r.dashen.length) return null;
                return JSON.stringify(r);
              } catch (e) { return null; }
            })()
        """.trimIndent()
        for (attempt in 1..2) {
            val body = runCatching {
                BackstageWebView(
                    url = "https://www.qidian.com/dashen/authors/",
                    javaScript = js,
                    timeout = WEB_TIMEOUT_MS,
                ).getStrResponse().body
            }.onFailure { Log.w(TAG, "webview fetch fail #$attempt: ${it.message}") }.getOrNull()
            val text = body?.trim().orEmpty()
            if (text.startsWith("{") && text.length > 1000) {
                return runCatching { JSONObject(text) }.getOrNull()?.let { text }
            }
            if (attempt < 2) delay(2000)
        }
        return null
    }

    // ---------------- 名单条目组装 ----------------

    private fun buildSeedWorks(app: Context, oldLive: JSONObject?): Map<String, List<String>> {
        val map = HashMap<String, List<String>>()
        fun putFrom(arr: JSONArray?) {
            if (arr == null) return
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val name = o.optString("name").trim()
                if (name.isBlank()) continue
                val w = o.optJSONArray("works") ?: continue
                val list = ArrayList<String>(w.length())
                for (k in 0 until w.length()) {
                    val s = w.optString(k).replace('\u3000', ' ').trim()
                    if (s.isNotBlank() && s !in list) list.add(s)
                }
                if (list.isNotEmpty()) map[name] = list
            }
        }
        runCatching {
            val text = app.assets.open("rankings/authors.json").bufferedReader().use { it.readText() }
            val root = JSONObject(text)
            putFrom(root.optJSONArray("extra"))
            putFrom(root.optJSONArray("platinum"))
            putFrom(root.optJSONArray("masters"))
        }
        // 上次 App 内刷新得到的作品列表比内置 assets 更新，覆盖之
        oldLive?.let {
            putFrom(it.optJSONArray("platinum"))
            putFrom(it.optJSONArray("masters"))
        }
        return map
    }

    /**
     * 行格式（与页面 JS 中 pick() 对应）：
     * [name, bjUpgradeYearAt, dsUpgradeYearAt, headImage, intro, authorId, [masterworks...]]
     * 白金榜取 bjUpgradeYearAt 为主年份、副年份 dsUpgradeYearAt；大神榜反之（与官方名单页一致）。
     */
    private fun buildQidianEntries(
        rows: JSONArray?,
        isMaster: Boolean,
        worksCache: Map<String, List<String>>,
        seedWorks: Map<String, List<String>>,
    ): List<JSONObject> {
        if (rows == null) return emptyList()
        val out = ArrayList<JSONObject>(rows.length())
        for (i in 0 until rows.length()) {
            val row = rows.optJSONArray(i) ?: continue
            val name = row.optString(0).trim()
            if (name.isEmpty()) continue
            val bj = row.optInt(1, 0).coerceAtLeast(0)
            val ds = row.optInt(2, 0).coerceAtLeast(0)
            val year = if (isMaster) ds else bj
            val subYear = if (isMaster) bj else ds
            val avatar = row.optString(3).trim()
            val intro = row.optString(4).replace(Regex("\\s+"), " ").trim()
            val authorId = row.optString(5).trim()
            val works = LinkedHashSet<String>()
            row.optJSONArray(6)?.let { mw ->
                for (k in 0 until mw.length()) {
                    val w = mw.optString(k).replace('\u3000', ' ').trim()
                    if (w.isNotEmpty()) works.add(w)
                }
            }
            (worksCache[authorId] ?: seedWorks[name] ?: emptyList()).forEach { w ->
                val s = w.replace('\u3000', ' ').trim()
                if (s.isNotEmpty()) works.add(s)
            }
            out.add(
                JSONObject()
                    .put("name", name)
                    .put("year", year)
                    .put("subYear", subYear)
                    .put("avatar", avatar)
                    .put("intro", intro)
                    .put("works", JSONArray(works.toList()))
                    .put("authorId", authorId)
            )
        }
        return out.sortedByDescending { it.optInt("year", 0) }
    }

    // ---------------- 作者作品轮转补全 ----------------

    private suspend fun rotateAuthorWorks(
        entries: List<JSONObject>,
        worksCache: MutableMap<String, List<String>>,
    ) {
        val withId = entries.filter {
            it.optString("authorId").isNotBlank() && it.optString("name").isNotBlank()
        }
        if (withId.isEmpty()) return
        val totalRounds = (withId.size + ROTATE_AUTHORS_PER_DAY - 1) / ROTATE_AUTHORS_PER_DAY
        val round = ((System.currentTimeMillis() / DAY_MS) % totalRounds).toInt()
        val slice = withId.drop(round * ROTATE_AUTHORS_PER_DAY).take(ROTATE_AUTHORS_PER_DAY)
        var ok = 0
        for (entry in slice) {
            if (!currentCoroutineContext().isActive) break
            val id = entry.optString("authorId")
            val works = withContext(Dispatchers.IO) { fetchAuthorWorks(id) }
            if (works.isNotEmpty()) {
                worksCache[id] = works
                val merged = LinkedHashSet<String>()
                entry.optJSONArray("works")?.let { a ->
                    for (k in 0 until a.length()) {
                        val w = a.optString(k).replace('\u3000', ' ').trim()
                        if (w.isNotEmpty()) merged.add(w)
                    }
                }
                works.forEach { w ->
                    val s = w.replace('\u3000', ' ').trim()
                    if (s.isNotEmpty()) merged.add(s)
                }
                entry.put("works", JSONArray(merged.toList()))
                ok++
            }
            delay(300)
        }
        Log.i(TAG, "rotate author works: $ok/${slice.size} (round $round/$totalRounds)")
    }

    /** 起点作者页 m.qidian.com/author/{id}/ 内嵌 pageProps.pageData.allBook → 全部作品名。 */
    private fun fetchAuthorWorks(authorId: String): List<String> {
        val html = runCatching {
            val req = Request.Builder()
                .url("https://m.qidian.com/author/$authorId/")
                .header("User-Agent", UA_MOBILE)
                .header("Referer", "https://m.qidian.com/")
                .header("Accept-Language", "zh-CN,zh;q=0.9")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching ""
                resp.body?.string().orEmpty()
            }
        }.onFailure { Log.w(TAG, "author works fail $authorId: ${it.message}") }.getOrNull().orEmpty()
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html)
        for (sc in doc.select("script")) {
            val text = sc.data().takeIf { it.length > 200 } ?: sc.html()
            if (!text.contains("\"allBook\"")) continue
            val root = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull() ?: continue
            val pageData = root.get("pageContext")?.takeIf { it.isJsonObject }?.asJsonObject
                ?.get("pageProps")?.takeIf { it.isJsonObject }?.asJsonObject
                ?.get("pageData")?.takeIf { it.isJsonObject }?.asJsonObject ?: continue
            val arr = pageData.get("allBook")?.takeIf { it.isJsonArray }?.asJsonArray ?: continue
            val out = ArrayList<String>()
            arr.forEach { el ->
                val o = runCatching { el.asJsonObject }.getOrNull() ?: return@forEach
                val nm = o.get("bName")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                if (nm.isNotBlank() && nm !in out) out.add(nm)
            }
            if (out.isNotEmpty()) return out
        }
        return emptyList()
    }

    // ---------------- 本地缓存读写 ----------------

    private fun loadWorksCache(app: Context): Map<String, List<String>> {
        val out = HashMap<String, List<String>>()
        runCatching {
            val f = File(app.filesDir, WORKS_CACHE_FILE)
            if (!f.exists()) return out
            val root = JSONObject(f.readText(Charsets.UTF_8))
            val keys = root.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val arr = root.optJSONArray(id) ?: continue
                val list = ArrayList<String>(arr.length())
                for (i in 0 until arr.length()) {
                    val w = arr.optString(i).trim()
                    if (w.isNotEmpty()) list.add(w)
                }
                if (list.isNotEmpty()) out[id] = list
            }
        }.onFailure { Log.w(TAG, "load works cache fail: ${it.message}") }
        return out
    }

    private fun saveWorksCache(app: Context, cache: Map<String, List<String>>) {
        runCatching {
            val root = JSONObject()
            cache.forEach { (id, list) -> root.put(id, JSONArray(list)) }
            writeAtomic(File(app.filesDir, WORKS_CACHE_FILE), root.toString())
        }.onFailure { Log.w(TAG, "save works cache fail: ${it.message}") }
    }

    private fun writeAtomic(target: File, text: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeText(text, Charsets.UTF_8)
        if (target.exists() && !target.delete()) {
            target.writeText(text, Charsets.UTF_8)
            tmp.delete()
            return
        }
        if (!tmp.renameTo(target)) {
            target.writeText(text, Charsets.UTF_8)
            tmp.delete()
        }
    }
}

/** AlarmManager 每日 07:30 触发的广播接收器：短时拉起刷新任务后即返回，避免广播 ANR。 */
class RankingAutoRefreshReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val app = context.applicationContext
        val pending = goAsync()
        val finished = AtomicBoolean(false)
        fun finishOnce() {
            if (finished.compareAndSet(false, true)) {
                runCatching { pending.finish() }
            }
        }
        try {
            val job = RankingAutoRefresh.launchRefresh(app, "alarm")
            if (job == null) {
                finishOnce()
            } else {
                job.invokeOnCompletion { finishOnce() }
                // 广播最多只等 8 秒，剩余抓取在进程内继续；未完成的下次启动会按 due 判断补抓
                Handler(Looper.getMainLooper()).postDelayed({ finishOnce() }, 8000L)
            }
        } catch (t: Throwable) {
            Log.w(RankingAutoRefresh.TAG, "receiver fail: ${t.message}")
            finishOnce()
        }
    }
}
