package com.anon.schedule.ui.mine

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.anon.schedule.data.CxProgressCourse
import com.anon.schedule.data.CxProgressFilter
import com.anon.schedule.data.ChaoxingProgressLogic
import com.anon.schedule.data.Repo
import com.anon.schedule.ui.common.GlassCard
import com.anon.schedule.ui.common.cardSecondaryColor
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

// ============================ 学习通网课进度 ============================
//
// 链路（2026-12 对照 yatori-go-core 验证）：
//   1. 复用 ChaoxingScreen 登录后的 Cookie，进入 mooc1-api 域的聚合页；
//   2. 同源 fetch /mycourse/backclazzdata 拿到全部课程（courseId / classId / cpi）；
//   3. 逐门课 fetch /gas/clazz 拿章节树、开课日期和任务点总数；
//   4. POST /job/myjobsnodesmap 拿每个章节的 finishcount / totalcount，
//      汇总出「任务点 12/20 · 60%」；
//   5. 结果经 JS Bridge 回传，合并手动隐藏标记后存进 AppState 缓存。
//
// 只读统计：不进入课程、不播放、不提交任何东西。

private const val CXP_TAG = "CxProgress"

/**
 * 网课相关网页（学习通 / 智慧树）都是浅色设计，系统深色模式下 WebView 会做
 * 算法反色：背景变黑但文字、输入框没跟着反，登录页变成黑底黑字看不清。
 * 这里关掉自动反色，让网页按原样渲染（和正方教务的处理一致）。
 */
internal fun WebSettings.disableAutoDark() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        isAlgorithmicDarkeningAllowed = false
    } else {
        @Suppress("DEPRECATION")
        forceDark = WebSettings.FORCE_DARK_OFF
    }
}

/** 登录页：和「我的作业 / 考试」共用同一个 WebView CookieStore */
private const val CXP_LOGIN_URL =
    "https://passport2.chaoxing.com/mlogin?refer=https%3A%2F%2Fi.chaoxing.com"

/** 同源探针页：直接打开课程列表 JSON，比 work/stu-work 轻得多，加载完就能注入脚本 */
private const val CXP_PROBE_URL =
    "https://mooc1-api.chaoxing.com/mycourse/backclazzdata?view=json&rss=1"

/**
 * 学习通 App 的 UA：mooc1-api 的 gas 系列接口只放行客户端 UA，浏览器 UA 会直接 403。
 * schild 是固定盐 + 设备参数拼接后的 MD5（算法对照 yatori-go-core 的 MobileUASign）。
 */
private const val CXP_APP_UA =
    "Dalvik/2.1.0 (Linux; U; Android 9; MI10 Build/SKQ1.210216.001) " +
        "(schild:3204cfaa355e098ef9356b38df620229) (device:MI10) Language/zh_CN " +
        "com.chaoxing.mobile/ChaoXingStudy_3_6.4.5_android_phone_10831_263 (@Kalimdor)_a3f8c2d95b714e60"

/** 探针页用 App UA 加载，页内 fetch 会继承 WebView 的 UA */
private fun WebView.loadProbe() {
    settings.userAgentString = CXP_APP_UA
    loadUrl(CXP_PROBE_URL)
}

/** 登录 / 课程 / 验证等真实页面切回浏览器 UA，避免服务端按客户端渲染 */
private fun WebView.loadPage(url: String, browserUa: String) {
    settings.userAgentString = browserUa
    loadUrl(url)
}

/** 课程页（点「去学习」时打开）：stucoursemiddle 是官方中间页，服务端自己补 enc 再跳课程页 */
private fun courseUrl(c: CxProgressCourse): String =
    "https://mooc1.chaoxing.com/visit/stucoursemiddle" +
        "?courseid=${c.courseId}&clazzid=${c.classId}&cpi=${c.cpi}&vc=1"

/** 要同步的课程列表 → JS 数组 */
private fun targetsJson(list: List<CxProgressCourse>): String {
    val arr = JSONArray()
    list.forEach { c ->
        arr.put(
            JSONObject()
                .put("cid", c.courseId)
                .put("cls", c.classId)
                .put("cpi", c.cpi)
                .put("name", c.name)
        )
    }
    return arr.toString()
}

/**
 * 进度脚本，两种模式：
 *   targets = null  → 只拉一次课程列表（不碰章节接口）；
 *   targets = [...] → 只同步指定的少量课程（串行 + 1.5s 间隔，避开学习通风控）。
 */
private fun progressFetchJs(uid: String, targetsJson: String = "null"): String = """
(function () {
  function push(o) { try { window.cx_progress.push(JSON.stringify(o)); } catch (e) {} }
  console.log('CXP_JS_START');
  var uid = '$uid';
  var TARGETS = $targetsJson;
  var FIELDS = 'id,bbsid,classscore,isstart,allowdownload,chatid,name,state,isfiled,visiblescore,' +
    'hideclazz,begindate,forbidintoclazz,coursesetting.fields(id,courseid,hiddencoursecover,coursefacecheck),' +
    'course.fields(id,belongschoolid,name,infocontent,objectid,app,bulletformat,mappingcourseid,imageurl,' +
    'teacherfactor,jobcount,knowledge.fields(id,name,indexOrder,parentnodeid,status,isReview,layer,label,' +
    'jobcount,begintime,endtime,attachment.fields(id,type,objectid,extension).type(video)))';
  function num(v) { var n = parseInt(v, 10); return isNaN(n) ? 0 : n; }
  function str(v) { return v === undefined || v === null ? '' : String(v); }
  function isVerify(t) { return !!t && t.indexOf('invalid_verify') >= 0; }
  function pick(url, key) {
    var m = new RegExp(key + '=([^&]+)').exec(str(url));
    return m ? m[1] : '';
  }
  // begindate 可能是毫秒/秒时间戳，也可能是 "2025-09-01 00:00:00" 这种字符串，统一换成 epochDay
  function dayOf(v) {
    if (v === undefined || v === null || v === '') return 0;
    var s = String(v).trim();
    var m = /^(\d{4})-(\d{1,2})-(\d{1,2})/.exec(s);
    if (m) return Math.floor(Date.UTC(+m[1], +m[2] - 1, +m[3]) / 86400000);
    var n = parseInt(s, 10);
    if (isNaN(n) || n <= 0) return 0;
    if (n > 100000000000) return Math.floor(n / 86400000);
    if (n > 1000000000) return Math.floor(n / 86400);
    return 0;
  }

  if (TARGETS && TARGETS.length) { runDetails(TARGETS); return; }

  fetch('/mycourse/backclazzdata?view=json&rss=1', { credentials: 'include' })
    .then(function (r) {
      console.log('CXP_CL status=' + r.status + ' type=' + (r.headers.get('content-type') || ''));
      return r.text();
    })
    .then(function (t) {
      console.log('CXP_CL_BODY len=' + t.length + ' ' + t.substring(0, 400));
      if (isVerify(t)) {
        push({ ok: false, verify: true, verifyUrl: 'https://mooc1-api.chaoxing.com/antispiderShowVerify.ac?app=1' });
        return;
      }
      var json;
      try { json = JSON.parse(t); } catch (e) { push({ ok: false, needLogin: true }); return; }
      var ch = json.channelList || [];
      var courses = [];
      for (var i = 0; i < ch.length; i++) {
        var c = ch[i] || {}, ct = c.content || {};
        var cd = (ct.course && ct.course.data && ct.course.data[0]) || {};
        // 真正的班级 id 在 courseSquareUrl 里，content.id 是内容/频道 id，拿去查 gas/clazz 会查不到
        var sq = str(cd.courseSquareUrl);
        var cid = pick(sq, 'courseId') || cd.id;
        var cls = pick(sq, 'classId') || ct.id || c.id;
        // personid 必须用 channelList 顶层的 cpi（与 yatori 一致）；
        // courseSquareUrl 里的 personId 是另一个 id，传错会让 gas/clazz 返回空数据
        var cpi = c.cpi || ct.cpi || pick(sq, 'personId');
        if (!cid || !cls) continue;
        courses.push({ cid: str(cid), cls: str(cls), cpi: str(cpi), name: str(cd.name) });
      }
      if (!courses.length) { push({ ok: true, stage: 'list', courses: [] }); return; }
      console.log('CXP_COURSE_COUNT ' + courses.length);
      push({ ok: true, stage: 'list', courses: courses });
    })
    .catch(function () { push({ ok: false, needLogin: true }); });

  /** 只同步指定课程：每门课 1 次 gas/clazz + 1 次任务点状态，串行且间隔 3s，尽量不触发风控 */
  function runDetails(courses) {
    var out = new Array(courses.length);
    var cursor = 0, finished = 0, aborted = false;

    function done() {
      if (aborted) return;
      finished++;
      if (finished === courses.length) {
        push({ ok: true, stage: 'detail', done: true });
        return;
      }
      setTimeout(startNext, 3000);
    }

    function startNext() {
      if (cursor >= courses.length) return;
      var i = cursor++;
      var c = courses[i];
      var url = '/gas/clazz?id=' + encodeURIComponent(c.cls) +
        '&personid=' + encodeURIComponent(c.cpi || uid) +
        '&view=json&fields=' + encodeURIComponent(FIELDS);
      fetch(url, { credentials: 'include' })
        .then(function (r) {
          console.log('CXP_GAS ' + i + ' status=' + r.status);
          return r.text();
        })
        .then(function (txt) {
          console.log('CXP_GAS_BODY ' + i + ' len=' + txt.length + ' ' + txt.substring(0, 200));
          if (isVerify(txt)) {
            aborted = true;
            push({ ok: false, verify: true, verifyUrl: 'https://mooc1-api.chaoxing.com/antispiderShowVerify.ac?app=1' });
            return;
          }
          var j = null;
          try { j = JSON.parse(txt); } catch (e) {}
          if (!j || !j.data || !j.data.length) {
            out[i] = { cid: c.cid, cls: c.cls, cpi: c.cpi, name: c.name,
              error: '接口没有返回课程数据' + (j && j.msg ? '：' + j.msg : '') };
            return;
          }
          var d = j.data[0] || {};
          var course = (d.course && d.course.data && d.course.data[0]) || {};
          var nodes = (course.knowledge && course.knowledge.data) || [];
          // 父章节的计数通常是子节点汇总，求和时只算叶子，避免任务点被算两遍
          var hasChild = {};
          for (var p = 0; p < nodes.length; p++) {
            var pid = num((nodes[p] || {}).parentnodeid);
            if (pid !== 0) hasChild[pid] = true;
          }
          var sumJob = 0, sumUnfinished = 0, hasUnfinished = false, review = false, ids = [];
          for (var k = 0; k < nodes.length; k++) {
            var n = nodes[k] || {};
            if (num(n.isReview) === 1) review = true;
            if (hasChild[num(n.id)]) continue;
            sumJob += num(n.jobcount);
            if (n.jobUnfinishedCount !== undefined && n.jobUnfinishedCount !== null) {
              hasUnfinished = true;
              sumUnfinished += num(n.jobUnfinishedCount);
            }
            if (n.id !== undefined && n.id !== null) ids.push(String(n.id));
          }
          out[i] = {
            cid: c.cid, cls: c.cls, cpi: c.cpi,
            name: str(course.name) || c.name,
            begin: dayOf(d.begindate),
            review: review,
            total: sumJob, done: 0, unknown: true,
            error: ''
          };
          return queryStatus(c, ids).then(function (st) {
            if (st) {
              out[i].total = st.total;
              out[i].done = st.done;
              out[i].unknown = false;
            } else if (hasUnfinished) {
              out[i].total = sumJob;
              out[i].done = Math.max(0, sumJob - sumUnfinished);
              out[i].unknown = false;
            } else if (sumJob <= 0) {
              out[i].total = 0;
              out[i].done = 0;
              out[i].unknown = false;
            }
          });
        })
        .catch(function () {
          out[i] = { cid: c.cid, cls: c.cls, cpi: c.cpi, name: c.name, error: '网络请求失败' };
        })
        .then(function () {
          if (!aborted && out[i]) {
            out[i].synced = true;
            push({ ok: true, stage: 'detail', course: out[i] });
          }
          done();
        });
    }

    startNext();
  }

  /**
   * 任务点状态接口。返回结构：{ "<chapterId>": {finishcount,totalcount,unfinishcount}, ... }
   * 汇总时用 totalcount，个别节点 totalcount=0 但 unfinishcount!=0 时退化为 unfinishcount。
   */
  function queryStatus(c, ids) {
    if (!ids.length) return Promise.resolve(null);
    var body = 'view=json' +
      '&nodes=' + encodeURIComponent(ids.join(',')) +
      '&clazzid=' + encodeURIComponent(c.cls) +
      '&time=' + Date.now() +
      '&userid=' + encodeURIComponent(uid) +
      '&cpi=' + encodeURIComponent(c.cpi) +
      '&courseid=' + encodeURIComponent(c.cid);
    return fetch('/job/myjobsnodesmap', {
      method: 'POST',
      credentials: 'include',
      headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
      body: body
    }).then(function (r) { return r.text(); }).then(function (t) {
      var m;
      try { m = JSON.parse(t); } catch (e) { return null; }
      if (!m || typeof m !== 'object') return null;
      var total = 0, done = 0, got = false;
      for (var id in m) {
        if (!Object.prototype.hasOwnProperty.call(m, id)) continue;
        var s = m[id];
        if (!s || typeof s !== 'object') continue;
        var tc = num(s.totalcount), fc = num(s.finishcount), uc = num(s.unfinishcount);
        total += (uc !== 0 && tc === 0) ? uc : tc;
        done += fc;
        got = true;
      }
      return got ? { total: total, done: done } : null;
    }).catch(function () { return null; });
  }
})();
"""

/**
 * 跨 tab 切换存活的 WebView 持有器。tab 条件组合会在切换时销毁重建，
 * 若 WebView 也跟着重建就会重新 loadUrl（每次切回都同步）＋新建表面闪屏。
 * 把 WebView 实例和「已加载」标记放在外壳层 remember 里，tab 重组时复用，
 * 只重绑回调、不重新导航；真正销毁在外壳 onDispose。
 */
internal class ProgressWebHolder {
    var webView: WebView? = null
    var loaded = false
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CourseProgressScreen(onBack: () -> Unit) {
    // 0=学习通 1=智慧树
    var platform by rememberSaveable { mutableIntStateOf(0) }
    var refreshTick by remember { mutableIntStateOf(0) }
    // tab 内部有全屏 WebView（登录/去学习）时，顶栏返回先收 WebView 再退页面
    var innerBack by remember { mutableStateOf<(() -> Boolean)?>(null) }
    val cxHolder = remember { ProgressWebHolder() }
    val zhsHolder = remember { ProgressWebHolder() }
    DisposableEffect(Unit) {
        onDispose {
            cxHolder.webView?.destroy()
            zhsHolder.webView?.destroy()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("网课进度") },
                navigationIcon = {
                    IconButton(onClick = { if (innerBack?.invoke() != true) onBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = { refreshTick++ }) {
                        Icon(Icons.Default.Refresh, contentDescription = "刷新")
                    }
                }
            )
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            PlatformRow(
                selected = platform,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 4.dp),
                onSelect = { platform = it }
            )
            Box(Modifier.weight(1f)) {
                if (platform == 0) ChaoxingProgressTab(refreshTick, cxHolder) { innerBack = it }
                else ZhihuishuProgressTab(refreshTick, zhsHolder) { innerBack = it }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun ChaoxingProgressTab(refreshTick: Int, holder: ProgressWebHolder, registerBack: ((() -> Boolean)?) -> Unit) {
    val main = remember { Handler(Looper.getMainLooper()) }
    fun ui(block: () -> Unit) = main.post(block)

    val st by Repo.state.collectAsState()
    var webView by remember { mutableStateOf(holder.webView) }
    var needLogin by remember { mutableStateOf(false) }
    var needVerify by remember { mutableStateOf(false) }
    var showWeb by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var detailCount by remember { mutableIntStateOf(0) }
    var pendingTarget by remember { mutableStateOf<String?>(null) }
    var pendingCourseUrl by remember { mutableStateOf<String?>(null) }
    var pageUa by remember { mutableStateOf("") }
    // 0=本学期 1=全部 2=已隐藏
    var filterIndex by rememberSaveable { mutableIntStateOf(0) }

    val currentNames = remember(st.courses, st.currentTableId) {
        st.courses.filter { it.tableId == st.currentTableId }.map { it.name }.toSet()
    }
    val filter = CxProgressFilter.entries[filterIndex.coerceIn(0, 2)]
    val shown = remember(st.cxProgress, filterIndex, currentNames) {
        ChaoxingProgressLogic.filtered(st.cxProgress, filter, currentNames)
            .sortedWith(
                compareBy(
                    { ChaoxingProgressLogic.percentOf(it) ?: 101 },
                    { it.name }
                )
            )
    }
    val summary = remember(shown) { ChaoxingProgressLogic.summary(shown) }
    val lastSync = st.cxProgress.maxOfOrNull { it.updatedAt } ?: 0L
    // 未同步的课收进底部折叠区，别让老学期的「未同步」卡片刷屏
    val (syncedShown, unsyncedShown) = remember(shown) { shown.partition { it.synced } }
    var unsyncedExpanded by rememberSaveable { mutableStateOf(false) }

    fun readUid(): String? {
        for (host in listOf(
            "https://mooc1-api.chaoxing.com",
            "https://i.chaoxing.com",
            "https://chaoxing.com"
        )) {
            val c = CookieManager.getInstance().getCookie(host) ?: continue
            Regex("(?:^|;\\s*)_uid=(\\d+)").find(c)?.let { return it.groupValues[1] }
        }
        return null
    }

    /** 拿 Cookie 里的 uid 开始同步；没有登录态就去登录页 */
    fun sync(wv: WebView? = webView) {
        val uid = readUid()
        if (uid == null) {
            needLogin = true
            loading = false
            status = "请先登录学习通（账号密码只在页面里提交，本应用不保存）"
            wv?.loadPage(CXP_LOGIN_URL, pageUa)
        } else {
            needLogin = false
            loading = true
            status = "正在读取课程进度…"
            wv?.loadProbe()
        }
    }

    fun applyResult(json: String) {
        try {
            val o = JSONObject(json)
            if (o.optBoolean("needLogin")) {
                loading = false
                needLogin = true
                status = "登录已失效，请重新登录学习通"
                return
            }
            if (!o.optBoolean("ok")) {
                loading = false
                if (o.optBoolean("verify")) {
                    needVerify = true
                    status = "学习通触发了安全验证，完成验证后就能继续同步"
                    val vu = o.optString("verifyUrl")
                    if (vu.isNotEmpty()) webView?.loadPage(vu, pageUa)
                } else {
                    status = "读取失败，点右上角刷新再试一次"
                }
                return
            }
            val stage = o.optString("stage")
            if (stage == "detail") {
                if (o.optBoolean("done")) {
                    loading = false
                    status = "已同步 $detailCount 门课程"
                    return
                }
                val c = o.optJSONObject("course") ?: return
                val cid = c.optString("cid")
                val cls = c.optString("cls")
                if (cid.isEmpty() || cls.isEmpty()) return
                val old = Repo.state.value.cxProgress.firstOrNull { it.courseId == cid && it.classId == cls }
                val error = c.optString("error")
                val total = c.optInt("total", 0).coerceAtLeast(0)
                val item = CxProgressCourse(
                    courseId = cid,
                    classId = cls,
                    cpi = c.optString("cpi"),
                    name = c.optString("name").ifBlank { old?.name.orEmpty() },
                    totalJobs = if (error.isNotEmpty() && old != null) old.totalJobs else total,
                    doneJobs = if (error.isNotEmpty() && old != null) old.doneJobs
                        else c.optInt("done", 0).coerceIn(0, total),
                    beginDate = if (c.has("begin")) c.optLong("begin") else old?.beginDate ?: 0L,
                    review = c.optBoolean("review"),
                    hidden = old?.hidden ?: false,
                    unknown = if (error.isNotEmpty() && old != null) old.unknown else c.optBoolean("unknown"),
                    synced = error.isEmpty(),
                    error = error,
                    updatedAt = System.currentTimeMillis()
                )
                Repo.update { s ->
                    val list = s.cxProgress.toMutableList()
                    val idx = list.indexOfFirst { it.courseId == cid && it.classId == cls }
                    if (idx >= 0) list[idx] = item else list.add(item)
                    s.copy(cxProgress = list)
                }
                detailCount++
                status = "已同步 $detailCount 门：${item.name}"
                return
            }

            // 列表阶段：只保存课程名和 id，这一步不发章节请求
            val arr = o.optJSONArray("courses") ?: JSONArray()
            val prev = Repo.state.value.cxProgress.associateBy { "${it.courseId}|${it.classId}" }
            val list = ArrayList<CxProgressCourse>()
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: continue
                val cid = c.optString("cid")
                val cls = c.optString("cls")
                if (cid.isEmpty() || cls.isEmpty()) continue
                val old = prev["$cid|$cls"]
                list.add(
                    CxProgressCourse(
                        courseId = cid,
                        classId = cls,
                        cpi = c.optString("cpi"),
                        name = c.optString("name").ifBlank { old?.name.orEmpty() },
                        totalJobs = old?.totalJobs ?: 0,
                        doneJobs = old?.doneJobs ?: 0,
                        beginDate = old?.beginDate ?: 0L,
                        review = old?.review ?: false,
                        hidden = old?.hidden ?: false,
                        unknown = old?.unknown ?: true,
                        synced = old?.synced ?: false,
                        error = old?.error.orEmpty(),
                        updatedAt = old?.updatedAt ?: 0L
                    )
                )
            }
            if (list.isEmpty() && Repo.state.value.cxProgress.isNotEmpty()) {
                // 这次没读到课程：保留上次结果，别让一次异常把页面清空
                loading = false
                status = "这次没读到课程，先保留上次结果"
                return
            }
            Repo.update { it.copy(cxProgress = list) }

            val targets = ChaoxingProgressLogic.autoTargets(list, currentNames)
            if (targets.isEmpty()) {
                loading = false
                status = if (list.isEmpty()) "没有读到课程，先确认学习通里已经选课～"
                else "课程列表已更新（${list.size} 门），本学期课程都已同步"
                return
            }
            val uid = readUid()
            if (uid == null) {
                loading = false
                needLogin = true
                status = "登录状态失效了，请重新登录学习通"
                return
            }
            detailCount = 0
            status = "正在同步本学期 ${targets.size} 门课程…"
            webView?.evaluateJavascript(progressFetchJs(uid, targetsJson(targets)), null)
        } catch (e: Exception) {
            loading = false
            status = "解析失败：${e.message}"
        }
    }

    fun syncOne(c: CxProgressCourse) {
        val uid = readUid()
        if (uid == null) {
            needLogin = true
            status = "登录状态失效了，请重新登录学习通"
            return
        }
        loading = true
        detailCount = 0
        status = "正在同步：${c.name}"
        pendingTarget = targetsJson(listOf(c))
        webView?.loadProbe()
    }

    val bridge = remember {
        object {
            @JavascriptInterface
            fun push(json: String) {
                ui { applyResult(json) }
            }
        }
    }

    LaunchedEffect(Unit) {
        if (readUid() == null) {
            needLogin = true
            status = "请先登录学习通（账号密码只在页面里提交，本应用不保存）"
        }
    }

    // 抓取超时兜底：正常几秒完成，卡住时不要一直转圈
    LaunchedEffect(loading, needLogin, needVerify) {
        if (loading && !needLogin && !needVerify) {
            delay(600_000)
            if (loading) {
                loading = false
                status = "读取超时了，点右上角刷新再试一次～"
            }
        }
    }

    DisposableEffect(Unit) {
        registerBack {
            when {
                showWeb -> {
                    showWeb = false
                    pendingCourseUrl = null
                    true
                }
                needVerify -> {
                    needVerify = false
                    true
                }
                else -> false
            }
        }
        onDispose {
            registerBack(null)
            runCatching { CookieManager.getInstance().flush() }
            // WebView 由外壳持有、跨 tab 切换复用，这里不销毁（真正销毁在外壳 onDispose）
        }
    }

    // 顶栏刷新按钮：tick 变化时触发一次同步（首次进入不算，WebView 创建时已自动拉过）
    var lastTick by remember { mutableIntStateOf(refreshTick) }
    LaunchedEffect(refreshTick) {
        if (refreshTick != lastTick) {
            lastTick = refreshTick
            sync()
        }
    }

    BackHandler(enabled = showWeb || needVerify) {
        if (showWeb) {
            showWeb = false
            pendingCourseUrl = null
        } else needVerify = false
    }

    Box(
        Modifier
            .fillMaxSize()
    ) {
            if (!needLogin && !needVerify) {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 110.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    item { SummaryCard(summary, lastSync, loading, status) }
                    item {
                        FilterRow(
                            index = filterIndex,
                            hint = "本学期只显示课表里的课，课表外自动隐藏（切「全部」可查看）"
                        ) { filterIndex = it }
                    }

                    if (shown.isEmpty()) {
                        item {
                            Text(
                                when (filter) {
                                    CxProgressFilter.Semester ->
                                        when {
                                            st.cxProgress.isEmpty() -> "还没有同步过，点右上角刷新一下～"
                                            currentNames.isNotEmpty() -> "本学期的课和当前课表都没对上，去「全部」看看？"
                                            else -> "本学期没有需要关注的课程了，去「全部」里看看？"
                                        }
                                    CxProgressFilter.All -> "没有课程数据，点右上角刷新试试"
                                    CxProgressFilter.Hidden -> "还没有手动隐藏的课程"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 24.dp)
                            )
                        }
                    }

                    items(syncedShown, key = { "${it.courseId}|${it.classId}" }) { course ->
                        CxCourseCard(
                            course = course,
                            onToggleHidden = {
                                Repo.update { s ->
                                    s.copy(cxProgress = s.cxProgress.map {
                                        if (it.courseId == course.courseId && it.classId == course.classId)
                                            it.copy(hidden = !it.hidden) else it
                                    })
                                }
                            },
                            onOpen = {
                                showWeb = true
                                pendingCourseUrl = courseUrl(course)
                                webView?.postDelayed({ webView?.loadPage(courseUrl(course), pageUa) }, 150)
                            },
                            onSync = { syncOne(course) }
                        )
                    }

                    if (unsyncedShown.isNotEmpty()) {
                        item(key = "unsynced_header") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { unsyncedExpanded = !unsyncedExpanded }
                                    .padding(horizontal = 6.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "未同步课程 · ${unsyncedShown.size} 门",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f)
                                )
                                Icon(
                                    if (unsyncedExpanded) Icons.Default.KeyboardArrowUp
                                    else Icons.Default.KeyboardArrowDown,
                                    contentDescription = if (unsyncedExpanded) "收起" else "展开",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        if (unsyncedExpanded) {
                            items(unsyncedShown, key = { "${it.courseId}|${it.classId}" }) { course ->
                                CxCourseCard(
                                    course = course,
                                    onToggleHidden = {
                                        Repo.update { s ->
                                            s.copy(cxProgress = s.cxProgress.map {
                                                if (it.courseId == course.courseId && it.classId == course.classId)
                                                    it.copy(hidden = !it.hidden) else it
                                            })
                                        }
                                    },
                                    onOpen = {
                                        showWeb = true
                                        pendingCourseUrl = courseUrl(course)
                                        webView?.postDelayed({ webView?.loadPage(courseUrl(course), pageUa) }, 150)
                                    },
                                    onSync = { syncOne(course) }
                                )
                            }
                        }
                    }

                    item {
                        Text(
                            "进度只做统计：不会自动播放、不会提交任何任务。点「去学习」会在应用内打开学习通课程页。",
                            style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 6.dp, bottom = 8.dp)
                        )
                    }
                }
            }

            // 登录时全屏；平时缩成 1dp 留在后台跑 JS；点「去学习」时全屏
            // 非全屏时额外置为 INVISIBLE：WebView 从 tab 切回来重新挂到视图树上时，
            // 会先按上一次的全屏尺寸绘制一帧白底（整页闪白）。不可见的 View 不绘制，白帧就没了。
            val webVisible = needLogin || needVerify || showWeb
            AndroidView(
                // 白底衬：网页自身不画背景时，深色 App 背景会把深色文字吞掉
                modifier = if (webVisible) Modifier.fillMaxSize().background(Color.White)
                else Modifier.size(1.dp),
                factory = { c ->
                    val wv = holder.webView ?: WebView(lightUiModeContext(c)).apply {
                        // 页面 body 是透明的，深色 App 背景会让深色文字看不见：铺一层白底
                        setBackgroundColor(android.graphics.Color.WHITE)
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.disableAutoDark()
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                        settings.userAgentString = settings.userAgentString.replace("; wv", "") + "; chaoxing"
                        CookieManager.getInstance().setAcceptCookie(true)
                    }
                    holder.webView = wv
                    wv.apply {
                        pageUa = settings.userAgentString
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        addJavascriptInterface(bridge, "cx_progress")
                        webChromeClient = object : WebChromeClient() {
                            override fun onConsoleMessage(m: ConsoleMessage?): Boolean {
                                val msg = m?.message().orEmpty()
                                if (msg.startsWith("CXP_")) Log.i(CXP_TAG, "web: $msg")
                                return true
                            }
                        }
                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView, url: String) {
                                Log.i(CXP_TAG, "page: $url")
                                // 页面加载完会被 AwContents 把背景重置成透明（深色模式下透出黑），再刷一次白底
                                view.setBackgroundColor(android.graphics.Color.WHITE)
                                // 页面没写背景色（body 透明），深色 App 背景会透上来把深色文字吞掉：
                                // 强制给根节点铺白底，保证登录页/课程页可读
                                view.evaluateJavascript(
                                    "(function(){try{" +
                                        "document.documentElement.style.setProperty('background-color','#ffffff','important');" +
                                        "if(document.body)document.body.style.setProperty('background-color','#ffffff','important');" +
                                        "return 1;}catch(e){return 0;}})()", null
                                )
                                val u = url.lowercase()
                                // mooc1 网页端首次访问会被甩到 space/index：把 burl（mooc.jsp SSO 入口）
                                // 拿到顶层加载，让会话 Cookie 以第一方写入，完成后再回课程页
                                if (showWeb) {
                                    val retry = pendingCourseUrl
                                    if (retry != null && u.contains("space/index")) {
                                        val burl = Uri.parse(url).getQueryParameter("burl")
                                        if (!burl.isNullOrEmpty()) {
                                            view.loadPage(burl, pageUa)
                                        } else {
                                            pendingCourseUrl = null
                                            main.postDelayed({ webView?.loadPage(retry, pageUa) }, 2500)
                                        }
                                    } else if (retry != null &&
                                        (u.contains("mooc.jsp") || u.contains("visit/courses"))
                                    ) {
                                        // mooc.jsp 做完 SSO 会落在 /visit/courses，此时会话已建立
                                        pendingCourseUrl = null
                                        main.postDelayed({ webView?.loadPage(retry, pageUa) }, 800)
                                    }
                                }
                                when {
                                    u.contains("passport2") || u.contains("mlogin") -> {
                                        if (!showWeb) ui {
                                            needLogin = true
                                            loading = false
                                        }
                                    }
                                    u.contains("backclazzdata") || u.contains("/work/stu-work") -> {
                                        if (!showWeb) {
                                            ui { needLogin = false }
                                            val uid = readUid()
                                            if (uid != null) {
                                                val pt = pendingTarget
                                                pendingTarget = null
                                                view.evaluateJavascript(progressFetchJs(uid, pt ?: "null"), null)
                                            } else {
                                                ui { needLogin = true; loading = false }
                                            }
                                        }
                                    }
                                    // 登录成功后的落地页：拿着新 Cookie 继续拉进度
                                    u.contains("i.chaoxing.com") -> {
                                        if (!showWeb && needLogin) {
                                            val uid = readUid()
                                            if (uid != null) {
                                                needLogin = false
                                                loading = true
                                                status = "正在读取课程进度…"
                                                view.loadProbe()
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        webView = this
                        if (!holder.loaded) {
                            holder.loaded = true
                            if (readUid() == null) {
                                needLogin = true
                                loading = false
                                status = "请先登录学习通（账号密码只在页面里提交，本应用不保存）"
                                loadPage(CXP_LOGIN_URL, pageUa)
                            } else {
                                needLogin = false
                                loading = true
                                status = "正在读取课程进度…"
                                loadProbe()
                            }
                        } else if (readUid() == null) {
                            // 复用已有 WebView：不重新导航，只恢复登录态
                            needLogin = true
                            loading = false
                            status = "请先登录学习通（账号密码只在页面里提交，本应用不保存）"
                        } else {
                            needLogin = false
                        }
                    }
                    // 透明底：加载完成前不露出 WebView 自带的白底
                    wv.setBackgroundColor(android.graphics.Color.TRANSPARENT)
                    // 重新挂回视图树的瞬间就按当前状态决定可不可见，避免先画一帧
                    wv.visibility = if (webVisible) View.VISIBLE else View.INVISIBLE
                    wv
                },
                update = { it.visibility = if (webVisible) View.VISIBLE else View.INVISIBLE }
            )

            // 登录 / 安全验证时 WebView 全屏，按钮浮在上面，处理完点一下就能继续
            if (needLogin || needVerify) {
                Button(
                    onClick = {
                        val wasVerify = needVerify
                        needVerify = false
                        if (wasVerify) {
                            // 给风控系统一点时间解除锁定，再发第一个请求
                            loading = true
                            status = "验证已提交，稍等几秒再同步…"
                            main.postDelayed({ sync() }, 3000)
                        } else {
                            sync()
                        }
                    },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 24.dp, vertical = 36.dp)
                        .fillMaxWidth()
                ) {
                    Text(if (needLogin) "登录完成后点这里继续" else "验证完成后点这里继续")
                }
            }

            if (loading && !needLogin && !needVerify) {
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
private fun PlatformRow(selected: Int, modifier: Modifier = Modifier, onSelect: (Int) -> Unit) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = selected == 0,
            onClick = { onSelect(0) },
            label = { Text("学习通") }
        )
        FilterChip(
            selected = selected == 1,
            onClick = { onSelect(1) },
            label = { Text("智慧树") }
        )
    }
}

@Composable
internal fun FilterRow(index: Int, hint: String? = null, onSelect: (Int) -> Unit) {
    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val labels = listOf("本学期", "全部", "已隐藏")
            labels.forEachIndexed { i, label ->
                FilterChip(
                    selected = index == i,
                    onClick = { onSelect(i) },
                    label = { Text(label) }
                )
            }
        }
        if (hint != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                hint,
                style = MaterialTheme.typography.bodySmall,
                color = cardSecondaryColor()
            )
        }
    }
}

@Composable
private fun SummaryCard(
    summary: ChaoxingProgressLogic.Summary,
    lastSync: Long,
    loading: Boolean,
    status: String
) {
    GlassCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(0.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "学习通 · ${summary.courses} 门课",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        if (summary.totalJobs > 0)
                            "已完成 ${summary.doneJobs} / ${summary.totalJobs} 个任务点"
                        else "还没有任务点数据",
                        style = MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp),
                        color = cardSecondaryColor()
                    )
                }
                Text(
                    if (summary.totalJobs > 0) "${summary.percent}%" else "—",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Spacer(Modifier.height(10.dp))
            ProgressBar(
                fraction = if (summary.totalJobs > 0) summary.percent / 100f else 0f
            )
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
                    color = if (status.contains("失败") || status.contains("超时") || status.contains("失效"))
                        MaterialTheme.colorScheme.error else cardSecondaryColor()
                )
            }
        }
    }
}

@Composable
private fun CxCourseCard(
    course: CxProgressCourse,
    onToggleHidden: () -> Unit,
    onOpen: () -> Unit,
    onSync: () -> Unit
) {
    val pct = ChaoxingProgressLogic.percentOf(course)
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
                    val meta = buildString {
                        val begin = ChaoxingProgressLogic.beginText(course.beginDate)
                        if (begin.isNotEmpty()) append("开课 $begin")
                        if (course.review) {
                            if (isNotEmpty()) append(" · ")
                            append("复习中")
                        }
                    }
                    if (meta.isNotEmpty()) {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            meta,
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
            Spacer(Modifier.height(6.dp))
            Text(
                when {
                    !course.synced && course.error.isEmpty() -> "未同步 · 点「同步」拉取任务点"
                    course.error.isNotEmpty() -> "同步失败：${course.error}"
                    course.unknown -> "任务点 ${course.totalJobs} 个 · 完成数暂不可用"
                    course.totalJobs <= 0 -> "没有任务点"
                    else -> "任务点 ${course.doneJobs}/${course.totalJobs}"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (course.error.isNotEmpty()) MaterialTheme.colorScheme.error else cardSecondaryColor()
            )
            Row(
                horizontalArrangement = Arrangement.End,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
            ) {
                TextButton(onClick = onSync) {
                    Text(if (course.synced) "更新" else "同步")
                }
                TextButton(onClick = onToggleHidden) {
                    Text(if (course.hidden) "取消隐藏" else "隐藏")
                }
                TextButton(onClick = onOpen) { Text("去学习") }
            }
        }
    }
}

@Composable
internal fun ProgressBar(fraction: Float) {
    val track = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f)
    val color = MaterialTheme.colorScheme.primary
    Box(
        Modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(track)
    ) {
        Box(
            Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .fillMaxHeight()
                .clip(RoundedCornerShape(3.dp))
                .background(if (fraction > 0f) color else Color.Transparent)
        )
    }
}
