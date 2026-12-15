package com.anon.schedule.ui.mine

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.anon.schedule.data.ChaoxingProgressLogic
import com.anon.schedule.data.CxProgressFilter
import com.anon.schedule.data.Repo
import com.anon.schedule.data.ZhihuishuProgressLogic
import com.anon.schedule.data.ZhsProgressCourse
import com.anon.schedule.ui.common.GlassCard
import com.anon.schedule.ui.common.cardSecondaryColor
import kotlinx.coroutines.delay
import org.json.JSONObject

// ============================ 智慧树（知到）网课进度 ============================
//
// 课程列表接口（queryShareCourseInfo）用 home_key AES 加密，按「不逆向加密接口」
// 的既定原则，这里走官方「我的学堂」页面：登录后 WebView 打开课程页，
// 注入只读脚本抓取页面上渲染出来的「我的进度 / 标准进度」。
// 不播放、不提交、不碰任何刷课逻辑。
//
// 学期口径：智慧树结课是正常流程，网课不一定有线下课（课表里不一定有），
// 所以「本学期」按官方的进行中/已结束状态分，课表匹配只用于排序加权。

private const val ZHS_TAG = "ZhsProgress"

/**
 * 「在线学堂」学生首页。qiankun 壳按 activeRule 挂载子应用：学生首页的 activeRule
 * 是 /onlinestuh5（entry=onlinestuh5.zhihuishu.com），之前的 /onlineweb/student/course
 * 不匹配任何 activeRule，子应用永远不挂载 → 空壳。必须桌面 UA，移动 UA 会被甩去下载页。
 */
private const val ZHS_PROBE_URL =
    "https://onlineweb.zhihuishu.com/onlinestuh5"

/** 桌面 UA：课程列表子应用检测到移动 UA 会甩去 App 下载页，必须按桌面渲染 */
private const val ZHS_DESKTOP_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

// ============================ 登录态快照 ============================
// 智慧树登录后服务端下发的会话 cookie 没有过期时间，WebView 进程被系统回收后
// 容易丢，表现就是「昨天登的今天又要登」。这里在解析成功 / 页面正常时把 cookie
// 按域存一份到 App 私有目录，下次加载前先写回 CookieManager；服务端已失效时
// 依旧会被甩到登录页，不会产生副作用。只存在本机，不进备份、不上传。

private const val ZHS_COOKIE_PREFS = "zhs_cookie"
private const val ZHS_COOKIE_KEY = "snapshot"

/** 登录态涉及的三个域：passport 管登录，另外两个是课程页与子应用 */
private val ZHS_COOKIE_HOSTS = listOf(
    "https://passport.zhihuishu.com",
    "https://onlinestuh5.zhihuishu.com",
    "https://onlineweb.zhihuishu.com"
)

/** 按域保存当前 cookie，每行「url|cookie」 */
private fun saveZhsCookies(ctx: Context) {
    val cm = CookieManager.getInstance()
    val sb = StringBuilder()
    ZHS_COOKIE_HOSTS.forEach { host ->
        val c = runCatching { cm.getCookie(host) }.getOrNull()
        if (!c.isNullOrBlank()) sb.append(host).append('|').append(c).append('\n')
    }
    if (sb.isEmpty()) return
    ctx.getSharedPreferences(ZHS_COOKIE_PREFS, Context.MODE_PRIVATE)
        .edit().putString(ZHS_COOKIE_KEY, sb.toString()).apply()
    runCatching { cm.flush() }
}

/** 把上次保存的 cookie 写回 CookieManager */
private fun restoreZhsCookies(ctx: Context) {
    val raw = ctx.getSharedPreferences(ZHS_COOKIE_PREFS, Context.MODE_PRIVATE)
        .getString(ZHS_COOKIE_KEY, null) ?: return
    val cm = CookieManager.getInstance()
    raw.lineSequence().filter { it.contains('|') }.forEach { line ->
        val host = line.substringBefore('|')
        line.substringAfter('|')
            .split(';')
            .map { it.trim() }
            .filter { it.contains('=') }
            .forEach { cm.setCookie(host, it) }
    }
    runCatching { cm.flush() }
}

/**
 * 布局修复：智慧树登录/课程 SPA 在 WebView 首次布局前初始化时会拿到 0 高度，
 * 把整条高度链塌成 0（页面白屏），且不听 resize。这里补一次 resize，
 * 仍塌着就用内联 !important 把高度链撑开（内联 important 优先级最高，实测有效）。
 */
private fun zhsLayoutFixJs(): String = """
(function () {
  window.dispatchEvent(new Event('resize'));
  setTimeout(function () {
    var b = document.body ? document.body.getBoundingClientRect() : null;
    if (b && b.height < 100) {
      var els = [document.documentElement, document.body].concat(
        Array.prototype.slice.call(document.querySelectorAll(
          '.login_center_app_overflow,.site-root-wrap,.layout,.layout-right')));
      els.forEach(function (el) {
        if (!el) return;
        el.style.setProperty('height', '100vh', 'important');
        el.style.setProperty('min-height', '100vh', 'important');
        el.style.setProperty('overflow', 'visible', 'important');
      });
    }
  }, 500);
})();
"""

/**
 * 课程解析脚本（只读）：学生首页是 qiankun 子应用，课程卡片是 ul.datalist 下的 <dl>。
 * 页面只渲染当前激活状态 tab 的课：先抓「进行中」，再点所有「已完成」tab 抓第二批，
 * 合并去重后回传。每门课取 .courseName / .processNum / .teacherName 和成绩分析链接里的
 * recruitId、courseId、fromUrl（学习页）。不播放、不提交。
 */
private fun zhsParseJs(): String = """
(function () {
  function push(o) { try { window.zhs_progress.push(JSON.stringify(o)); } catch (e) {} }
  console.log('ZHS_PARSE_START');
  function pick(url, key) { var m = new RegExp(key + '=([^&]+)').exec(url || ''); return m ? m[1] : ''; }
  function parseCards(ended) {
    var out = [];
    var dls = document.querySelectorAll('dl');
    for (var i = 0; i < dls.length; i++) {
      var dl = dls[i];
      var nm = dl.querySelector('.courseName');
      if (!nm) continue;
      var name = (nm.textContent || '').trim();
      if (!name) continue;
      var r = dl.getBoundingClientRect();
      if (r.width <= 0 || r.height <= 0) continue; // 只取当前激活 tab 里可见的课
      var pct = -1;
      var pn = dl.querySelector('.processNum');
      if (pn) { var mm = /([\d.]+)/.exec(pn.textContent || ''); if (mm) pct = parseFloat(mm[1]); }
      var teacher = '', school = '';
      var tn = dl.querySelector('.teacherName');
      if (tn) {
        var sp = tn.querySelectorAll('span'), txts = [];
        for (var s = 0; s < sp.length; s++) { var tx = (sp[s].textContent || '').trim(); if (tx) txts.push(tx); }
        teacher = txts[0] || '';
        school = txts.length > 1 ? txts[txts.length - 1] : '';
      }
      var rid = '', cid = '', url = '';
      var a = dl.querySelector('a[href*="recruitId"]');
      if (a) {
        var h = a.href || '';
        rid = pick(h, 'recruitId'); cid = pick(h, 'courseId');
        var fu = pick(h, 'fromUrl');
        if (fu) { try { url = decodeURIComponent(fu); } catch (e) { url = fu; } } else url = h;
      }
      var key = (rid && cid) ? (rid + '_' + cid) : (cid || name);
      out.push({ key: key, rid: rid, name: name, pct: pct, teacher: teacher, school: school, url: url, ended: ended });
    }
    return out;
  }
  function clickTab(txt) {
    var spans = document.querySelectorAll('div.title span'), n = 0;
    for (var j = 0; j < spans.length; j++) {
      if ((spans[j].textContent || '').trim() === txt) { try { spans[j].click(); n++; } catch (e) {} }
    }
    return n;
  }
  // 先重置回「进行中」，保证无论当前停在哪个 tab，第一批都是进行中
  clickTab('进行中');
  setTimeout(function () {
    var inhand = parseCards(false);
    var clicked = clickTab('已完成');
    console.log('ZHS_PARSE inhand=' + inhand.length + ' clickedCompleted=' + clicked);
    if (clicked === 0) { push({ ok: true, stage: 'list', courses: inhand }); return; }
    setTimeout(function () {
      var completed = parseCards(true);
      var map = {}, all = [];
      function add(c) { if (!map[c.key]) { map[c.key] = 1; all.push(c); } }
      for (var a = 0; a < inhand.length; a++) add(inhand[a]);
      for (var b = 0; b < completed.length; b++) add(completed[b]);
      console.log('ZHS_PARSE completed=' + completed.length + ' total=' + all.length);
      push({ ok: true, stage: 'list', courses: all });
    }, 1200);
  }, 700);
})();
"""

/**
 * 轮询等 qiankun 子应用把课程卡片（dl .courseName）渲染出来，出现就立刻注入解析脚本。
 * 固定等 6 秒是早期为保险留的余量，实测通常 1~2 秒就绪；最多轮询约 9 秒，
 * 超时也注入一次，交给脚本自己兜底。
 */
private fun injectWhenReady(view: WebView, tries: Int) {
    val cur = (view.url ?: "").lowercase()
    if (cur.contains("passport") || cur.contains("login")) return
    if (tries == 0) {
        view.postDelayed({ injectWhenReady(view, 1) }, 800)
        return
    }
    runCatching {
        view.evaluateJavascript(
            "(function(){return document.querySelectorAll('dl .courseName').length;})()"
        ) { r ->
            val n = r.trim('"').toIntOrNull() ?: 0
            if (n > 0 || tries >= 18) view.evaluateJavascript(zhsParseJs(), null)
            else view.postDelayed({ injectWhenReady(view, tries + 1) }, 500)
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun ZhihuishuProgressTab(refreshTick: Int, holder: ProgressWebHolder, registerBack: ((() -> Boolean)?) -> Unit) {
    val st by Repo.state.collectAsState()
    val ctx = LocalContext.current
    var webView by remember { mutableStateOf(holder.webView) }
    var needLogin by remember { mutableStateOf(false) }
    var showWeb by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    // 0=本学期（进行中） 1=全部 2=已隐藏
    var filterIndex by rememberSaveable { mutableIntStateOf(0) }

    val currentNames = remember(st.courses, st.currentTableId) {
        st.courses.filter { it.tableId == st.currentTableId }.map { it.name }.toSet()
    }
    val filter = CxProgressFilter.entries[filterIndex.coerceIn(0, 2)]
    val shown = remember(st.zhsProgress, filterIndex, currentNames) {
        ZhihuishuProgressLogic.sorted(
            ZhihuishuProgressLogic.filtered(st.zhsProgress, filter, currentNames),
            currentNames
        )
    }
    val summary = remember(shown) { ZhihuishuProgressLogic.summary(shown) }
    val lastSync = st.zhsProgress.maxOfOrNull { it.updatedAt } ?: 0L

    /** 打开课程页探针；被甩到登录页就全屏让用户登录 */
    fun probe(wv: WebView? = webView) {
        loading = true
        status = "正在读取智慧树课程页…"
        wv?.loadUrl(ZHS_PROBE_URL)
    }

    fun applyProbe(json: String) {
        try {
            val o = JSONObject(json)
            if (!o.optBoolean("ok")) {
                loading = false
                status = "读取失败，点右上角刷新再试一次"
                return
            }
            val arr = o.optJSONArray("courses") ?: org.json.JSONArray()
            // 解析成功说明登录态有效，顺手存一份 cookie 快照
            saveZhsCookies(ctx)
            val prev = Repo.state.value.zhsProgress.associateBy { it.courseId }
            val list = ArrayList<ZhsProgressCourse>()
            val now = System.currentTimeMillis()
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: continue
                val key = c.optString("key")
                val name = c.optString("name")
                if (key.isEmpty() || name.isEmpty()) continue
                val old = prev[key]
                val pct = c.optDouble("pct", -1.0)
                list.add(
                    ZhsProgressCourse(
                        courseId = key,
                        recruitId = c.optString("rid"),
                        name = name,
                        percent = pct,
                        standardPercent = -1.0,
                        url = c.optString("url"),
                        ended = c.optBoolean("ended"),
                        synced = pct >= 0.0,
                        hidden = old?.hidden ?: false,
                        updatedAt = now
                    )
                )
            }
            if (list.isEmpty() && Repo.state.value.zhsProgress.isNotEmpty()) {
                // 这次没读到课程：保留上次结果，别让一次异常把页面清空
                loading = false
                status = "这次没读到课程，先保留上次结果"
                return
            }
            Repo.update { it.copy(zhsProgress = list) }
            loading = false
            val ongoing = list.count { !it.ended }
            status = if (list.isEmpty()) "没有读到课程，先确认智慧树里已经选课～"
            else "已同步 ${list.size} 门课（进行中 $ongoing 门）"
            Log.i(ZHS_TAG, "synced ${list.size} courses, ongoing=$ongoing")
        } catch (e: Exception) {
            loading = false
            status = "解析失败：${e.message}"
        }
    }

    val bridge = remember {
        object {
            @JavascriptInterface
            fun push(json: String) {
                android.os.Handler(android.os.Looper.getMainLooper()).post { applyProbe(json) }
            }
        }
    }

    // 抓取超时兜底
    LaunchedEffect(loading, needLogin) {
        if (loading && !needLogin) {
            delay(60_000)
            if (loading) {
                loading = false
                status = "读取超时了，点右上角刷新再试一次～"
            }
        }
    }

    DisposableEffect(Unit) {
        registerBack {
            if (showWeb) {
                showWeb = false
                true
            } else false
        }
        onDispose {
            registerBack(null)
            runCatching { CookieManager.getInstance().flush() }
            // WebView 由外壳持有、跨 tab 切换复用，这里不销毁（真正销毁在外壳 onDispose）
        }
    }

    BackHandler(enabled = showWeb) {
        showWeb = false
    }

    // 顶栏刷新按钮
    var lastTick by remember { mutableIntStateOf(refreshTick) }
    LaunchedEffect(refreshTick) {
        if (refreshTick != lastTick) {
            lastTick = refreshTick
            probe()
        }
    }

    Box(Modifier.fillMaxSize()) {
        // WebView 始终保持全屏尺寸垫在底下：智慧树的 SPA 会按初始化时的视口算布局，
        // 缩成 1dp 再放大整页高度会塌成 0（登录页白屏）。平时用不透明列表盖住它。
        AndroidView(
            // 白底衬：网页自身不画背景时，深色 App 背景会把深色文字吞掉
            modifier = Modifier.fillMaxSize().background(Color.White),
            factory = { c ->
                val wv = holder.webView ?: WebView(lightUiModeContext(c)).apply {
                    // 页面 body 是透明的，深色 App 背景会让深色文字看不见：铺一层白底
                    setBackgroundColor(android.graphics.Color.WHITE)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.disableAutoDark()
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                    settings.userAgentString = ZHS_DESKTOP_UA
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    CookieManager.getInstance().setAcceptCookie(true)
                }
                holder.webView = wv
                wv.apply {
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    addJavascriptInterface(bridge, "zhs_progress")
                    webChromeClient = object : WebChromeClient() {
                        override fun onConsoleMessage(m: ConsoleMessage?): Boolean {
                            val msg = m?.message().orEmpty()
                            if (msg.startsWith("ZHS_") || m?.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                                Log.i(ZHS_TAG, "console[${m?.messageLevel()}] $msg")
                            }
                            return true
                        }
                    }
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, url: String) {
                            Log.i(ZHS_TAG, "page: $url")
                            val u = url.lowercase()
                            if (showWeb) return
                            when {
                                u.contains("passport") || u.contains("login") -> {
                                    needLogin = true
                                    loading = false
                                    status = "请先登录智慧树（账号密码只在页面里提交，本应用不保存）"
                                    view.postDelayed({ view.evaluateJavascript(zhsLayoutFixJs(), null) }, 1500)
                                }
                                else -> {
                                    needLogin = false
                                    // 已经进到课程页，说明登录态有效：存一份 cookie 快照
                                    saveZhsCookies(ctx)
                                    view.postDelayed({ view.evaluateJavascript(zhsLayoutFixJs(), null) }, 1200)
                                    // 不等固定的 6 秒：轮询到课程卡片出现就立刻注入解析脚本
                                    injectWhenReady(view, 0)
                                }
                            }
                        }
                    }
                    webView = this
                    if (!holder.loaded) {
                        holder.loaded = true
                        // 先把上次的登录态写回，能免登录就免
                        restoreZhsCookies(ctx)
                        loading = true
                        status = "正在读取智慧树课程页…"
                        loadUrl(ZHS_PROBE_URL)
                    } else {
                        // 复用已有 WebView：不重新导航；若停在登录页则恢复登录提示
                        val cur = (url ?: "").lowercase()
                        if (cur.contains("passport") || cur.contains("login")) {
                            needLogin = true
                            loading = false
                            status = "请先登录智慧树（账号密码只在页面里提交，本应用不保存）"
                        } else {
                            needLogin = false
                        }
                    }
                }
                wv
            }
        )

        if (!needLogin && !showWeb) {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 110.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
            ) {
                item {
                    GlassCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(0.dp)) {
                        Column(Modifier.fillMaxWidth().padding(16.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "智慧树 · ${summary.courses} 门课",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Spacer(Modifier.height(3.dp))
                                    Text(
                                        if (summary.avgPercent != null) "平均进度 ${summary.avgPercent}%"
                                        else "还没有进度数据",
                                        style = MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp),
                                        color = cardSecondaryColor()
                                    )
                                }
                                Text(
                                    if (summary.avgPercent != null) "${summary.avgPercent}%" else "—",
                                    style = MaterialTheme.typography.headlineMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Spacer(Modifier.height(10.dp))
                            ProgressBar(fraction = (summary.avgPercent ?: 0) / 100f)
                            val sync = ChaoxingProgressLogic.syncText(lastSync)
                            if (sync.isNotEmpty()) {
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    "上次同步：$sync",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cardSecondaryColor()
                                )
                            }
                            if (!loading && status.isNotEmpty()) {
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    status,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (status.contains("失败") || status.contains("超时"))
                                        MaterialTheme.colorScheme.error else cardSecondaryColor()
                                )
                            }
                        }
                    }
                }
                item { FilterRow(filterIndex) { filterIndex = it } }

                if (shown.isEmpty()) {
                    item {
                        Text(
                            when (filter) {
                                CxProgressFilter.Semester ->
                                    if (st.zhsProgress.isEmpty()) "还没有同步过，点右上角刷新一下～"
                                    else "进行中的课程都看完了，去「全部」里看看？"
                                CxProgressFilter.All -> "没有课程数据，点右上角刷新试试"
                                CxProgressFilter.Hidden -> "还没有手动隐藏的课程"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 24.dp)
                        )
                    }
                }

                items(shown, key = { it.courseId }) { course ->
                    ZhsCourseCard(
                        course = course,
                        onToggleHidden = {
                            Repo.update { s ->
                                s.copy(zhsProgress = s.zhsProgress.map {
                                    if (it.courseId == course.courseId) it.copy(hidden = !it.hidden) else it
                                })
                            }
                        },
                        onOpen = {
                            showWeb = true
                            val u = course.url.ifBlank { ZHS_PROBE_URL }
                            webView?.postDelayed({ webView?.loadUrl(u) }, 150)
                        }
                    )
                }

                item {
                    Text(
                        "进度只做统计：读的是智慧树官方页面上的「我的进度」，不会自动播放、不会提交任何任务。",
                        style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp, bottom = 8.dp)
                    )
                }
            }
        }

        if (needLogin) {
            Button(
                onClick = {
                    needLogin = false
                    probe()
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 24.dp, vertical = 36.dp)
                    .fillMaxWidth()
            ) {
                Text("登录完成后点这里继续")
            }
        }

        if (loading && !needLogin) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 8.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Text(
                    "正在同步…",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(start = 8.dp)
                )
            }
        }
    }
}

@Composable
private fun ZhsCourseCard(
    course: ZhsProgressCourse,
    onToggleHidden: () -> Unit,
    onOpen: () -> Unit
) {
    val pct = ZhihuishuProgressLogic.percentOf(course)
    GlassCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(0.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    Text(
                        course.name.ifBlank { "未命名课程" },
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (course.ended) {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            "已结课",
                            style = MaterialTheme.typography.bodySmall,
                            color = cardSecondaryColor()
                        )
                    }
                }
                Text(
                    if (pct != null) "$pct%" else "—",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Spacer(Modifier.height(10.dp))
            ProgressBar(fraction = if (pct != null) pct / 100f else 0f)
            if (course.standardPercent >= 0.0) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "标准进度 ${course.standardPercent.toInt()}%",
                    style = MaterialTheme.typography.bodySmall,
                    color = cardSecondaryColor()
                )
            }
            Row(
                horizontalArrangement = Arrangement.End,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
            ) {
                TextButton(onClick = onToggleHidden) {
                    Text(if (course.hidden) "取消隐藏" else "隐藏")
                }
                TextButton(onClick = onOpen) { Text("去学习") }
            }
        }
    }
}