package com.anon.schedule.ui.mine

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.anon.schedule.data.ChaoxingProgressLogic
import com.anon.schedule.data.CxProgressFilter
import com.anon.schedule.data.Repo
import com.anon.schedule.data.SecurePrefs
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

/**
 * 清掉智慧树相关域的全部 cookie + 登录态快照。
 * 用于登录页跳转死循环（login.zhihuishu.com ↔ passport.zhihuishu.com）时的自救：
 * 只清智慧树，不动学习通等其他平台的 WebView cookie。
 */
private fun resetZhsLoginCookies(ctx: Context) {
    val cm = CookieManager.getInstance()
    val hosts = listOf(
        "https://login.zhihuishu.com",
        "https://passport.zhihuishu.com",
        "https://user.zhihuishu.com",
        "https://www.zhihuishu.com",
        "https://onlineweb.zhihuishu.com",
        "https://onlinestuh5.zhihuishu.com",
        "https://onlineservice-api.zhihuishu.com"
    )
    hosts.forEach { host ->
        val raw = runCatching { cm.getCookie(host) }.getOrNull().orEmpty()
        raw.split(';').map { it.trim().substringBefore('=') }
            .filter { it.isNotBlank() }
            .forEach { name ->
                cm.setCookie(host, "$name=; Max-Age=0; path=/")
                cm.setCookie(host, "$name=; Max-Age=0; path=/; domain=.zhihuishu.com")
            }
    }
    ctx.getSharedPreferences(ZHS_COOKIE_PREFS, Context.MODE_PRIVATE)
        .edit().remove(ZHS_COOKIE_KEY).apply()
    runCatching { cm.flush() }
}

/** 日志脱敏：隐藏 URL 里的一次性 token 参数值 */
private fun redactZhsUrl(u: String): String =
    u.replace(Regex("([?&](?:pwd|ticket|token)=)[^&]+"), "$1***")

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

/** 智慧树自动登录凭据：学校 + 学号 + 密码（Keystore 加密只存本机） */
internal data class ZhsLogin(val school: String, val user: String, val pwd: String)

/**
 * 智慧树账号密码（Keystore 加密存本机，只用于登录页自动填充）。
 * 存法跟教务一致走 [SecurePrefs]，不落明文、不上传。
 */
internal object ZhsCreds {
    private const val K_SCHOOL = "zhs_school"
    private const val K_USER = "zhs_user"
    private const val K_PWD = "zhs_pwd"

    fun load(context: Context): ZhsLogin? {
        val user = SecurePrefs.getString(context, K_USER)?.takeIf { it.isNotBlank() } ?: return null
        val pwd = SecurePrefs.getString(context, K_PWD)?.takeIf { it.isNotBlank() } ?: return null
        val school = SecurePrefs.getString(context, K_SCHOOL).orEmpty()
        return ZhsLogin(school, user, pwd)
    }

    fun save(context: Context, school: String, user: String, pwd: String) {
        SecurePrefs.putString(context, K_SCHOOL, school)
        SecurePrefs.putString(context, K_USER, user)
        SecurePrefs.putString(context, K_PWD, pwd)
    }

    fun clear(context: Context) {
        SecurePrefs.remove(context, K_SCHOOL)
        SecurePrefs.remove(context, K_USER)
        SecurePrefs.remove(context, K_PWD)
    }
}

/**
 * 自动登录脚本：智慧树新登录页（login.zhihuishu.com，Element Plus）默认停在「学号登录」，
 * 先用页面自己的学校下拉框搜索并选中学校（远程搜索，等选项出现再点），再填学号密码、
 * 勾选协议、点页面自己的「登录」按钮。之后弹出的网易易盾滑块验证由用户手动拖一下完成。
 * 没保存学校（旧版本存的凭据）时不自动提交，避免用错表单把账号试错锁掉。
 */
private fun zhsAutoLoginJs(school: String, user: String, pwd: String): String = """
(function(){
  try{
    var LOG='ZHS_AUTO ', SCHOOL=${JSONObject.quote(school)}, USER=${JSONObject.quote(user)}, PWD=${JSONObject.quote(pwd)};
    function visible(el){
      if(!el) return false;
      var r=el.getBoundingClientRect(), s=window.getComputedStyle(el);
      return r.width>0 && r.height>0 && s.display!=='none' && s.visibility!=='hidden';
    }
    function setVal(el,v){
      var setter=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set;
      setter.call(el,v);
      el.dispatchEvent(new Event('input',{bubbles:true}));
      el.dispatchEvent(new Event('change',{bubbles:true}));
    }
    function findTab(name){
      var tabs=document.querySelectorAll('.el-tabs__item');
      for(var i=0;i<tabs.length;i++){
        if((tabs[i].textContent||'').trim()===name && visible(tabs[i])) return tabs[i];
      }
      return null;
    }
    function pickSchoolInput(){
      var ins=document.querySelectorAll('input[name="school"]');
      for(var i=0;i<ins.length;i++){ if(visible(ins[i])) return ins[i]; }
      return null;
    }
    function agreeIfNeeded(){
      var cbs=document.querySelectorAll('input[type="checkbox"]');
      for(var i=0;i<cbs.length;i++){
        var cb=cbs[i]; if(cb.checked) continue;
        var wrap=cb.closest('.el-checkbox') || cb.parentElement;
        if(!wrap || !visible(wrap)) continue;
        var t=wrap.textContent||'';
        if(t.indexOf('同意')>=0 || t.indexOf('阅读')>=0 || t.indexOf('协议')>=0 || cbs.length===1){
          wrap.click();
          return;
        }
      }
    }
    function submit(){
      var u=null, us=document.querySelectorAll('input[name="username"]');
      for(var i=0;i<us.length;i++){ if(visible(us[i])){ u=us[i]; break; } }
      var p=null, ps=document.querySelectorAll('input[type="password"]');
      for(var j=0;j<ps.length;j++){ if(visible(ps[j])){ p=ps[j]; break; } }
      if(!u || !p){ console.log(LOG+'noform'); return; }
      if(u.value || p.value){ console.log(LOG+'filled'); return; }
      setVal(u, USER);
      setVal(p, PWD);
      agreeIfNeeded();
      var btn=null, cands=document.querySelectorAll('.base-button-component, button, .el-button');
      for(var b=0;b<cands.length;b++){
        var t=(cands[b].textContent||'').replace(/\s+/g,'');
        if(t==='登录' && visible(cands[b])){ btn=cands[b]; break; }
      }
      var sv=pickSchoolInput();
      console.log(LOG+'form u='+u.value.length+' p='+p.value.length+' school='+(sv?sv.value:'-')+' btn='+(btn?'1':'0'));
      if(btn) setTimeout(function(){ btn.click(); }, 150);
    }
    function selectSchool(inp, done){
      if(!inp){ console.log(LOG+'no_school_input'); done(false); return; }
      if((inp.value||'').trim()===SCHOOL){ console.log(LOG+'school_ready'); done(true); return; }
      var box=inp.closest('.el-select') || inp.parentElement;
      try{ box.click(); }catch(e){}
      try{ inp.focus(); }catch(e){}
      setVal(inp, SCHOOL);
      var tries=0;
      var timer=setInterval(function(){
        tries++;
        var items=document.querySelectorAll('.el-select-dropdown__item');
        var best=null;
        for(var i=0;i<items.length;i++){
          var it=items[i]; if(!visible(it)) continue;
          var tx=(it.textContent||'').trim();
          if(tx===SCHOOL){ best=it; break; }
          if(!best && tx && (tx.indexOf(SCHOOL)>=0 || SCHOOL.indexOf(tx)>=0)) best=it;
        }
        if(best){
          clearInterval(timer);
          console.log(LOG+'school_opt '+tries+' '+(best.textContent||'').trim());
          best.click();
          setTimeout(function(){ done(true); }, 400);
          return;
        }
        if(tries===8){
          // 下拉可能被关掉/搜索没触发，再补一次输入事件
          try{ inp.focus(); setVal(inp, SCHOOL); }catch(e){}
        }
        if(tries>=18){ clearInterval(timer); console.log(LOG+'school_fail'); done(false); }
      }, 200);
    }
    function runStudent(){
      // SPA 挂在登录页后表单可能还要几百毫秒才渲染出来：轮询等学校下拉框出现
      var tries=0;
      var wait=setInterval(function(){
        tries++;
        var inp=pickSchoolInput();
        if(inp){
          clearInterval(wait);
          selectSchool(inp, function(ok){
            if(ok) submit(); else console.log(LOG+'abort_school');
          });
        } else if(tries>=15){
          clearInterval(wait);
          console.log(LOG+'no_school_input');
        }
      }, 400);
    }
    if(!SCHOOL){ console.log(LOG+'no_school'); return 'no_school'; }
    var stu=findTab('学号登录');
    if(stu && stu.className.indexOf('is-active')<0){
      stu.click();
      console.log(LOG+'tab_stu');
      setTimeout(runStudent, 600);
    } else {
      runStudent();
    }
    return 'scheduled';
  }catch(e){ console.log('ZHS_AUTO err '+e); return 'err'; }
})();
"""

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
private fun injectWhenReady(view: WebView, tries: Int, onReady: () -> Unit = {}) {
    val cur = (view.url ?: "").lowercase()
    if (cur.contains("passport") || cur.contains("login")) return
    if (tries == 0) {
        view.postDelayed({ injectWhenReady(view, 1, onReady) }, 800)
        return
    }
    runCatching {
        view.evaluateJavascript(
            "(function(){return document.querySelectorAll('dl .courseName').length;})()"
        ) { r ->
            val n = r.trim('"').toIntOrNull() ?: 0
            if (n > 0) {
                onReady()
                view.evaluateJavascript(zhsParseJs(), null)
            } else if (tries >= 18) {
                view.evaluateJavascript(zhsParseJs(), null)
            } else {
                view.postDelayed({ injectWhenReady(view, tries + 1, onReady) }, 500)
            }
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
    // 保存的账号密码（Keystore 加密）：登录页自动填充，只尝试一次避免密码错时死循环
    var creds by remember { mutableStateOf(ZhsCreds.load(ctx)) }
    var autoLoginTried by remember { mutableStateOf(false) }
    var showCreds by remember { mutableStateOf(false) }
    // 登录页跳转死循环检测：只统计 login 与 passport 两个域名之间的往返次数，
    // 同一域名的重复加载（SPA 内部重定向）不算，避免把正常的登录跳转误判成死循环
    var loginLoopCount by remember { mutableIntStateOf(0) }
    var lastLoginLoopAt by remember { mutableStateOf(0L) }
    var lastLoginKind by remember { mutableIntStateOf(0) } // 0=非登录页 1=passport 2=login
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
                            Log.i(ZHS_TAG, "page: ${redactZhsUrl(url)}")
                            val u = url.lowercase()
                            if (showWeb) return
                            when {
                                u.contains("passport") || u.contains("login") -> {
                                    // 智慧树登录页自身有跳转死循环 bug：带着已登录的 CAS cookie 时，
                                    // login.zhihuishu.com ↔ passport.zhihuishu.com/login 会无限来回。
                                    // 只统计两个域名之间的往返：同一域名的重复加载（SPA 内部重定向/
                                    // 普通的未登录跳转链）不算，避免误判后反复清登录态。
                                    val now = SystemClock.elapsedRealtime()
                                    val kind = if (u.contains("passport")) 1 else 2
                                    if (now - lastLoginLoopAt > 5000L) loginLoopCount = 0
                                    if (lastLoginKind != kind && (lastLoginKind == 1 || lastLoginKind == 2)) {
                                        loginLoopCount++
                                    }
                                    lastLoginKind = kind
                                    lastLoginLoopAt = now
                                    if (loginLoopCount >= 4) {
                                        Log.i(ZHS_TAG, "login redirect loop detected, reset zhihuishu cookies & storage")
                                        loginLoopCount = 0
                                        lastLoginLoopAt = 0L
                                        lastLoginKind = 0
                                        resetZhsLoginCookies(ctx)
                                        autoLoginTried = false
                                        needLogin = true
                                        loading = false
                                        status = "登录跳转异常，已自动重置智慧树登录状态，请重新登录"
                                        // 除了 cookie，登录页的 sessionStorage 还持久化了上一次登录的
                                        // userStore（含一次性令牌），不一起清掉的话 SPA 挂载后又会把
                                        // 页面甩去 passport 触发同样的循环。
                                        runCatching {
                                            view.stopLoading()
                                            view.evaluateJavascript(
                                                "try{sessionStorage.clear();localStorage.clear();}catch(e){}"
                                            ) {
                                                view.loadUrl(ZHS_PROBE_URL)
                                            }
                                        }.onFailure { view.loadUrl(ZHS_PROBE_URL) }
                                        return
                                    }
                                    needLogin = true
                                    loading = false
                                    status = "请先登录智慧树（可保存账号密码自动填充，凭据仅加密存本机）"
                                    view.postDelayed({ view.evaluateJavascript(zhsLayoutFixJs(), null) }, 1500)
                                    // 有保存的账号密码就自动填好并触发登录（滑块验证交给用户）
                                    val saved = creds
                                    if (saved != null && !autoLoginTried) {
                                        autoLoginTried = true
                                        view.postDelayed({
                                            // 延迟期间页面可能跳去别处了：只对登录/通行证页执行
                                            val cur = (view.url ?: "").lowercase()
                                            if (cur.contains("passport") || cur.contains("login")) {
                                                runCatching {
                                                    view.evaluateJavascript(zhsAutoLoginJs(saved.school, saved.user, saved.pwd)) { r ->
                                                        Log.i(ZHS_TAG, "auto login: $r")
                                                    }
                                                }
                                            }
                                        }, 1800)
                                    }
                                }
                                else -> {
                                    // 这里先不急着认为「已登录」：会话失效时 onlinestuh5 也会先加载出来、
                                    // 返回 401 后才跳登录页。等真正检测到课程卡片渲染出来再切回进度视图，
                                    // 否则进度页和登录页会来回闪。
                                    loginLoopCount = 0
                                    lastLoginLoopAt = 0L
                                    lastLoginKind = 0
                                    view.postDelayed({ view.evaluateJavascript(zhsLayoutFixJs(), null) }, 1200)
                                    injectWhenReady(view, 0) {
                                        needLogin = false
                                        autoLoginTried = false
                                        // 已经进到课程页，说明登录态有效：存一份 cookie 快照
                                        saveZhsCookies(ctx)
                                    }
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
                            status = "请先登录智慧树（可保存账号密码自动填充，凭据仅加密存本机）"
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
                            Spacer(Modifier.height(4.dp))
                            TextButton(
                                onClick = { showCreds = true },
                                contentPadding = PaddingValues(0.dp)
                            ) {
                                Text(
                                    when {
                                        creds == null -> "保存账号密码，下次自动填充"
                                        creds?.school.isNullOrBlank() -> "补全学校信息，启用自动登录"
                                        else -> "自动登录已设置 · 点击修改"
                                    },
                                    style = MaterialTheme.typography.bodySmall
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
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 24.dp, vertical = 28.dp)
                    .fillMaxWidth()
            ) {
                TextButton(onClick = { showCreds = true }) {
                    Text(
                        when {
                            creds == null -> "保存账号密码（下次自动填充）"
                            creds?.school.isNullOrBlank() -> "补全学校信息（启用自动登录）"
                            else -> "修改保存的账号密码"
                        }
                    )
                }
                Button(
                    onClick = {
                        needLogin = false
                        probe()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("登录完成后点这里继续")
                }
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

    if (showCreds) {
        val stored = remember(showCreds) { ZhsCreds.load(ctx) }
        var school by remember(showCreds) { mutableStateOf(stored?.school.orEmpty()) }
        var user by remember(showCreds) { mutableStateOf(stored?.user.orEmpty()) }
        var pwd by remember(showCreds) { mutableStateOf(stored?.pwd.orEmpty()) }

        AlertDialog(
            onDismissRequest = { showCreds = false },
            title = { Text("智慧树自动登录") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "保存学校、学号与密码后，登录智慧树时会留在「学号登录」自动选学校、填好学号和密码并点登录（滑块验证仍需要手动完成）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        "账号密码用系统 Keystore 加密后只存在本机，不上传任何第三方；随时可以在这里清除。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = school,
                        onValueChange = { school = it },
                        label = { Text("学校") },
                        placeholder = { Text("学校全称，例如：浙江大学") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = user,
                        onValueChange = { user = it },
                        label = { Text("学号") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = pwd,
                        onValueChange = { pwd = it },
                        label = { Text("密码") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        "保存后会自动重新打开智慧树登录流程；清掉账号密码请点「清除」。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = school.isNotBlank() && user.isNotBlank() && pwd.isNotBlank(),
                    onClick = {
                        val sc = school.trim()
                        val u = user.trim()
                        ZhsCreds.save(ctx, sc, u, pwd)
                        creds = ZhsLogin(sc, u, pwd)
                        showCreds = false
                        autoLoginTried = false
                        // 正在登录页就重走一次流程，让自动填充立刻生效
                        if (needLogin) probe()
                    }
                ) { Text("保存") }
            },
            dismissButton = {
                Row {
                    if (stored != null) {
                        TextButton(
                            onClick = {
                                ZhsCreds.clear(ctx)
                                creds = null
                                showCreds = false
                            }
                        ) { Text("清除", color = MaterialTheme.colorScheme.error) }
                    }
                    TextButton(onClick = { showCreds = false }) { Text("取消") }
                }
            }
        )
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