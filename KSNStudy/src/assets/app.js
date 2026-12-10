/* KSN 学习通 自动答题引擎 v3.1 — 隐蔽版 + 过期强制提交
 * 注入宿主: WebAppViewerFragment + WebAppCommonViewer (经 KsnInject → file:///android_asset/app.js)
 * 触发 (全部不可见):
 *   A) 自动: 考试/作业答题页 → 自动扫题 + 自动作答 (零交互)
 *   B) 隐藏手势: 长按左上角 48px 内 800ms → 一键作答
 *   C) v3.1 新增: 答题后自动点击提交+确认; 覆盖 Date.now 让过期考试 JS 认为未过期;
 *      页面出现 已提交/已完成/已过期 也不终止, 仍继续 保存/提交 (forceAfterDeadline)
 * 桥: kaKsnBridge.ksnAnswer / ksnDump / ksnCopy (名 独 占, 学 习通 自 身 webview 也 用 androidjsbridge, 不 能 撞 名)
 */
(function(){
  "use strict";
  if (window.__KSN_L) return; window.__KSN_L = 1;

  var host = (location.hostname||"");
  // 域名白名单：只在这些站点上跑，避免脚本被其它页面加载时误动作。
  //
  // 但本地复现/测试页（127.0.0.1 / localhost / 局域网 IP）也要放行 ——
  // 否则「模拟进入考试页」打开的仿真页会被这里直接 return 掉，
  // 表现就是「注入成功、日志一条都没有」，非常难查。
  // 放行条件：本机回环、私有网段，或者 URL 里带考试/作业路径特征。
  var isLocal = /^(127\.|localhost$|::1$|10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)/i.test(host);
  var looksLikeExamUrl = /exam-ans|exam\/test|work\/do|reHomework|doHomeWork/i.test(location.href||"");
  var okDomain = /chaoxing|superstar|course|ocs|welearn|xuexitong/i.test(host)
                 || host===""
                 || isLocal
                 || looksLikeExamUrl;
  if (!okDomain) return;

  var BRIDGE = (typeof window.kaKsnBridge!=="undefined")? window.kaKsnBridge : null;
  var ksnBridgeKind = BRIDGE? (BRIDGE===window.kaKsnBridge?"jsi":"msg") : "none";
  var ksnBridgeEver = (BRIDGE!=null);
  try{ window.__ksnBridgeKind=ksnBridgeKind; }catch(_){}   // 初 始 值 立 刻 暴 露 (供 CDP/设 置 页 监 测)
  // 二 路 桥 兜 底: JSI (kaKsnBridge) 因 addJavascriptInterface 时 序 被 学 习通 webview 忽 略 时,
  // 走 window.webkit.messageHandlers.ksnmsg (native addWebMessageListener, 加 载 后 也 可 用) → 异 步 同 名 方 法.
  // 桥 是 晚 到 的 (学 习通 webview 池 + native 重 试 注 册) → 每 轮 主 循 环 都 重 绑 一 次, 到 了 立 即 接 上.
  var _ksnM=null;
  function _ksnCall(c,a,b){ return new Promise(function(res){
    try{ _ksnM.postMessage(JSON.stringify({c:c,a:a==null?"":a,b:b==null?"":b})).then(function(s){
      var r=""; try{ r=(JSON.parse(s||"{}")).r||""; }catch(_){ r=s||""; } res(r);
    }).catch(function(){ res(""); }); }catch(_){ res(""); }
  }); }
  function ksnBuildShim(){
    if(!(_ksnM&&typeof _ksnM.postMessage==="function")) return null;
    return {
      ksnAnswer:function(a){ return _ksnCall("ans",a); },
      ksnAnswerImage:function(a,b){ return _ksnCall("ansimg",a,b); },
      ksnShot:function(){ return _ksnCall("shot"); },
      ksnLoadConfig:function(){ return _ksnCall("cfg"); },
      ksnSaveConfig:function(a){ return _ksnCall("savecfg",a); },
      ksnBack:function(){ _ksnCall("back"); },
      ksnGetFace:function(){ return _ksnCall("face"); },
      ksnDump:function(a){ _ksnCall("dump",a); },
      ksnNotify:function(t,b){ _ksnCall("notify",t,b); },
      ksnLog:function(j){ _ksnCall("log",j); },   // 二 路 桥 上 的 结 构 化 日 志 指 令 (native 分 发 case "log")
      ksnCopy:function(){}, ksnGetGesture:function(){ return ""; }, ksnSaveGesture:function(){}, ksnSetSignNow:function(){}
    };
  }

  // ================= 结 构 化 日 志 (KsnLog): 事 件 名 严 格 照 3-适 配 方 案.md §3.2 的 表 =================
  // 三 级 降 级: BRIDGE.ksnLog (JSI 同 步) → _ksnCall("log") (二 路 msg 桥) → console.log.
  // 桥 是 晚 到 的 (学 习 通 webview 池 + native 重 试 注 册) → 先 进 有 界 队 列, 桥 接 上 后 一 次 性 补 发.
  // 全 部 包 try: 日 志 坏 掉 绝 不 能 把 答 题 引 擎 带 停.
  var _ksnLogQ=[];
  var _ksnLogDropped=0;
  var _noBridgeLogged=0;   // no_bridge 的边沿标记 (见 bridge.watch 里说明)
  function _ksnUrlParts(u){
    try{
      var s=(""+(u||""));
      // data:/about:/blob:/javascript: 没 有 host+path 的 语 义, 前 面 80 字 符 只 会 是
      // 「data:image/png;base64,iVBOR…」 这 种 噪 音 (不 泄 漏 题 干, 但 污 染 日 志) → 直 接 空.
      if(/^(data|about|blob|javascript|file):/i.test(s)){
        if(/^file:/i.test(s)){
          var mf=s.match(/^file:\/\/([^\/?#]*)([^?#]*)/);
          if(mf) return {host:mf[1], path:mf[2]||""};
        }
        return {host:"", path:""};
      }
      var m=s.match(/^([a-zA-Z][a-zA-Z0-9+.\-]*):\/\/([^\/?#]*)([^?#]*)/);
      if(m) return {host:m[2], path:m[3]||""};
      var q=s.indexOf("?");
      return {host:"", path:(q>=0?s.slice(0,q):s).slice(0,80)};
    }catch(_){ return {host:"", path:""}; }
  }
  // 当 前 页 host+path (query 整 段 丢 弃: enc/cpi/userId/rcode 全 在 query 里)
  function ksnHere(){ try{ return (location.hostname||"")+(location.pathname||""); }catch(_){ return ""; } }
  function _ksnLogDrain(){
    try{
      if(!_ksnLogQ || !_ksnLogQ.length){
        // 队列 空, 但 之 前 有 因 为 桥 不 在 而 被 丢 掉 的 → 补 一 条 log.drop (文 档 §3.2 有 这 个 事 件)
        if(_ksnLogDropped>0 && BRIDGE && typeof BRIDGE.ksnLog==="function"){
          var dn=_ksnLogDropped; _ksnLogDropped=0;
          try{ BRIDGE.ksnLog(JSON.stringify({mod:"log", event:"log.drop", data:{dropped:dn}})); }catch(_){ _ksnLogDropped=dn; }
        }
        return;
      }
      if(!BRIDGE || typeof BRIDGE.ksnLog!=="function") return;
      var a=_ksnLogQ; _ksnLogQ=[];
      for(var i=0;i<a.length;i++){ try{ BRIDGE.ksnLog(a[i]); }catch(_){} }
      // 补 发 完 顺 带 上 报 丢 弃 数 (有 就 报, 没 有 就 不 报)
      if(_ksnLogDropped>0){
        var dn2=_ksnLogDropped; _ksnLogDropped=0;
        try{ BRIDGE.ksnLog(JSON.stringify({mod:"log", event:"log.drop", data:{dropped:dn2}})); }catch(_){ _ksnLogDropped=dn2; }
      }
    }catch(_){}
  }
  function ksnLog(mod, event, data){
    try{
      var o={mod:(""+(mod||"web")).slice(0,32), event:(""+(event||"web.unknown")).slice(0,64)};
      if(data) o.data=data;
      var j=JSON.stringify(o);
      if(BRIDGE && typeof BRIDGE.ksnLog==="function"){ try{ BRIDGE.ksnLog(j); return true; }catch(_){} }
      if(_ksnM && typeof _ksnM.postMessage==="function"){ try{ _ksnCall("log", j); return true; }catch(_){} }
      try{ if(_ksnLogQ.length<40) _ksnLogQ.push(j); else _ksnLogDropped++; }catch(_){}
      try{ if(log) log("[KSN] "+o.event+" "+j); }catch(_){}
      return false;
    }catch(_){ return false; }
  }
  // web.gate: 「为 什 么 这 一 轮 没 答」. 主 循 环 1.5s 一 轮, 不 限 频 会 把 日 志 刷 爆
  // → 同 一 「轮」里 同 一 reason 只 记 一 次.
  //
  // 「轮」的 定 义 = 页 面(host+path) + 题 目 指 纹(answeredKey) + **引 擎 可 用 性 签 名**.
  // 为 什 么 要 第 三 项: 单 靠 前 两 项, 「暂 停 → 放 行 → 再 暂 停」(页 面/题 目 都 没 变)
  // 的 第 二 次 暂 停 会 被 静 默 吞 掉, 而 状 态 转 变 本 身 是 一 次 新 的 故 障, 必 须 记 得 下 来.
  //
  // 但 签 名 只 放 **真 正 决 定 「能 不 能 答 题」 的 位** (ksnOn / __ksnSubmitted / BRIDGE),
  // **不 放 submitAttempted** —— 那 是 「本 轮 内 部 的 交 卷 进 度」, 交 卷 前 后 会 翻 转,
  // 塞 进 轮 次 键 会 让 整 桶 被 反 复 清 空, 本 该 压 住 的 submit_watch / not_valid 就 重 复 记 了.
  var _gateRoundKey="", _gateRoundSeen={};
  function ksnGateSig(){
    try{
      return (ksnOn?"1":"0") + (window.__ksnSubmitted?"1":"0") + (BRIDGE?"1":"0");
    }catch(_){ return "-"; }
  }
  function ksnGate(reason, extra){
    try{
      var r=(""+(reason||""));
      if(!r) return;
      var round=ksnHere()+"#"+(""+answeredKey)+"#"+ksnGateSig();
      if(round!==_gateRoundKey){ _gateRoundKey=round; _gateRoundSeen={}; }
      if(_gateRoundSeen[r]) return;
      _gateRoundSeen[r]=1;
      var d={reason:r};
      if(extra){ for(var k in extra){ if(extra.hasOwnProperty(k) && extra[k]!=null) d[k]=extra[k]; } }
      ksnLog("web","web.gate",d);
    }catch(_){}
  }
  // page.kind: 判 定 出 考 试/作 业/签 到 页 → 同 页 同 一 轮 只 记 一 次
  var _pkNoteKey="";
  function ksnPageKindNote(kind){
    try{
      if(!kind) return;
      var key=kind+"|"+ksnHere()+"|"+(""+answeredKey);
      if(key===_pkNoteKey) return;
      _pkNoteKey=key;
      ksnLog("web","page.kind",{kind:(""+kind).slice(0,16), url_host:(location.hostname||"").slice(0,80), url_path:(location.pathname||"").slice(0,120)});
    }catch(_){}
  }
  // 原 始 dump 总 闸 (含 整 页 HTML / 题 干): 默 认 关, 只 有 用 户 在 设 置 里 显 式 打 开 logRawDump 才 发
  function rawDumpOn(){ try{ return !!(CFG && CFG.logRawDump); }catch(_){ return false; } }
  function ksnLogDebugOn(){ try{ return !!(CFG && CFG.logDebug); }catch(_){ return false; } }

  // safeInterval: setInterval 会 把 回 调 里 的 异 常 静 默 吞 掉 (表 现 就 是 「引 擎 不 动 作, 日 志 一 条 没 有」)
  function safeInterval(fn, ms, tag){
    var name=(""+(tag||"timer")).slice(0,24);
    var t=null;
    function safeRun(){
      try{ fn(); }
      catch(e){
        try{ ksnLog("web","web.timer.err",{tag:name, err:((e&&e.message)?""+e.message:""+e).slice(0,160)}); }catch(_){}
        try{ ksnDiag("timer EXCEPTION "+name+": "+(e&&e.message?e.message:e)); }catch(_){}
      }
    }
    try{ t=setInterval(safeRun, ms); }catch(_){ t=null; }
    return t;
  }

  // ---------- 全 局 异 常 兜 底: 之 前 app.js 零 覆 盖, 出 了 错 只 在 控 制 台 一 闪 而 过 ----------
  try{
    window.onerror=function(msg, src, line, col, err){
      try{
        var p=_ksnUrlParts(src);
        ksnLog("web","web.js.onerror",{msg:(""+(msg||"")).slice(0,160), src_host:p.host.slice(0,80), src_path:p.path.slice(0,80), line:(line||0)});
      }catch(_){}
      return false;
    };
    window.addEventListener("unhandledrejection",function(e){
      try{
        var r=(e&&e.reason)||"";
        var msg=(r&&r.message)?(""+r.message):(""+r);
        ksnLog("web","web.js.reject",{msg:msg.slice(0,160), src_host:"", src_path:"", line:0});
      }catch(_){}
    });
  }catch(_){}

  function ksnRebindBridge(){
    if(BRIDGE && ksnBridgeKind!=="none") return true;
    if(typeof window.kaKsnBridge!=="undefined" && window.kaKsnBridge){ BRIDGE=window.kaKsnBridge; ksnBridgeKind="jsi"; setMsg("KSN 桥 JSI 接上"); }
    else if(window.webkit && window.webkit.messageHandlers && window.webkit.messageHandlers.ksnmsg){
      _ksnM=window.webkit.messageHandlers.ksnmsg;
      var s=ksnBuildShim();
      if(s){ BRIDGE=s; ksnBridgeKind="msg"; setMsg("KSN 桥 ksnmsg 接上 (二路)"); }
    }
    if(!BRIDGE) ksnBridgeKind="none";
    try{ window.__ksnBridgeKind=ksnBridgeKind; }catch(_){}
    return ksnBridgeKind!=="none";
  }
  ksnRebindBridge();
  // 页 面 内 自 救 入 口: native 「重 建 桥」(KsnInject.rebuildBridges) 调 它 → 立 刻 重 检 双 桥
  window.__ksnBridgeRebind=function(){ var ok=ksnRebindBridge(); if(ok) ksnNotify("KSN 桥已重建", "JS 双桥重绑成功: "+ksnBridgeKind); return ok; };
  // 桥 看 门 狗 (实 时 动 态 监 测): 每 2.5s 看 一 眼 — 双 桥 都 没 有 → 重 检 重 绑;
  //   重 连 成 功 → 系 统 通 知 + 当 前 是 题 页 立 刻 补 一 轮 答 题; 只 有 JSI 且 它 消 失 (页 面 刷 新) → 试 二 路 桥 接 管
  safeInterval(function(){
    var jsiGone = (ksnBridgeKind==="jsi" && !(typeof window.kaKsnBridge!=="undefined" && window.kaKsnBridge));
    if(!BRIDGE || jsiGone){
      if(ksnRebindBridge()){
        if(ksnBridgeEver) setMsg("KSN 桥重连 ("+ksnBridgeKind+")");
        else ksnBridgeEver=true;
        if(!jsiGone) ksnNotify("KSN 双桥重连", "监测到桥断开后自动重建: "+ksnBridgeKind);
        if(ksnOn && pageKind()){ doScan(); doAI(); }   // 题 页 上 立 刻 补 答, 不 等 下 一 轮 3s 循 环
      }
    }
    // 桥 一 接 上 就 把 桥 不 在 时 攒 下 的 日 志 补 发 出 去 (有 界, 最 多 40 条)
    _ksnLogDrain();
    // no_bridge 用**独立**的边沿标记, 不 读 _gateRoundSeen:
    // 那 个 桶 会 被 ksnGate 整 体 换 新 对 象, 在 这 里 预 判 会 读 到 已 清 空 的 桶 → 每 轮 重 记 (1.5s 刷屏).
    // 语 义 也 应 该 是 边 沿: 「桥 从 有 到 无」才 记 一 次, 桥 恢 复 后 复 位, 以 便 下 次 掉 线 再 记。
    if(!BRIDGE){
      if(!_noBridgeLogged){ _noBridgeLogged=1; ksnGate("no_bridge"); }
    } else { _noBridgeLogged=0; }
  },1500,"bridge.watch");   // 桥 看 门 狗 1.5s (原 2.5s): 掉 线 后 更 快 重 连
  var log = (typeof console!=="undefined" && console.log)? console.log : null;
  function setMsg(m){ if(log){ try{ log("[KSN] "+m); }catch(_){} } }

  // ---------- 过期绕过: 覆盖 Date.now / new Date ----------
  var dateOverrideApplied = false;
  var ON_EXAM_URL = /exam-ans|exam\/test|exam\/do|work\/do|answerQuestion|onlineexam|reVersionTest|activequiz|workdo|examin|examdo/i;
  function applyDateOverride(){
    if(dateOverrideApplied) return;
    if(!ON_EXAM_URL.test(location.href)) return;
    var deadline = null;
    try{
      if(window.examEndTime) deadline = parseInt(window.examEndTime);
      else if(window.deadline) deadline = parseInt(window.deadline);
      else if(window.endTime) deadline = parseInt(window.endTime);
      else if(window.examConfig && window.examConfig.endTime) deadline = parseInt(window.examConfig.endTime);
      if(!deadline){
        var bodyText = document.body.innerText || "";
        var m = bodyText.match(/(\d{4}-\d{2}-\d{2} \d{2}:\d{2}(?::\d{2})?)/);
        if(m){ var d = new Date(m[1].replace(/-/g,"/")); if(d.getTime()>0 && d.getTime()<4102444800000) deadline = d.getTime(); }
      }
      if(!deadline){
        var urlParams = new URLSearchParams(location.search);
        var ep = urlParams.get("endTime") || urlParams.get("deadline") || urlParams.get("expireTime");
        if(ep) deadline = parseInt(ep);
      }
    }catch(e){}
    if(!deadline || isNaN(deadline)) deadline = Date.now() + 30*24*3600*1000;
    var fakeNow = deadline - 5*60*1000;               // 截止前 5 分钟
    var realNowAtStart = Date.now();
    var origNow = Date.now;
    var OriginalDate = Date;
    var shifted = function(){ return fakeNow + (origNow() - realNowAtStart); };
    Date.now = function(){ return shifted(); };
    window.Date = function(){ if(arguments.length===0) return new OriginalDate(shifted()); return new OriginalDate.apply(null, arguments); };
    window.Date.now = function(){ return shifted(); };
    window.Date.prototype = OriginalDate.prototype;
    window.Date.UTC = OriginalDate.UTC; window.Date.parse = OriginalDate.parse;
    dateOverrideApplied = true;
    setMsg("date-override applied, fakeNow=" + new Date().toISOString().slice(0,19));
  }

  // ---------- 扫题 (含图) ----------
  function pick(sel){ return Array.prototype.slice.call(document.querySelectorAll(sel),0); }

  // ================= 题干清洗 / 题型判定 =================
  // 真机考试页把「标记」按钮、题型表头「单选题（共6题，30.0分）」、元信息
  // 「（5.0分）」都放在**题目容器内部**，直接 innerText 会全混进题干：
  //   "标记\n单选题 （共6题，30.0分）\n3.（5.0分）\n\n在运行所有ROS程序前要运行哪个指令？"
  // 后果：题库按脏题干检索 → 几乎全 miss，偶尔还串到别的课程
  //       （实测本卷 ROS 题命中了「躁动时给哌替啶」这种药理题）。
  //
  // 注意必须**精确匹配**，不能用宽泛包含判断 —— 踩过的坑：
  //   · 用 `'(' not in t[:2]` 排除元信息，把「在()条件下黄曲霉容易生长。」也杀了
  //   · 用 `'共' not in t` 排除表头，把「公共危机具有()的特点。」也杀了
  // 所以下面三条正则只匹配整行就是元信息/表头的情形。
  var STEM_META    = /^[（(]\s*\d+(\.\d+)?\s*分\s*[)）]?$/;              // 整行就是「（5.0分）」
  var STEM_HEADER  = /^(单选题|多选题|判断题|填空题|简答题|综合题|名词解释|论述题)\s*$/;
  // 「单选题 （共6题，30.0分）」这种：题型 + 共 N 题 + 分值，全在同一行
  var STEM_HEADER2 = /^(单选题|多选题|判断题|填空题|简答题|综合题|名词解释|论述题)/;
  var STEM_COUNT   = /[（(]\s*共\s*\d+\s*题/;

  function cleanStem(el){
    if(!el) return "";
    var txt="";
    try{
      var clone=el.cloneNode(true);
      // 1) 干掉已知的框架节点（标记按钮 / 题型表头 / 分值）——按 class 命中
      //
      // 注意 [class*=mark] / [class*=header] 这种**子串**匹配只作为候选，
      // 必须再过一遍「排除表」才删：实测 markdown-body / question-headerless /
      // remark-text / score-box2 这类正常容器会被整块误删，题干直接消失。
      // 所以这里改成精确/前缀白名单，宁可少删也不误删。
      var junk=clone.querySelectorAll(
        '.mark-btn,.mark,.markBtn,.type-label,.score-row,.question-header,'+
        '[class*=mark-btn],[class*=markBtn],[class*=type-label],[class*=score-row]');
      for(var j=0;j<junk.length;j++){
        var jc=(" "+((junk[j].className&&junk[j].className.baseVal!==undefined?junk[j].className.baseVal:junk[j].className)||"")+" ").toLowerCase();
        // 排除表：命中这些就当它是正文容器，不删
        if(/(markdown|remark|remarkable|headerless|score-box|bookmark|marked)/.test(jc)) continue;
        try{ junk[j].remove(); }catch(_){}
      }
      txt=(clone.innerText||clone.textContent||"");
    }catch(_){ txt=(el.innerText||el.textContent||""); }
    // 2) 逐行过滤：空行 / 标记 / 元信息 / 表头
    var lines=txt.split("\n"), out=[];
    for(var i=0;i<lines.length;i++){
      var t=(lines[i]||"").replace(/\s+/g," ").trim();
      if(!t) continue;
      if(t==="标记"||t==="收起"||t==="展开") continue;
      if(STEM_META.test(t)) continue;
      if(STEM_HEADER.test(t)) continue;
      // 表头行：「单选题 （共6题，30.0分）」/「单选题」+ 下一行的「（共6题…）」
      // 只认「题型开头」或「整行就是 共N题」，不做宽泛包含 ——
      // 否则「公共危机具有()的特点。」这类正常题干会被误杀。
      if(STEM_HEADER2.test(t) && (STEM_COUNT.test(t) || t.length<=8)) continue;
      if(STEM_COUNT.test(t) && t.length<=20) continue;
      out.push(t);
    }
    return out.join("\n").trim();
  }

  // 题型判定。
  // 真机考试页的题目容器**没有 data-type**，class 是 singleQuesId 这类纯英文，
  // 旧实现只在 class 上找「单选/多选」→ 永远 unknown。所以这里:
  //   1) 先看传入的 label（可能是 data-type）
  //   2) 再看**容器自身的文本**（题型在子节点的「单选题 …」里）
  //   3) 都拿不到但有 >=2 个选项 → 就是选择题（默认单选）
  function qtype(t, el){
    // ① 手机端考试页实测：题型直接在 HTML 里
    //    input[name="typeName<qid>"][value="多选题"]
    //    这比拿 class/题干前 60 字去猜可靠得多，所以放最前。
    if(el && el.querySelector){
      try{
        // 先读 typeName（中文题型，最可靠）
        var tn=el.querySelector('input[name^="typeName"]');
        if(tn){
          var tv=(tn.value!==undefined && tn.value!==null && tn.value!=="")
                 ? (""+tn.value) : (""+(tn.getAttribute&&tn.getAttribute("value")||""));
          if(tv){
            if(/判断|对错/.test(tv))return"judge";
            if(/多选/.test(tv))return"multi";
            if(/单选/.test(tv))return"single";
            if(/简答|论述|名词|填空|综合/.test(tv))return"essay";
          }
        }
        // 再读题型 code。
        // 注意选择器必须排除 typeName，否则 name="typeName123" 也会命中
        // `[name^="type"]`，code 判断会拿中文当 code 用。
        // 用逐一遍历而不是 CSS `:not([name^="typeName"])`，
        // 因为后者在部分 WebView 上不生效。
        var cand=el.querySelectorAll('input[name^="type"]');
        for(var ti=0;ti<cand.length;ti++){
          var inm=(cand[ti].getAttribute&&cand[ti].getAttribute("name"))||"";
          if(/^typeName/i.test(inm)) continue;      // 跳过中文题型那个
          if(!/^type\d+$/i.test(inm)) continue;     // 只要 type<数字>
          var cv=(cand[ti].getAttribute&&cand[ti].getAttribute("value"))||"";
          if(cv==="1")return"multi";
          if(cv==="2")return"essay";
          if(cv==="0")return"single";
        }
      }catch(_){}
    }
    t=(t||"").replace(/\s+/g,"");
    if(/判断|对错/.test(t))return"judge";
    if(/单选/.test(t))return"single";
    if(/多选/.test(t))return"multi";
    if(/简答|论述|名词|填空|综合/.test(t))return"essay";
    if(el){
      var head="";
      try{ head=((""+(el.innerText||el.textContent||""))).slice(0,120).replace(/\s+/g,""); }catch(_){}
      if(/判断|对错/.test(head))return"judge";
      if(/多选/.test(head))return"multi";
      if(/单选/.test(head))return"single";
      if(/简答|论述|名词|填空|综合/.test(head))return"essay";
      // 兜底：有 >=2 个选项就是选择题，绝不再返回 unknown。
      // 这一步必须排在「有输入框」之前 —— 有些题型容器里既有选项又有输入框，
      // 先判输入框会把选择题误判成 essay。
      try{ if(qOptionEls(el).length>=2) return "single"; }catch(_){}
      try{
        if(el.querySelector&&el.querySelectorAll&&
           el.querySelectorAll('input[type=text],textarea,[contenteditable="true"],.edui-textarea').length) return "essay";
      }catch(_){}
    }
    return"unknown";
  }

  // ================= 题目 / 选项 识别 =================
  // 优先级：**手机端实测 class** 最高，其余作兼容兜底。
  //
  // 真机考试页实测（work/REAL_DOM.md §0，来自 ksnDumpRealDom 的 HTML 源码级 dump）：
  //   题目容器   .answerMain.questionWrap.singleQuesId   （另有 .ans-cc-exam）
  //   选项容器   .answerList （多选额外带 .mulChoice），容器上有 name="A"
  //   选项字母   .No 里是**裸字母 'A'，无点号**
  //   选项正文   .answerInfo （内部常是 cc > p）
  //   题型       input[name^="typeName"] 的 value 直接就是「多选题」「填空题」
  //   标记       .asFlagBtn > span.lb
  //
  // 三条关键事实（决定点击成败）：
  //   1) 字母与正文是两个节点（.No 与 .answerInfo 是兄弟）
  //   2) 字母是裸字母，只认「必须带标点」的正则一个都匹配不到
  //   3) 真实考试页**没有** orichoice 属性，也没有 .choose/.check/.answerBg
  //
  // 所以下面把实测选择器放最前，旧的网页版/作业页选择器退为兼容。
  var QBOX_SEL = [
    ".answerMain.questionWrap", ".answerMain", ".singleQuesId", ".ans-cc-exam",
    ".questionLi", ".TiMu", ".wid750", ".question-item", ".exam-question",
    ".Cy_TItle", ".mark_item", "li.question",
    "[class*=singleQuesId]", "[class*=QuesItem]"
  ].join(",");

  // ---------- 按结构识别选项（不依赖任何私有 class）----------
  // 真机考试页 uiautomator dump 实测（work/exam_capture/）：
  //
  //   多选题 第10题：
  //     TextView "A"          bounds=[98,1032][140,1099]
  //     TextView "src文件夹"   bounds=[185,1022][1116,1109]   ← 同一行，y 区间重叠
  //
  // 结论：**每个选项 = 一个容器 + 两个文本节点，第一个恰好是单字母 A-H**。
  // 这条在没有 class 信息时也能工作，作为最后一档兜底。
  function qOptionElsByStructure(box){
    var out=[];
    if(!box || !box.querySelectorAll) return out;
    var all=box.querySelectorAll("*");
    for(var i=0;i<all.length;i++){
      var el=all[i];
      // 只看叶子：自身不再包元素
      if(el.children && el.children.length) continue;
      var t=(""+(el.textContent||"")).trim();
      // 裸字母，或带一个标点（真机 dump 里没有点号）
      if(!/^[A-H][.．、:：)）]?$/.test(t)) continue;
      // 选项容器 = 往上找到「文本比这个字母更长」的那层（即已含正文），
      // 找不到就退回父节点。限制层数，防止一路走到 body。
      var con=el.parentNode, hop=0;
      while(con && con!==box && hop<4){
        var ct=(""+(con.textContent||"")).trim();
        if(ct.length>t.length) break;
        con=con.parentNode; hop++;
      }
      if(!con || con===box) con=el.parentNode||el;
      if(out.indexOf(con)<0) out.push(con);
    }
    return out;
  }

  // 选项：手机端实测 .answerList 优先，其余作兼容
  function qOptionEls(box){
    var out=[];
    // ① 手机端考试页实测：.answerList（单选/多选共用；多选额外带 .mulChoice）
    //    **必须包含 .singleChoice / .mulChoice**：真机日志实测有页面
    //    只有 singleChoice 而**没有** answerList（diagnostic-20261210-143237）：
    //      fill: spans=4 letters=[A.singleChoice,B.singleChoice,C.singleChoice,D.singleChoice]
    //    这类页面原来落到 ④ 结构反推，返回的是容器**内部**的小 span，
    //    而选中标记 `on` 挂在**容器本身**上 → 点 span 无效、_isChecked 也读不到。
    //    容器才是可点、可判定的那个元素。
    var al=box.querySelectorAll(".answerList,.singleChoice,.mulChoice,.multiChoice");
    if(al && al.length){ return Array.prototype.slice.call(al); }
    // ② 旧版网页结构
    var a=box.querySelectorAll("span[orichoice]");
    if(a && a.length){ return Array.prototype.slice.call(a); }
    // ③ 作业页实测的选项容器
    var bg=box.querySelectorAll(".answerBg");
    if(bg && bg.length){ return Array.prototype.slice.call(bg); }
    var b=box.querySelectorAll(".Answer span.choose, .Answer .choose, span.check, .workTextWrap span.choose");
    if(b && b.length){ return Array.prototype.slice.call(b); }
    var b2=box.querySelectorAll("span.choose");
    if(b2 && b2.length){ return Array.prototype.slice.call(b2); }
    // ④ 最后才按结构反推（无 class 信息时）
    var st=qOptionElsByStructure(box);
    if(st.length>=2) return st;
    var c=box.querySelectorAll("label input[type=radio],label input[type=checkbox]");
    if(c && c.length){ return Array.prototype.slice.call(c); }
    return out;
  }
  // 取选项的字母：手机端实测 .No 优先，其余作兼容
  function qOptionLetter(el){
    // ① 手机端考试页实测：字母在 .No 里，是**裸字母 'A'（无点）**
    try{
      var no=el.querySelector && el.querySelector(".No");
      if(no){
        var nt=(""+(no.textContent||"")).trim();
        var nm=nt.match(/^([A-Ha-h])$/) || nt.match(/^([A-Ha-h])/);
        if(nm) return nm[1].toUpperCase();
      }
    }catch(_){}
    // ② 实测：选项容器自身带 name="A"
    var nm2=el.getAttribute && el.getAttribute("name");
    if(nm2 && /^[A-Ha-h]$/.test((""+nm2).trim())) return (""+nm2).trim().toUpperCase();
    // ③ 旧版：orichoice 属性
    var l=el.getAttribute && el.getAttribute("orichoice");
    if(l) return (""+l).toUpperCase();
    // ④ 作业页：字母在 .answer_p 文本前缀里（"A. xxx"）
    var src=el;
    try{ var ap=el.querySelector && el.querySelector(".answer_p"); if(ap) src=ap; }catch(_){}
    var t=(""+(src.textContent||"")).replace(/\s+/g,"");
    var m=t.match(/^([A-Ha-h])(?![A-Za-z])/) || t.match(/^([A-Ha-h])[、.．:：)）]/);
    if(m) return m[1].toUpperCase();
    // ⑤ 兄弟节点 <b>A</b> / <i>A</i>
    var b=el.querySelector("b,i,em,strong");
    if(b){ var m2=(""+(b.textContent||"")).replace(/\s+/g,"").match(/^([A-Ha-h])/); if(m2) return m2[1].toUpperCase(); }
    // ⑥ 最后按结构：字母是独立叶子节点（无 class 信息时）
    //    放在最后是因为它最宽，先跑会误伤 .No / .answer_p 这类明确结构。
    try{
      var leafs=el.querySelectorAll("*");
      for(var i=0;i<leafs.length;i++){
        if(leafs[i].children && leafs[i].children.length) continue;
        var lt=(""+(leafs[i].textContent||"")).trim();
        if(/^[A-H][.．、:：)）]?$/.test(lt)) return lt.charAt(0).toUpperCase();
      }
    }catch(_){}
    return "";
  }
  // 取选项正文（去掉字母前缀），给「按文字匹配」用
  function qOptionText(el){
    // ① 手机端考试页实测：正文在 .answerInfo（内部常是 cc > p 富文本）
    try{
      var ai=el.querySelector && el.querySelector(".answerInfo");
      if(ai) return (""+(ai.textContent||"")).replace(/\s+/g," ").trim();
    }catch(_){}
    var src=el;
    try{ var ap=el.querySelector && el.querySelector(".answer_p"); if(ap) src=ap; }catch(_){}
    var t=(""+(src.textContent||"")).replace(/\s+/g," ").trim();
    // 作业页前缀是「A.」「A、」「A)」这类
    t=t.replace(/^[A-Ha-h]\s*[.．、:：)）\]]?\s*/,"").trim();
    // 真机考试页：字母是独立节点，容器文本形如 "A src文件夹"
    return t.replace(/^[A-H]\s+/,"").trim();
  }
  function imgDataURLs(el){
    var imgs = el? el.querySelectorAll("img") : [];
    var out=[];
    for(var i=0;i<imgs.length && out.length<4;i++){
      var im=imgs[i], src=im.currentSrc||im.src||"";
      if(!src) continue;
      if(/^data:image\//i.test(src)){ out.push(src); continue; }
      try{
        var c=document.createElement("canvas"); c.width=im.naturalWidth||im.width||512; c.height=im.naturalHeight||im.height||512;
        var ctx=c.getContext("2d"); ctx.drawImage(im,0,0);
        var d=c.toDataURL("image/jpeg",0.8);
        out.push(d);
      }catch(e){ out.push(src); }
    }
    return out;
  }
  // ---------- 页面结构诊断（只在选择器没命中时跑一次，结果进 logcat 的 "scandom"）----------
  // 学习通各版本的题目容器 class 都不一样，命中不了就只剩「整页当一道 page 题」这条兜底，
  // 表现就是「什么都不做」。这里把真实结构打出来，方便把选择器补对。
  var _scanDumped = {};
  function ksnDumpDom(tag){
    try{
      // 含整页结构/文本 → 必须受 logRawDump 控制 (默认关), 否则等于每条都往 native 起一次线程
      if(!rawDumpOn()) return;
      if(_scanDumped[tag]) return; _scanDumped[tag]=1;
      var lines=[];
      lines.push("URL="+location.href.slice(0,120));
      lines.push("orichoice=" + document.querySelectorAll("span[orichoice]").length);
      // 1) 带 orichoice 的 span 的祖先链（最有价值：直接给出题目容器）
      var sp=document.querySelector("span[orichoice]");
      if(sp){
        var chain=[], cur=sp, hop=0;
        while(cur && cur!==document.body && hop<10){
          chain.push((cur.tagName||"?") + (cur.id?("#"+cur.id):"") + (cur.className?("."+(""+cur.className).replace(/\s+/g,".")):""));
          cur=cur.parentNode; hop++;
        }
        lines.push("orichoice-ancestors: " + chain.join(" < "));
      }
      // 2) 各候选选择器命中数
      var sels=[".question-item",".exam-question",".question","li.question",
                "[class*=question]","[class*=Question]","[class*=timu]","[class*=TiMu]",
                "[class*=subject]","[class*=Subject]","[class*=que]","[class*=Que]",
                ".mark_item",".mark-item",".TiMu",".Cy_TItle",".Zy_TItle"];
      var stat=[];
      for(var i=0;i<sels.length;i++){
        var n=document.querySelectorAll(sels[i]).length;
        if(n) stat.push(sels[i]+"="+n);
      }
      lines.push("selectors: " + (stat.join(" ")||"(全不命中)"));
      // 3) body 直接子层的 class 概览（看容器命名风格）
      var tops=[];
      var kids=document.body.children;
      for(var k=0;k<kids.length && k<12;k++){
        var e=kids[k];
        tops.push((e.tagName||"?")+(e.id?("#"+e.id):"")+(e.className?("."+(""+e.className).replace(/\s+/g,".")):""));
      }
      lines.push("body-children: " + tops.join(" | "));
      lines.push("text-head: " + (document.body.innerText||"").replace(/\s+/g," ").slice(0,200));
      try{ dumpToBackend("scandom", {tag:tag, detail:lines.join("\n")}); }catch(_){}
    }catch(_){}
  }

  // ================= 真实 DOM 导出（把「推断」换成「实测」）=================
  // 目的：手机 App 的考试页是 WebView 渲染的 H5，和电脑网页版**不一定同构**。
  // 之前拿电脑版脚本的选择器当依据是错的，所以这里直接把手机 WebView 里
  // 真实存在的 DOM 结构导出到 logcat，一次看清到底有哪些 class。
  //
  // 只在考试/作业页触发，且每个 URL 只导一次（避免刷屏）。
  var _domExported = {};
  function ksnDumpRealDom(why){
    try{
      // 含 sampleHtml (整块 outerHTML = 题干+选项) → 必须受 logRawDump 控制 (默认关)
      if(!rawDumpOn()) return;
      var key=location.href.slice(0,120)+"|"+why;
      if(_domExported[key]) return; _domExported[key]=1;

      // 1) 找「题目容器」的真实候选：把页面上重复出现的 class 统计出来。
      //    题目容器一定是「一个 class 出现 N 次（N=题数）」或「含选项的最大块」。
      var clsCount={};
      var all=document.body.querySelectorAll("*");
      for(var i=0;i<all.length && i<4000;i++){
        var cn=all[i].className;
        if(!cn || typeof cn!=="string") continue;
        var parts=cn.split(/\s+/);
        for(var j=0;j<parts.length;j++){ if(parts[j]) clsCount[parts[j]]=(clsCount[parts[j]]||0)+1; }
      }
      var repeat=[];
      for(var k in clsCount){ if(clsCount[k]>=2 && clsCount[k]<=40) repeat.push([k,clsCount[k]]); }
      repeat.sort(function(a,b){ return b[1]-a[1]; });

      // 2) 定位「含最多可点击/含文字块」的容器，作为题干样本
      var probables=["[class*=Ques]","[class*=ques]","[class*=question]","[class*=Question]",
                     "[class*=TiMu]","[class*=timu]","[class*=Answer]","[class*=answer]",
                     ".mark_item",".mark-item"];
      var sel=[];
      for(var s=0;s<probables.length;s++){
        var n=document.body.querySelectorAll(probables[s]).length;
        if(n) sel.push(probables[s]+"="+n);
      }

      // 3) 取样本：第一个「像题目」的块，整段 outerHTML（截断到 3000 字）
      var sample=null, sampleSel="";
      var trySels=[".questionLi",".TiMu",".singleQuesId",".wid750","[class*=Ques]","[class*=question]","[class*=TiMu]"];
      for(var t=0;t<trySels.length;t++){
        var e=document.body.querySelector(trySels[t]);
        if(e && (e.textContent||"").length>30){ sample=e; sampleSel=trySels[t]; break; }
      }

      // 4) 选项候选：页面上带字母开头文本的最小重复元素
      var optLike=[];
      var spans=document.body.querySelectorAll("span,div,li,label");
      for(var q=0;q<spans.length && optLike.length<8;q++){
        var tx=(spans[q].textContent||"").replace(/\s+/g," ").trim();
        if(/^[A-H]\s*[.．、:：)）]/.test(tx) && tx.length<120){
          optLike.push((spans[q].tagName||"?")+(spans[q].className?("."+(""+spans[q].className).replace(/\s+/g,".")):"")
                       +" attr="+(spans[q].getAttribute&&spans[q].getAttribute("orichoice")?"orichoice":"-")
                       +" :: "+tx.slice(0,50));
        }
      }

      var out={
        why: why,
        url: location.href.slice(0,200),
        repeatClasses: repeat.slice(0,30),
        probables: sel,
        sampleSel: sampleSel,
        sampleHtml: sample? (""+(sample.outerHTML||"")).slice(0,3000) : "(无)",
        optionSamples: optLike,
        bodyClasses: (""+(document.body.className||"")).slice(0,200)
      };
      // 分块打印，避免单行过长被 logcat 截断
      dumpToBackend("realdom", {part:"summary", detail:
        "why="+why+"\nrepeatClasses="+JSON.stringify(out.repeatClasses)+
        "\nprobables="+out.probables.join(" ")+"\nsampleSel="+sampleSel+
        "\noptionSamples="+out.optionSamples.join("\n  ")});
      dumpToBackend("realdom", {part:"sample", detail: out.sampleHtml});
    }catch(e){ try{ dumpToBackend("realdom",{part:"error",detail:""+e}); }catch(_){}}
  }

  // 按**结构**扫题：完全不知道 class 名时的兜底，考试页真正依靠的就是这条。
  //
  // 真机考试页 dump（work/exam_capture/dump_183849.xml）实测结构：
  //   标记 / 多选题 （共4题，20.0分） / 10. / （5.0分） / 题干
  //   A  src文件夹 / B  build文件夹 / C  CMakeLists.txt / …
  //   上一题 / 下一题
  //
  // 注意考试页是**单题一屏**的，所以通常只会有 1 个题目区。
  // 这里不硬找容器 class，而是：
  //   1) 找到所有「字母叶子节点」(A-H)
  //   2) 用它们的**最近公共祖先**当题目容器
  //   3) 用 cleanStem 清题干、qOptionElsByStructure 取选项
  function scanByStructure(){
    var out=[];
    try{
      var leaves=[];
      var all=document.body.querySelectorAll("*");
      for(var i=0;i<all.length && i<6000;i++){
        var el=all[i];
        if(el.children && el.children.length) continue;
        var t=(""+(el.textContent||"")).trim();
        if(/^[A-H][.．、:：)）]?$/.test(t)) leaves.push(el);
      }
      if(leaves.length<2) return out;

      // 最近公共祖先（限制向上层数，避免一路走到 body）
      var anc=function(n){ var a=[],h=0; while(n && h<25){ a.push(n); n=n.parentNode; h++; } return a; };
      var chain=anc(leaves[0]);
      var lca=null;
      for(var c=0;c<chain.length;c++){
        var ok=true;
        for(var l=1;l<leaves.length;l++){ if(!chain[c].contains || !chain[c].contains(leaves[l])){ ok=false; break; } }
        if(ok){ lca=chain[c]; break; }
      }
      if(!lca || lca===document.body) return out;

      var stems=cleanStem(lca);
      var opts=qOptionElsByStructure(lca);
      if(!stems && opts.length<2) return out;
      var ty=qtype("", lca);
      out.push({idx:0, type:ty==="unknown"?"single":ty,
                stem:stems.slice(0,3000), images:imgDataURLs(lca)});
    }catch(_){}
    return out;
  }

  function scan(){
    var items = pick(QBOX_SEL);
    var out=[];
    // 第一次扫题就把真实 DOM 结构导出来一份 —— 这是把「选择器靠猜」
    // 换成「按手机端实际结构写」的唯一可靠来源。
    try{ ksnDumpRealDom(items.length? "scan-hit-"+items.length : "scan-miss"); }catch(_){}

    // 选择器全不命中时，按结构找题目容器（考试页靠这条）。
    // 真机考试页实测（work/exam_capture/）：题目区在一个大 View 里，
    // 由「标记 / 单选题 （共N题，M分） / 题号. / 题干 / A / 正文 / B …」组成。
    // 我们不知道它的 class，但能靠「含 ≥2 个字母叶子节点 + 有题干文本」反推。
    if(items.length===0){
      var byStruct=scanByStructure();
      if(byStruct.length) return byStruct;
    }

    if(items.length===0){
      // 选择器没命中：先试试「有 orichoice 就按选项反推题目容器」
      try{ ksnDumpDom("scan-miss"); }catch(_){}
      var spanAll=document.querySelectorAll("span[orichoice]");
      if(spanAll.length){
        // 反推：从第一个 orichoice 往上找到同时包含题干和全部选项的那个祖先
        var box=spanAll[0], hop2=0, best=null;
        while(box && box!==document.body && hop2<10){
          if(box.querySelectorAll("span[orichoice]").length>=2){ best=box; break; }
          box=box.parentNode; hop2++;
        }
        if(best){
          out.push({idx:0, type:qtype((""+(best.className||""))+" "+((best.textContent||"").slice(0,40)), best),
                    stem:cleanStem(best).slice(0,3000), images:imgDataURLs(best)});
          if(out[0].type==="unknown") out[0].type="single";
          return out;
        }
      }
      // 兜底：整页当一题。
      //
      // 这条以前是无条件执行的，结果在「考试说明/考试列表」这种非答题页上
      // 也会把整页文字（实测 2623 字）当成一道题发给模型：
      //   · 白烧一次 API 调用
      //   · 页面上有表格/代码时，模型会把表格里的示例 SQL 当答案返回
      //     （实测返回了一段 select ... inner join ... ）
      // 现在只在「页面上真的找不到任何题目特征」且**文本量不像整页说明**时才兜底，
      // 并且明确标成 page（模型约定对 page 返回空串）。
      var bodyTxt=cleanStem(document.body)||"";
      var looksLikeIntro=/我已阅读并同意|考试说明|答题时长|考试名称|共包含\s*\d+\s*道题/.test(bodyTxt);
      if(looksLikeIntro || bodyTxt.length>1200){
        // 非答题页 → 不产生"题目"，避免污染答案与浪费调用
        return out;
      }
      out.push({idx:0, type:"page", stem:bodyTxt.slice(0,4000), images:[]});
      return out;
    }
    for(var i=0;i<items.length;i++){
      var el=items[i];
      // 题型优先取 data-type；没有就看容器文本（真机 class 是 singleQuesId，读不出题型）
      var label=(el.getAttribute("data-type")||"").trim();
      out.push({idx:i, type:qtype(label, el), stem:cleanStem(el).slice(0,3000), images:imgDataURLs(el)});
    }
    return out;
  }
  // ================= 答案浮层（人工兜底）=================
  // 目的：引擎答不准时，人不用翻 logcat 就能看到「引擎到底给了什么答案」，
  // 直接照着在卷面上点。
  //
  // 设计要求（用户明确提过）：
  //   · 不要背景色、不要边框、不要阴影 —— 太招摇，容易被旁人/监考看到
  //   · 字号要小
  //   · 和「双击标题暂停/继续」联动：暂停时隐藏，继续时显示
  //
  // 做法：只在**每条答案文字**上加一圈很淡的描边(shadow)，不画盒子。
  // 这样字浮在页面上但不像个控件。
  var _ovBox=null, _ovList=null, _ovRows={};
  var _ovVisible=false;
  /** 答案浮层开关（CFG.answerOverlay，默认 false）。
   *  默认关的理由：浮层是卷面上可见的痕迹，不必默认暴露；
   *  需要「自己照着答案点」时在设置里打开即可。 */
  function overlayOn(){
    try{ return !!(CFG && CFG.answerOverlay===true); }catch(_){ return false; }
  }

  var _OV_STYLE =
    "position:fixed;right:6px;bottom:70px;z-index:2147483000;"+
    "max-width:56vw;max-height:40vh;overflow:hidden;"+
    "background:transparent;border:none;box-shadow:none;padding:0;"+
    "font:11px/1.4 -apple-system,sans-serif;pointer-events:none;"+
    "text-align:right;";

  // 单行样式：无底色，靠 text-shadow 让字在浅色/深色卷面上都看得清。
  // 颜色按需求调成 #eee7e7（很浅的暖灰）：这层是给自己瞄一眼的，
  // 不该在卷面/监考截图上显眼。配合下面的白色 text-shadow，
  // 它只在深色区域微微透出，浅色卷面上几乎融进去。
  var _OV_ROW =
    "padding:1px 2px;color:#eee7e7;opacity:.92;"+
    "text-shadow:0 0 2px #fff,0 0 2px #fff,0 0 3px #fff,0 0 3px #fff;"+
    "word-break:break-all;";

  function _ovEnsure(){
    if(_ovBox && _ovBox.parentNode) return _ovBox;
    try{
      if(!document.body) return null;
      var box=document.createElement("div");
      box.id="ksnAnswerOverlay";
      box.setAttribute("style",_OV_STYLE);

      var list=document.createElement("div");
      list.setAttribute("style","display:none;");

      box.appendChild(list);
      document.body.appendChild(box);
      _ovBox=box; _ovList=list;
      return box;
    }catch(_){ return null; }
  }

  /** 按当前开关状态决定浮层显示/隐藏。暂停 → 隐藏，继续 → 显示。 */
  function _ovSync(){
    try{
      if(!_ovBox) return;
      var show = (_ovVisible && ksnOn);
      _ovList.style.display = show ? "block" : "none";
    }catch(_){}
  }

  /** 用一批答案刷新浮层。answers 是 [{qid,value}]；note 是结果说明；
   *  raw 是引擎原始返回 —— 解析不出 JSON 时，把原文摆出来才是真兜底。
   *
   *  浮层受设置项「答案浮层」控制（CFG.answerOverlay，默认 **关**）。
   *  理由：它是卷面上的可见痕迹，多数人不需要；需要对照答案时才开。
   *  关着的时候直接 return，连 DOM 都不建 —— 少一个元素就少一处可被发现的东西。 */
  function ksnShowAnswers(answers, note, raw){
    try{
      if(!overlayOn()) return;
      if(!document.body) return;
      var box=_ovEnsure();
      if(!box) return;
      try{
        var f=(answers&&answers[0])?((""+ (answers[0].value==null?"":answers[0].value)).slice(0,40)):"(null)";
        ksnDiag("overlay: n="+(answers?answers.length:0)+" first="+f+" note="+(""+(note||"")).slice(0,20));
      }catch(_){}
      var list=_ovList;
      while(list.firstChild) list.removeChild(list.firstChild);
      _ovRows={};

      // 只显示「有答案」的条目，且把 qid 缩成 q0→0 这种极短前缀，
      // 避免整块太显眼。空答案单独用一句极短提示。
      var any=false;
      if(answers && answers.length){
        for(var i=0;i<answers.length;i++){
          var a=answers[i]||{};
          var v=(a.value==null?"":""+a.value).trim();
          if(!v) continue;
          // 太长的答案（>40 字）截断，浮层不该占半屏
          if(v.length>40) v=v.slice(0,40)+"…";
          var qid=(a.qid!=null?(""+a.qid):("q"+i)).replace(/^q/,"");
          var row=document.createElement("div");
          row.setAttribute("style",_OV_ROW);
          row.textContent=qid+"  "+v;
          list.appendChild(row);
          _ovRows[qid]=row;
          any=true;
        }
      }
      if(!any){
        // 解析不出 JSON 时，把**引擎原始返回**摆出来 —— 这才是兜底的意义：
        // 模型偶尔不按格式回 JSON（实测回过解释性长文），
        // 这时"无答案"等于什么都没告诉人；原文至少能让人自己判断选哪个。
        var rt=(""+(raw==null?"":raw)).trim();
        if(rt){
          rt=rt.replace(/```[a-z]*/gi,"").replace(/\s+/g," ").trim();
          if(rt.length>160) rt=rt.slice(0,160)+"…";
          var r2=document.createElement("div");
          r2.setAttribute("style",_OV_ROW+"color:#c46a00;");
          r2.textContent=rt;
          list.appendChild(r2);
        }else{
          var d=document.createElement("div");
          d.setAttribute("style",_OV_ROW+"color:#c46a00;");
          d.textContent="无答案";
          list.appendChild(d);
        }
      }
      // 「已回填 N/M 题」这类结果说明**不再上浮层**：浮层只留最终答案本身，
      // 多一行字就多一处显眼的痕迹，而这个计数对自己的价值也接近于零
      // （填没填上，看一眼选项有没有变蓝就知道了）。note 仍会进日志
      // （调用方传下来的 msg 已经通过 setMsg/ksnLog 落盘），排障不受影响。
      _ovVisible=true;
      _ovSync();          // 暂停中就保持隐藏
    }catch(_){}
  }

  /** 从原始响应里抠出 answers 数组（模型返回/题库返回都走这里）。 */
  function _ovExtract(res){
    try{
      var a=(typeof tryParseAnswers==="function")? tryParseAnswers(""+res) : null;
      if(a && a.length) return a;
    }catch(_){}
    return null;
  }

  window.__ksnShowAnswers=ksnShowAnswers;
  window.__ksnHideAnswers=function(){ _ovVisible=false; _ovSync(); };

  // 发给**题库**的文本：只有干净题干，绝不能带任何提示语。
  // （踩过：把「→ 返回多个字母, 如 ACD」贴进题干后，题库拿它去检索，
  //   结果把「操作系统（Operating System）」这种无关答案当命中返回了。）
  function batchTextForSearch(questions){
    var s=[];
    for(var i=0;i<questions.length;i++){
      var q=questions[i];
      s.push("["+q.idx+"] ("+q.type+") "+q.stem);
    }
    return s.join("\n\n");
  }
  // 发给**模型**的文本：同样是干净题干。
  // 格式要求（单选回字母、多选回多字母…）放在 systemPrompt 里，
  // 不能贴进题干 —— 题干是题库检索的输入，掺提示语会污染检索结果。
  function batchText(questions){
    var s=[];
    for(var i=0;i<questions.length;i++){
      var q=questions[i];
      s.push("["+q.idx+"] ("+q.type+") "+
             (q.images&&q.images.length? "含图"+q.images.length+" ":"")+q.stem);
    }
    return s.join("\n\n");
  }

  // ---------- 隐蔽: 无可见 UI ----------
  var lastQuestions=[];
  // 原始 dump (含题干/选项/整页文本) → 默认**不发**, 只有用户显式打开 logRawDump 才发.
  // 省的不只是流量: native 侧 ksnDump 每条都起一次线程 + 落盘.
  function dumpToBackend(kind, payload){
    var ok=false;
    if(!rawDumpOn()) return ok;
    if(BRIDGE && typeof BRIDGE.ksnDump==="function"){
      try{ BRIDGE.ksnDump(JSON.stringify({kind:kind, url:ksnHere(), time:new Date().toISOString(), data:payload})); ok=true; }catch(e){}
    }
    return ok;
  }

  var DEFAULTCFG={endpoint:"",apiKey:"",model:"",temperature:0,
    systemPrompt:"你是超级助教。用户发给你一批编号题目(可能带图)。直接给答案, 不要复述题目。只输出JSON {\"answers\":[{\"qid\":\"q0\",\"value\":\"...\"}]}。"+
      "格式规则(必须严格遵守): 题目行里的 (single) = 单选题, value 只填**一个选项字母**(如 \"B\"), 绝不要填选项文字; "+
      "(multi) = 多选题, value 只填**若干个选项字母**(如 \"ACD\"), 绝不要填文字; "+
      "(judge) = 判断题, value 只填「对」或「错」两个字; "+
      "(essay) = 填空/简答, value 填要写进空里的内容; "+
      "(page) = 整页说明不是题目, value 留空字符串。有图的题请看图作答。"};
  function mergeCfg(){ var o={}; for(var i=0;i<arguments.length;i++){ var s=arguments[i]; if(!s)continue; for(var k in s){ if(s.hasOwnProperty(k)) o[k]=s[k]; } } return o; }
  // 用户配置 (KSN 面板 保存的 ksn_user.json): 最高优先. 面板填的 API/Key/模型/视觉模型/参数 立即生效
  function loadUserCfg(cb){
    // 最 可 靠: boot 注 入 时 原 生 直 接 塞 进 页 面 的 配 置 (不 依 赖 桥 / 不 依 赖 file:// 跨 域)
    try{ if(window.__KSN_CFG_B64){ var b0=window.__KSN_CFG_B64.replace(/=+$/,''); var r0=decodeURIComponent(escape(atob(b0)));
      if(r0 && r0.length>2){ cb(JSON.parse(r0)); return; } } }catch(_){}
    if(BRIDGE && typeof BRIDGE.ksnLoadConfig==="function"){
      try{ var raw=BRIDGE.ksnLoadConfig();
        if(raw && typeof raw.then==="function"){ raw.then(function(v){ if(v&&v.length>2){ try{ cb(JSON.parse(v)); }catch(_){} } else { cb(null); } }); }
        else if(raw && raw.length>2){ cb(JSON.parse(raw)); return; }
      }catch(e){}
    }
    cb(null);
  }
  var CFG=null;
  function loadCfg(cb){
    loadUserCfg(function(user){
      fetch("file:///android_asset/ksn-ai.json").then(function(r){return r.json();}).then(function(c){
        CFG=mergeCfg(DEFAULTCFG, c, user); cb(CFG);
      },function(){ CFG=mergeCfg(DEFAULTCFG, null, user); cb(CFG); });
    });
  }
  // 面板开关: 自动答题 按 考试/作业/随堂 分科; 自动交; 切屏脱敏
  function autoGate(type){ if(!CFG || !CFG.auto) return true; return !!CFG.auto[type]; }
  // 自动翻页开关。**默认关**：
  //   · 一屏多题的卷子上翻页会跳过还没答的题
  //   · 翻页后页面重排，正在排队的原生点击会落到新页面的选项上，
  //     把下一题也点乱（实测「多选题乱选」就是翻页 + 坐标失效叠加）
  // 只有用户在设置里显式打开才翻。
  function autoNextOn(){ try{ return !!(CFG && CFG.auto && CFG.auto.next); }catch(_){ return false; } }
  function focusPinOn(){
    // 默认 **关**（与设置项一致：切屏脱敏默认关闭）。
    // 原来写的是 `!CFG || CFG.focusPin!==false` —— CFG 还没加载时会返回 true，
    // 等于配置没读到时反而默认开启，与设置页显示的「关」不一致。
    // 现在只有显式 ===true 才算开。
    try{ return !!(CFG && CFG.focusPin===true); }catch(_){ return false; }
  }
  // ---------- 总开关: 原生侧「双击标题」触发 __KSN_SET(true/false) → 继续/暂停 全部自动答题 ----------
  // ksnOn=false 时 doScan/doAI/homePagerTick/ksnSubmit 全部早退，不会再发请求、不会翻页、不会交卷。
  //
  // 默认值是 false（**等原生放行**），不是 true。原因：学通换题/翻页/开答题卡都会换
  // WebView，本脚本会重新跑一遍；如果默认 true，那么「暂停中手动换题」的新页面
  // 会先自己答一轮再收到暂停指令 → 暂停形同虚设（实测踩过）。
  // 现在默认关着，原生侧每个 tick 都会推一次真实状态，最多晚 1.5s 才开始答。
  var ksnOn=false;
  // 诊断：把「为什么没开始答」直接打到 logcat。
  // 之前完全看不到引擎的任何输出，无法判断是没触发、还是触发后被门控挡住。
  function ksnDiag(why){
    try{
      var g=(typeof autoGate==="function")?(function(){try{return JSON.stringify({exam:autoGate("exam"),work:autoGate("work")});}catch(_){return "?";}})():"-";
      var pk="-"; try{ pk=(""+(typeof pageKind==="function"?(""+pageKind()):"-")); }catch(_){}
      var msg="DIAG "+why+" on="+ksnOn+" pageKind="+pk+" auto="+g;
      // web.diag: 接 到 ksnLog, 同 时 保 留 老 的 ksnDump/console 旁 路
      ksnLog("web","web.diag",{why:(""+why).slice(0,120), on:ksnOn?1:0, kind:pk.slice(0,16)});      // 优先走桥（会落到 logcat 的 KSN tag）—— 这是既有 logcat 旁路，保持不动
      if(BRIDGE && typeof BRIDGE.ksnDump==="function"){ try{ BRIDGE.ksnDump(msg); }catch(_){} }
      // 桥不可用时退回 console —— 至少能在 WebView 调试里看到，
      // 也避免「诊断本身因为桥没绑上而完全静默」。
      try{ if(log) log("[KSN] "+msg); }catch(_){}
    }catch(_){}
  }
  window.__ksnDiag=ksnDiag;
  window.__KSN_SET=function(b){
    ksnOn=!!b;
    setMsg("ksn "+(ksnOn?"on":"paused"));
    // 和答案浮层联动：暂停 → 隐藏，继续 → 显示。
    // 暂停通常意味着「有人来了/我自己要看卷面」，这时答案不能留在屏幕上。
    try{ if(typeof _ovSync==="function") _ovSync(); }catch(_){}
    ksnDiag("after __KSN_SET("+b+")");
    try{ window.__ksnPaused=!ksnOn; }catch(_){}
    return ksnOn;
  };
  // 原生侧读当前状态用（比如重建页面后想恢复一致）
  window.__KSN_GET=function(){ return ksnOn; };
  // ---------- 会 话 上 下 文 (仅 「连 贯 上 下 文」开 时 使 用; 默 认 独 立 不 带). 换 一 份 作 业/考 试 或 交 卷 后 自 动 清 空, 不 影 响 下 一 次 ----------
  var ksnSession={id:"",qa:[]};
  function ksnSessionId(){ var m=(location.href||"").match(/workAnswerId=\d+|examId=\d+|taskid=\d+|courseId=\d+/); return m?m[0]:location.pathname; }
  function ksnContinuous(){ try{ return CFG && CFG.contextMode==="continuous"; }catch(_){ return false; } }
  function ksnContextPrefix(){ if(!ksnContinuous() || !ksnSession.qa.length) return "";
    var sb="\n\n前面已答的题 (连贯上下文, 可参照一致性): ";
    for(var i=0;i<ksnSession.qa.length;i++){ sb+="【"+(i+1)+"】"+(ksnSession.qa[i].q||"")+" → "+(ksnSession.qa[i].a||""); sb+=" "; }
    return sb; }
  function ksnRememberQA(){ if(!ksnContinuous()) return;
    try{ var qs=lastQuestions||[]; var r=(arguments[0]||""); var a=(r||"").slice(0,60);
      ksnSession.qa.push({q:batchText(qs).slice(0,80), a:a}); if(ksnSession.qa.length>6) ksnSession.qa.shift(); }catch(_){} }
  function ksnResetSession(){ ksnSession.id=""; ksnSession.qa=[]; }   // 交 卷/换 考 后 清 空 = 新 开 对 话
  function curPageNum(){ var b=document.querySelector('li.spancard b, .AnswerCard b'); if(b){ var m=(b.textContent||"").match(/(\d+)\s*\/\s*(\d+)/); if(m) return m[1]; } return "0"; }
  // 从响应里解析出 answers 数组。
  //
  // 旧实现是 content.match(/\{[\s\S]*"answers"[\s\S]*\}/) —— **贪婪**匹配，
  // 从文本里第一个 { 一路吞到最后一个 }。推理模型的输出常常长这样：
  //   我们需要回答 single 题。q0 答案 B。只输出 JSON。注意题号是 [0]。
  //   输出 {"answers":[{"qid":"q0","value":"B"}]}。
  // 贪婪匹配会把整段（含前后的自然语言）当成 JSON，JSON.parse 必然失败
  // → 表现就是「取到答案但没填进去」。
  //
  // 现在改成：把文本里所有「花括号配平的片段」都试一遍，**从后往前**试
  // （答案通常在说明之后），取第一个能解析出 answers 数组的。
  function tryParseAnswers(content){
    var txt=(""+content);
    // 先把 ```json 代码块围栏去掉
    txt=txt.replace(/```[a-zA-Z]*\s*/g,"").replace(/```/g,"");
    // 直接就是纯 JSON 的情况，先试一次（最快）
    try{ var o0=JSON.parse(txt.trim()); if(o0&&Array.isArray(o0.answers))return o0.answers; }catch(_){}
    // 收集所有配平的 {...} 片段
    var spans=[];
    for(var i=0;i<txt.length;i++){
      if(txt.charAt(i)!=="{") continue;
      var depth=0, inStr=false, esc=false;
      for(var j=i;j<txt.length;j++){
        var ch=txt.charAt(j);
        if(esc){ esc=false; continue; }
        if(ch==="\\"){ esc=true; continue; }
        if(ch==='"'){ inStr=!inStr; continue; }
        if(inStr) continue;
        if(ch==="{") depth++;
        else if(ch==="}"){ depth--; if(depth===0){ spans.push([i,j]); i=j; break; } }
      }
    }
    // 从后往前试：答案一般写在思考之后
    for(var k=spans.length-1;k>=0;k--){
      var seg=txt.slice(spans[k][0], spans[k][1]+1);
      if(seg.indexOf('"answers"')<0) continue;
      try{ var o=JSON.parse(seg); if(o&&Array.isArray(o.answers))return o.answers; }catch(_){}
    }
    // 最后再退回老办法（有些端点的响应不是标准 JSON）
    try{ var m=txt.match(/\{[\s\S]*"answers"[\s\S]*\}/); var o2=JSON.parse(m?m[0]:txt); if(Array.isArray(o2.answers))return o2.answers; }catch(_){}
    return null;
  }
  // 答 案 是 不 是 一 个 错 误 响 应 (未 配 key / 端 点 / 鉴 权 / 超 时 / HTTP 错 …): 是 → 不 填 错 误 文 本, 不 自 动 交 卷
  function isErrResp(r){
    var bad=_isErrResp(r);
    if(bad){ try{ if(typeof ksnGate==="function") ksnGate("answer_invalid"); }catch(_){} }
    return bad;
  }
  function _isErrResp(r){ var s=(""+r).trim(); if(!s)return true;
    if(/^ERR:?/i.test(s)||/^no protocol/i.test(s))return true;
    if(/^HTTP\s*(4\d\d|5\d\d)/i.test(s))return true;
    try{ var o=JSON.parse(s); if(o&&o.error&&(o.answers==null||!Array.isArray(o.answers)))return true; }catch(_){}
    if(/"error"\s*:/i.test(s)&&!/"answers"\s*:/i.test(s))return true;
    if(/timeout|timed out|ECONNREFUSED|ENOTFOUND|401|403|404|429|500|502|503|failed to fetch|network/i.test(s))return true;
    return false; }
  var ksnLastAnswerValid=false;   // 本 次 AI 回 填 的 答 案 是 不 是 真 的 (非 错 误); 自 动 交 卷 只 在 有 效 时 才 触 发
  var ksnLastFillN=0;             // 本 次 真 正 写 进 页 面 的 处 数 (给 web.answer.round 的 filled 用)
  function setNativeValue(el,val){ try{ var proto=el.tagName==="TEXTAREA"?HTMLTextAreaElement.prototype:(el.tagName==="INPUT"?HTMLInputElement.prototype:HTMLElement.prototype); var d=Object.getOwnPropertyDescriptor(proto,"value"); if(d&&d.set){ d.set.call(el,val); el.dispatchEvent(new Event("input",{bubbles:true})); el.dispatchEvent(new Event("change",{bubbles:true})); } else { el.value=val; } }catch(e){} }

  // 归一化：去空白、去各种括号、转小写。题干/选项的模糊匹配全靠它。
  function _normText(t){
    return (""+(t||"")).replace(/\s+/g,"").replace(/[（）()【】\[\]{}<>《》]/g,"").toLowerCase();
  }
  // 判断题的真值：把「对/正确/√/true/T」归一到 true，「错/错误/×/⨯/false/F」归一到 false
  function _boolOf(v){
    var s=_normText(v);
    if(!s) return null;
    if(/^(对|正确|是|√|✓|true|t|yes|y|1)$/.test(s)) return true;
    if(/^(错|错误|否|×|✗|✘|⨯|false|f|no|n|0)$/.test(s)) return false;
    if(/^(对|正确|√|✓|true)/.test(s)) return true;
    if(/^(错|错误|×|✗|✘|⨯|false)/.test(s)) return false;
    return null;
  }

  function doScan(){
    var qs=scan(); lastQuestions=qs;
    var nimg=qs.reduce(function(a,q){return a+(q.images?q.images.length:0);},0);
    setMsg("scanned "+qs.length+" q / "+nimg+" img");
    // 只 记 数 量 与 题 型 计 数, 不 记 题 干 (含 图 题 单 独 计 一 个 nimg)
    try{
      var types={};
      for(var i=0;i<qs.length;i++){ var t=(""+(qs[i]&&qs[i].type||"page")).slice(0,8); types[t]=(types[t]||0)+1; }
      ksnLog("web","web.answer.round.scan",{n:qs.length, nimg:nimg, types:types});
    }catch(_){}
    if(qs.length===0) ksnGate("scan_zero");
    return qs.length;
  }
  function doCopy(){
    var text=batchText(lastQuestions.length?lastQuestions:scan());
    if(BRIDGE&&typeof BRIDGE.ksnCopy==="function"){ try{ BRIDGE.ksnCopy(text); }catch(e){} }
  }

  // 把「多空题的合并答案」拆回各空。
  //
  // 模型/题库对一个多空填空题，经常把几个空的答案合在一个 value 里，
  // 常见分隔形式：换行、"||"、"；"、"、"，或者 "1) xxx 2) yyy" 这种编号。
  // 之前没有这一步，整个合并串被塞进第 1 空 —— 用户实测就是这个现象。
  function splitBlankParts(v){
    var s=(""+(v==null?"":v)).trim();
    if(!s) return [""];
    // 1) 显式分隔符优先
    var p=s.split(/\s*(?:\|\||\n|\r|；|;)\s*/).filter(function(x){return x&&x.trim();});
    if(p.length>1) return p.map(function(x){return x.trim();});
    // 2) 编号形式：1) 2) (1) (2) ① ② 一、
    var m=s.match(/(?:^|\s)(?:[（(]\s*\d+\s*[）)]|\d+\s*[.)、]|[①②③④⑤⑥⑦⑧⑨⑩]|[一二三四五六七八九十]\s*[、.])/g);
    if(m && m.length>1){
      var seg=s.split(/(?:[（(]\s*\d+\s*[）)]|\d+\s*[.)、]|[①②③④⑤⑥⑦⑧⑨⑩]|[一二三四五六七八九十]\s*[、.])/)
                .map(function(x){return x.trim();}).filter(Boolean);
      if(seg.length>1) return seg;
    }
    // 3) 顿号/逗号也可当分隔，但风险高（答案本身可能含逗号）——
    //    只在段数明显且每段都短的时候才拆
    var c=s.split(/\s*[、,，]\s*/).filter(function(x){return x&&x.trim();});
    if(c.length>1 && c.length<=12 && c.every(function(x){return x.trim().length<=24;})) return c.map(function(x){return x.trim();});
    return [s];
  }

  function fillAnswers(r){
    var raw=(""+r).trim();
    ksnLastFillN=0;
    if(isErrResp(raw)){ ksnLastAnswerValid=false; setMsg("模型未回答 (未配 key/端点或调用失败), 未填写"); return "模型未回答 · 未填写 (请检查 KSN 设置)"; }
    var a=tryParseAnswers(raw);
    // ============================================================
    // BUGFIX(选项没选就跳下一题) —— 翻页门控必须看「真填了几处」
    // ------------------------------------------------------------
    // 原来是只要解析出答案就 ksnLastAnswerValid=true，于是
    // homePagerTick 立刻满足 __ksnAnsPage===cur 把这一页翻走；
    // 而实际上可能一个选项都没点中（题型不符 / 答案对不上选项 / 页面结构变了），
    // 表现为「有些选项没选、甚至没答就跳到下一题」。
    //
    // 现在改成：只有 __ksnAutoFill 返回 >0（确实写进去了）才算这页答完。
    // 没填进去 → ksnLastAnswerValid=false → 不翻页、不交卷，
    // 留给下一轮重试 / 人工处理，绝不悄悄跳过。
    // ============================================================
    if(a&&a.length){
      var n=window.__ksnAutoFill(a);
      n=(typeof n==="number")?n:0;
      ksnLastAnswerValid=(n>0); ksnLastFillN=n;
      setMsg("filled "+n+" / "+a.length);
      if(n<=0){ ksnGate("fill_zero",{n:a.length}); return "已取到答案但未填进去 ("+a.length+" 题) · 停在本页不翻"; }
      return "已回填 "+n+" / "+a.length+" 题";
    }
    if(raw){
      var n2=window.__ksnAutoFill([{qid:"q0",value:raw}]);
      n2=(typeof n2==="number")?n2:0;
      ksnLastAnswerValid=(n2>0); ksnLastFillN=n2;
      setMsg("answered: "+raw.slice(0,40));
      if(n2<=0){ ksnGate("fill_zero",{n:1}); return "已取到答案但未填进去 · 停在本页不翻"; }
      return "已作答: "+raw.slice(0,40);
    }
    ksnLastAnswerValid=false; ksnGate("fill_zero",{n:0}); return "无答案";
  }

  window.__ksnAutoFill=function(answers){
    try{
      answers=(answers||[]).filter(function(a){ var v=(a&&a.value==null?"":""+(a.value));
        // 兜 底: 不 把 错 误 响 应 / 空 值 填 进 选 项 或 输 入 框
        return v.trim()!="" && !/^ERR:?/i.test(v) && !/^no protocol/i.test(v) && !/^HTTP\s*[45]\d\d/i.test(v) && !/"error"\s*:/i.test(v); });
      if(!answers.length){ return; }
      var byQid={}; answers.forEach(function(a){ if(a&&a.qid!=null) byQid[""+a.qid]=a; });
      // 学习通 作业/考试 单题 页: span[orichoice]="A/B/C/D" 是 选项 字母; 点 中 目标 字母 即 选中 (支持 多选 多 字母)
      // ============================================================
      // BUGFIX（整份作业全选 A / 每题点同一组字母）—— 最关键的修复
      // ------------------------------------------------------------
      // 原实现把**整批**答案的 value 拼成一个字符串再取字母：
      //     vals = "B" + "C" + "A" ...;  ch = vals.replace(/[^A-Z]/g, "")
      // 于是 ch 成了「所有题的字母并集」，每道题都按这个并集去点 ——
      // 结果是不管这题答案是啥，同一屏所有题都点同一组字母；
      // 再叠加旧的盲选兜底，就表现成「全选 A，重跑多少轮还是 A」。
      //
      // 正确做法：按「当前屏这一题」取它自己那份答案。
      //   · 一屏一题 → 用第一条（或按题号/题干定位）
      //   · 多题同屏 → 每题的选项容器各取自己那份
      // ============================================================
      function _normText(t){
        return (""+(t||"")).replace(/\s+/g,"").replace(/[（）()【】\[\]{}<>《》]/g,"").toLowerCase();
      }
      var groups=[];
      function _qtypeOf(box){ try{ return qtype(box&&box.getAttribute&&box.getAttribute("data-type"), box); }catch(_){ return "unknown"; } }
      // 直接读页面自己的「当前答案」隐藏域。
      //
      // 真实考试页 HTML（work/REAL_DOM.md §10）里有：
      //   <input type="hidden" name="answer886116850" value="D" id="answer886116850">
      // 这个 value 就是卷面**当前已作答的答案**，比靠 class 猜选中态可靠得多。
      // 题号从容器上的 data="886116850" 拿。
      function _pageAnswerOf(box){
        try{
          if(!box || !box.getAttribute) return "";
          var qid=box.getAttribute("data");
          // 隐藏域就在题目容器内部（实测 HTML 如此），先在容器里找；
          // 容器里没有再去 document 找，兼容别的结构。
          var inp=null;
          if(qid){
            try{ if(box.querySelector) inp=box.querySelector('input[name="answer'+qid+'"]'); }catch(_){}
            if(!inp){
              try{ inp=document.querySelector('input[name="answer'+qid+'"]'); }catch(_){}
            }
          }
          if(!inp){
            // 没有 data 属性时，退一步找容器内任意 answer* 隐藏域
            try{ if(box.querySelector) inp=box.querySelector('input[name^="answer"]'); }catch(_){}
          }
          if(!inp) return "";
          return (""+(inp.value||"")).trim();
        }catch(_){ return ""; }
      }
      // 这一题在卷面上是否已经有答案（已经点过了）
      function _alreadyAnswered(box, wantLetters){
        var cur=_pageAnswerOf(box);
        if(!cur) return false;
        // 页面的答案可能是 "D" 或 "A,C" 之类，规整后比较
        var norm=cur.toUpperCase().replace(/[^A-H]/g,"");
        if(!norm) return false;
        var want=(""+(wantLetters||"")).toUpperCase().replace(/[^A-H]/g,"");
        if(!want) return true;                 // 有答案就算已答
        return norm===want;
      }
      // 选项是否已被选中。
      //
      // 三个来源，按可靠性排：
      //   ① 考试页实测（work/REAL_DOM.md §10 真实 HTML）：
      //      选中后选项容器 class 里会多一个 **on**
      //        <div class="singleChoice answerList radioList singleoption  on " name="D">
      //      这是考试页唯一的选中标记，必须认。
      //   ② 作业页：aria-checked="true"
      //   ③ 电脑网页版：.check_answer / .check_answer_dx
      //
      // 但 `on` 单独拿出来做**全局**正则太危险（button-on / icon-on / turn-on 都会中），
      // 所以这里用「按空白切词后精确等于 on」的判定，而不是子串包含。
      function _isChecked(el){
        try{
          if(!el) return false;
          if(el.querySelector && el.querySelector(".check_answer,.check_answer_dx")) return true;
          if(el.getAttribute && el.getAttribute("aria-checked")==="true") return true;
          var hasOn=function(node){
            if(!node) return false;
            var cn=(""+(node.className||""));
            if(!cn) return false;
            var parts=cn.split(/\s+/);
            for(var i=0;i<parts.length;i++){ if(parts[i]==="on") return true; }
            return false;
          };
          if(hasOn(el)) return true;
          // 选中态也可能挂在**内部**（.No / .answerInfo）或**上一层**
          try{
            if(el.querySelector){
              var inner=el.querySelectorAll(".on");
              for(var k=0;k<inner.length;k++){ if(hasOn(inner[k])) return true; }
            }
          }catch(_){}
          var p=el.parentNode, hop=0;
          while(p && hop<2){
            if(hasOn(p)) return true;
            var pcn=(" "+(p.className||"")+" ");
            if(/(^|\s)(check_answer|check_answer_dx|selected|checked)(\s|$)/.test(pcn)) return true;
            p=p.parentNode; hop++;
          }
        }catch(_){}
        return false;
      }
      // 防止「选中态检测不准 → 反复点 → 把自己点掉」。
      // 实测踩过：考试页的选中标记是 class `on`，早期版本认不出它，
      // 于是每轮都以为没选中、再点一次，等于把刚选上的又取消掉，
      // 表现就是「日志说填了、卷面全空、还自动跳下一题」。
      //
      // 按**元素本身**记（不是按选项名），否则多选题里 A 和 C 会被当成重复。
      var _tapLast=[];
      function _tapGuardOk(el){
        try{
          var now=Date.now();
          for(var i=0;i<_tapLast.length;i++){
            if(_tapLast[i].el===el){
              if(now-_tapLast[i].t<2500) return false;
              _tapLast[i].t=now; return true;
            }
          }
          _tapLast.push({el:el,t:now});
          return true;
        }catch(_){ return true; }
      }
      // 选项点击：**必须走真实触摸，不能只 .click()**。
      //
      // 三层原因，逐层踩出来的：
      //   1) 手机 WebView 的选项绑的是 touchstart/touchend，不是 click
      //      → el.click() 正常返回但页面状态不变
      //   2) JS 里 dispatchEvent 造的事件 isTrusted 恒为 false，
      //      页面用可信事件判断时会直接忽略（实测 afterTap C checked=false）
      //   3) 只有系统侧注入的 MotionEvent 才被当成真手指
      //
      // 所以顺序是：**原生注入优先** → 合成事件序列 → 原生 click。
      // 原生注入走 kaKsnBridge.ksnNativeTap(px,py)，用元素的中心页面坐标。
      //
      // 刻意**不点父元素**：选项的父级是整题容器，点它会误触别的选项。
      // ============ 延迟点击（坐标在执行时才计算）============
      //
      // 为什么需要它：原生队列是 1 秒一次串行的，而 JS 当初提交时算的
      // getBoundingClientRect 到执行那一刻可能已经不准了 —— 页面重排、
      // 折叠展开、图片加载完都会让选项位移。
      // 实测现象正是「多选题乱选」：点 A 对了，点 C 落到 B 上，偏移正好一个行高。
      //
      // 做法：把要点的元素登记成一个 token（挂在 window 上），
      // 原生到点执行时通过 evaluateJavascript 调 __ksnTapPoint(token)
      // 拿**当前**坐标，再注入 MotionEvent。
      var _pendingTaps={};
      var _tapTokenSeq=0;
      window.__ksnTapPoint=function(token){
        try{
          var rec=_pendingTaps[token];
          if(!rec) return "";
          var el=rec.el;
          if(!el || !el.getBoundingClientRect) return "";
          // 元素已被移除（页面换了）→ 返回空，原生放弃这次点击
          if(!document.body || !document.body.contains(el)) return "";
          var r=el.getBoundingClientRect();
          if(!r || r.width<=0 || r.height<=0) return "";
          return JSON.stringify({x:r.left+r.width/2, y:r.top+r.height/2});
        }catch(_){ return ""; }
      };
      window.__ksnTapDone=function(token){
        try{ delete _pendingTaps[token]; }catch(_){ return 1; }
        return 1;
      };
      function ksnTapDeferred(el){
        try{
          if(!el) return null;
          if(!(BRIDGE && typeof BRIDGE.ksnNativeTapDeferred==="function")) return null;
          _tapTokenSeq++;
          var token="t"+_tapTokenSeq+"_"+Date.now();
          _pendingTaps[token]={el:el};
          var r=BRIDGE.ksnNativeTapDeferred(token);
          if(r!=="ok"){ try{ delete _pendingTaps[token]; }catch(_){} return null; }
          return token;
        }catch(_){ return null; }
      }

      function ksnTap(el){
        if(!el) return;
        // 点哪个元素：`span.choose` 往往只是选项里的**字母标记**，真正绑事件的是它的
        // 祖先容器（.answerBg / label / li）。直接点 span 时，原生注入的触摸落在字母
        // 那几个像素上，页面的事件处理器挂在父级、有时收不到（真机实测：
        //   日志 `fill: spans=4 letters=[A.choose,B.choose,...] want=A` +
        //   `multi 提交 1 个点击` 都正常，但卷面始终没选中，同一题被反复重扫 4 次）。
        // 这里向上找一层「更像选项整体」的可点祖先；找不到就用自身。
        var tapEl=(function(x){
          try{
            if(!x || !x.parentNode) return x;
            var p=x.parentNode, hop=0;
            while(p && p!==document.body && hop<3){
              var cn=(" "+(p.className||"")+" ").toLowerCase();
              // 这些是「选项整体」的典型容器。
              // singlechoice / multichoice 单独列出：真机实测的选项容器就是
              //   <div class="singleChoice answerList radioList singleoption on" name="D">
              // 而 `choice` 那个分支靠单词边界匹配，singlechoice 是**连写**，
              // 不会命中 —— 少了这两个词，向上找祖先会直接落到题目容器上，
              // 点下去等于点整题（可能触发题干事件、也可能什么都不发生）。
              if(/(^|\s)(answerbg|answerlist|answer_p|choice|singlechoice|multichoice|mulchoice|option|label|item)(\s|$)/.test(cn)) return p;
              if(p.tagName && /^(LABEL|LI)$/.test(p.tagName)) return p;
              p=p.parentNode; hop++;
            }
          }catch(_){}
          return x;
        })(el);
        // ① 延迟点击：坐标由原生在执行那一刻回调页面来取，最准。
        //
        // ★ 这里**不再直接 return**。
        //
        // 原来的写法是 `var dfd=ksnTapDeferred(tapEl); if(dfd) return true;` ——
        // 只要原生队列收下了这个 token 就返回，后面 ②合成事件 / ③click
        // 两条兜底**永远不会执行**。真机日志印证了这个代价
        // （diagnostic-20261210-143237）：
        //     multi 提交 1 个点击(1s 间隔): B
        //     web.tap.verify {want:"B", hit:0, ok:0, detail:"B:off"}
        // 也就是「原生说自己点了、页面说没选中」，而兜底路径一次都没跑过。
        //
        // 现在：延迟点击仍然提交（它是最准的一层），但**同时**立刻补一遍
        // 合成事件 + click。理由：
        //   · 原生注入失败时（坐标换算、WebView 不吃 dispatchTouchEvent、
        //     事件被页面 isTrusted 判断挡掉），兜底必须有机会生效；
        //   · 三层都指向同一个元素，重复触发的最坏结果是「同一项被 toggle 两次」，
        //     而 _isChecked 回读 + tap.verify 会把这个情况暴露出来，
        //     比「什么都不发生、日志还说成功」好得多；
        //   · 于是由 _tapGuardOk / _isChecked 控制重试节奏，不再靠短路。
        var dfd=ksnTapDeferred(tapEl);
        var tapped=false;
        var rc=null;
        try{ rc=tapEl.getBoundingClientRect?tapEl.getBoundingClientRect():null; }catch(_){}
        var cx=rc?(rc.left+(rc.width||0)/2):0, cy=rc?(rc.top+(rc.height||0)/2):0;

        // ① 原生注入真实触摸（最可靠的一层）。
        //    注意这里**也不 return**：原生注入是否被页面接受，只有回读才知道
        //    （见上面 tap.verify 的教训）。三层都跑，靠 _isChecked 收敛。
        try{
          if(BRIDGE && typeof BRIDGE.ksnNativeTap==="function" && cx>0 && cy>0){
            var r=BRIDGE.ksnNativeTap(cx, cy);
            if(r==="ok") tapped=true;
          }
        }catch(e){ ksnDiag("ksnTap native err "+e); }

        // ③ 合成事件 + click（兜底层）。
        //
        // 时序设计（避免「三层叠加把同一个选项 toggle 两次」）：
        //   · 原生延迟点击走**它自己的 1s 队列**，最先可能落在 ~1s 后；
        //   · 这里的合成事件用 setTimeout 推迟 150ms 发，
        //     且发之前**先回读一次** _isChecked —— 如果原生已经把这项选上了，
        //     就跳过兜底，不再重复点。
        //   这样正常路径下只有原生那一层真正生效；原生无效时兜底补上。
        var mo={bubbles:true,cancelable:true,view:window,button:0,
                clientX:cx,clientY:cy,screenX:cx,screenY:cy,pageX:cx,pageY:cy};
        var sentTouch=false;
        var fireSynthetic=function(){
          try{
            if(_isChecked(tapEl)) return;      // 原生已选上 → 兜底不必再点
            if(typeof Touch==="function" && typeof TouchEvent==="function"){
              var mkTouch=function(){
                return new Touch({identifier:Date.now()%100000, target:tapEl,
                  clientX:cx, clientY:cy, pageX:cx, pageY:cy, screenX:cx, screenY:cy,
                  radiusX:2, radiusY:2, force:1});
              };
              var t1=mkTouch();
              tapEl.dispatchEvent(new TouchEvent("touchstart",{bubbles:true,cancelable:true,
                touches:[t1], targetTouches:[t1], changedTouches:[t1]}));
              var t2=mkTouch();
              tapEl.dispatchEvent(new TouchEvent("touchend",{bubbles:true,cancelable:true,
                touches:[], targetTouches:[], changedTouches:[t2]}));
              sentTouch=true;
            }
          }catch(e){ ksnDiag("ksnTap touch err "+(e&&e.message?e.message:e)); }
          try{ tapEl.dispatchEvent(new MouseEvent("mousedown",mo)); }catch(_){}
          try{ tapEl.dispatchEvent(new MouseEvent("mouseup",mo)); }catch(_){}
          try{ tapEl.dispatchEvent(new MouseEvent("click",mo)); }catch(_){ try{ tapEl.click(); }catch(_){} }
        };
        // 原生队列没接单（没桥 / 桥无此方法 / 拒绝）→ 立刻补兜底。
        // 接单了 → 推迟 150ms 再看要不要补，避免和原生那次 toggle 撞车。
        // 这样在没有原生层的环境（单测 sandbox、纯网页版）里行为是同步的，
        // 与改动前一致，测试仍能直接断言。
        try{
          if(dfd) setTimeout(fireSynthetic, 150);
          else fireSynthetic();
        }catch(_){ fireSynthetic(); }
        return tapped || sentTouch || (dfd?"deferred":"clicked");
      }
      function _optionGroups(){        var groups=[];
        // 先按「题目容器」分组（真机结构 .singleQuesId / .wid750 等）
        var boxes=Array.prototype.slice.call(document.querySelectorAll(QBOX_SEL));
        // 选择器全不命中时（考试页就是这种情况，私有 class 未知），
        // 用结构反推的题目容器 —— 和 scanByStructure 同一套逻辑。
        if(!boxes.length){
          try{
            var leaves=[];
            var allEl=document.body.querySelectorAll("*");
            for(var li=0;li<allEl.length && li<6000;li++){
              var le=allEl[li];
              if(le.children && le.children.length) continue;
              var lt=(""+(le.textContent||"")).trim();
              if(/^[A-H][.．、:：)）]?$/.test(lt)) leaves.push(le);
            }
            if(leaves.length>=2){
              var anc=function(n){ var a=[],h=0; while(n && h<25){ a.push(n); n=n.parentNode; h++; } return a; };
              var chain=anc(leaves[0]);
              for(var ci=0;ci<chain.length;ci++){
                var okAll=true;
                for(var lj=1;lj<leaves.length;lj++){
                  if(!chain[ci].contains || !chain[ci].contains(leaves[lj])){ okAll=false; break; }
                }
                if(okAll && chain[ci]!==document.body){ boxes=[chain[ci]]; break; }
              }
            }
          }catch(_){}
        }
        // qSA 用逗号并列多个选择器时，**同一个元素会被返回多次**
        // （真机上 .wid750 和 .singleQuesId 就是同一个 div）。
        // 不去重就会分成两组 → 同一题被点两遍 → 选项开关被翻回去（实测 A 被点 2 次）。
        var seenBox=[];
        var seenSpan=[];          // 已被前面某组认领的选项元素
        for(var bi=0;bi<boxes.length;bi++){
          var b0=boxes[bi];
          if(seenBox.indexOf(b0)>=0) continue;
          seenBox.push(b0);
          var sp=qOptionEls(b0);
          if(sp.length<2) continue;
          // 这组选项若全都被上一组用过了 → 是嵌套容器的重复命中，跳过
          var fresh=0;
          for(var si=0;si<sp.length;si++){ if(seenSpan.indexOf(sp[si])<0) fresh++; }
          if(fresh<sp.length && fresh>0){
            // 部分重叠：只保留没被认领的，避免重复点
            var keep=[];
            for(var sj=0;sj<sp.length;sj++){ if(seenSpan.indexOf(sp[sj])<0) keep.push(sp[sj]); }
            sp=keep;
          }
          if(fresh===0) continue;
          for(var sk=0;sk<sp.length;sk++) seenSpan.push(sp[sk]);
          groups.push({box:b0, spans:sp,
                       stem:_normText(b0.textContent).slice(0,400)});
        }
        if(groups.length) return groups;
        // 兜底：没有容器 class 时，按 orichoice 元素的共同祖先分组（老结构）
        var all=Array.prototype.slice.call(document.querySelectorAll("span[orichoice]"));
        if(!all.length) return groups;
        var byBox=[], seen=[];
        for(var i=0;i<all.length;i++){
          var el=all[i], box=null, hop=0, cur=el;
          while(cur && cur!==document.body && hop<12){
            if(cur.querySelectorAll && cur.querySelectorAll("span[orichoice]").length>=2){ box=cur; break; }
            cur=cur.parentNode; hop++;
          }
          if(!box) box=el.parentNode||el;
          var at=seen.indexOf(box);
          if(at<0){ seen.push(box); byBox.push({box:box, spans:[]}); at=byBox.length-1; }
          byBox[at].spans.push(el);
        }
        for(var g=0;g<byBox.length;g++){
          groups.push({box:byBox[g].box, spans:byBox[g].spans,
                       stem:_normText(byBox[g].box.textContent).slice(0,400)});
        }
        return groups;
      }
      function _pickAnswerFor(group, groups, allAnswers, gIdx){
        // 只有「1 题 1 答案」才无条件给这一题。
        // 早先只判 allAnswers.length===1，于是一屏多题+单个答案时
        // 同一个答案被塞进每一题（实测 3 题都变成 C）。
        if(allAnswers.length===1 && groups.length===1) return allAnswers[0];
        var stem=group.stem||"";
        var best=null, bestSc=0;
        for(var i=0;i<allAnswers.length;i++){
          var qs=_normText(allAnswers[i]&&allAnswers[i].stem);
          if(!qs || !stem) continue;
          if(stem.indexOf(qs)>=0 || qs.indexOf(stem)>=0){
            var sc=Math.min(qs.length, stem.length);
            if(sc>bestSc){ bestSc=sc; best=allAnswers[i]; }
          }
        }
        if(best) return best;
        // ------------------------------------------------------------
        // qid 直通（必需，不是兜底）
        // ------------------------------------------------------------
        // scan() 按 DOM 顺序给每题生成 idx，后端 buildAnswersJson 又按同一
        // 顺序回填 qid="q"+i，所以「第 gIdx 组 ↔ qid q<gIdx>」这个对应关系
        // 是**结构上成立**的，不需要题干参与。
        //
        // 这一点很关键：KsnAgnes.java 里只有「题库全命中」那条路才会把
        // stems 一路带下来（:188），部分命中（:185）和纯模型路径
        // buildAnswersJson(merged) 都**不带 stem**。旧代码在这种情况下
        // 靠 `groups.length===allAnswers.length → 按序返回` 才填得进去。
        // 之前把这行删掉是为了修「题数算错导致错位」，结果把正常路径也
        // 一起弄死了：答案没有 stem → 一题都不填。
        //
        // 正确做法不是删，而是**把兜底条件从「题数相等」收紧成「qid 能对上」**：
        //   · qid 按 DOM 顺序生成，天然对齐，不会错位
        //   · 题数算错时 qid 依然指向它生成时的那一组，仍然安全
        // 只有在 qid 完全缺失（老格式）时才退回按序，且仅限数量相等。
        var want="q"+gIdx;
        for(var k=0;k<allAnswers.length;k++){
          if(allAnswers[k] && (""+allAnswers[k].qid)===want) return allAnswers[k];
        }
        var anyQid=false;
        for(var k2=0;k2<allAnswers.length;k2++){
          if(allAnswers[k2] && allAnswers[k2].qid!=null && (""+allAnswers[k2].qid)!==""){ anyQid=true; break; }
        }
        if(!anyQid && groups.length===allAnswers.length) return allAnswers[gIdx]||null;
        // 有 qid 但对不上（答案数多于页面题数之类）→ 不猜，留空
        return null;
      }
      // 把答案归一成「字母串」或「原文」。
      // 题库/模型的答案写法很多：`A,C` `A、C` `A C` `A;C` `A/C` `B.` `选B`
      // `答案：B` `（B）`。旧实现只认「整串就是字母」，上面这些全被判非法丢弃
      // （实测 `D. DNS服务器` 这种题库常见格式修复后反而点不中了）。
      // 这里先剥掉前缀和分隔符，再判断是不是纯字母。
      function _lettersOf(ans){
        var s=(""+(ans&&ans.value==null?"":ans.value)).trim();
        if(!s) return "";
        // 剥常见前缀：「选」「答案」「正确答案」，以及包裹括号
        s=s.replace(/^(?:正确)?(?:答案|选项)\s*[:：]?\s*/i,"").replace(/^选\s*/i,"");
        s=s.replace(/^[（(【\[]\s*/,"").replace(/\s*[）)】\]]$/,"");
        // 分隔符归一：逗号/顿号/分号/斜杠/竖线/空格 → 空
        var t=s.replace(/[,，、;；\/|＋+\s]+/g,"");
        // 每个字符都必须是 A-H，且至少一个；否则不是字母型答案
        if(!t || !/^[A-Ha-h]+$/.test(t)) return "";
        // 去重保序（"AA" → "A"）
        var seen={}, out=[];
        for(var i=0;i<t.length;i++){
          var c=t.charAt(i).toUpperCase();
          if(!seen[c]){ seen[c]=1; out.push(c); }
        }
        return out.join("");
      }
      // 该组的答案是「字母」还是「选项原文」？
      // 选择题两种都合法，但必须能落地：字母要在选项里存在，
      // 原文要在某个选项里能匹配上。否则整条丢弃。
      // 把「选项文字」还原成「字母」。
      // 模型/题库经常直接给选项原文（"操作系统（Operating System）"），
      // 尤其多选题。旧逻辑要么当字母解析失败、要么整条丢弃，结果就是
      // 「已取到答案但未填进去」。这里先做一次文字→字母的映射，
      // 映射成功就走上正常的字母点击路径。
      //
      // 必须防「思考过程/长解释」：实测模型有时把推理过程当答案返回
      // （"We need answer Chinese multi. Need know ROS? ... package.xml, CMakeLists.txt"），
      // 这种长文本里随便就能匹配上多个选项 → 误点一片。
      // 因此：只接受**明显是选项文字**的短答案，且最多匹配 1 个选项
      // （除非所有命中都完全相等，那才是真正的多选）。
      function _lettersFromText(val, grp){
        var raw=(""+(val==null?"":val)).trim();
        // 太长的绝不可能是选项原文，直接拒绝
        if(raw.length>60) return "";
        // 句子里带标点/换行的也当解释，不当选项
        if(/[\n\r]/.test(raw)) return "";
        var target=_normText(raw);
        if(!target || target.length<2) return "";
        // 整段答案长度远超任何选项文字 → 不是选项原文
        var maxOptLen=0;
        for(var m=0;m<grp.spans.length;m++){
          var t0=_normText(qOptionText(grp.spans[m])||"");
          if(t0.length>maxOptLen) maxOptLen=t0.length;
        }
        if(maxOptLen && target.length>maxOptLen*2) return "";

        var exact=[], partial=[];
        for(var i=0;i<grp.spans.length;i++){
          var L=qOptionLetter(grp.spans[i]);
          if(!L) continue;
          var txt=_normText(qOptionText(grp.spans[i])||"");
          if(!txt) continue;
          if(txt===target) exact.push(L);
          else if(target.length>=3 && (target.indexOf(txt)>=0 || txt.indexOf(target)>=0)) partial.push(L);
        }
        if(exact.length) return exact.join("");
        // 部分匹配只允许唯一命中，否则宁可不填
        if(partial.length===1) return partial[0];
        return "";
      }
      function _ansUsableForChoice(ans, grp){
        var val=(""+(ans&&ans.value==null?"":ans.value)).trim();
        if(!val) return false;
        var ch=_lettersOf(ans);
        if(ch.length){
          for(var i=0;i<grp.spans.length;i++){
            var L=qOptionLetter(grp.spans[i]);
            if(L && ch.indexOf(L)>=0) return true;
          }
          // 是纯字母但该题没有这个选项 → 不可用（别硬点第一个）
          return false;
        }
        // 文字答案：先尝试还原成字母
        if(_lettersFromText(val, grp).length) return true;
        var target=_normText(val);
        if(target.length<1) return false;
        for(var j=0;j<grp.spans.length;j++){
          var txt=_normText(qOptionText(grp.spans[j])||"");
          if(txt && (txt===target || txt.indexOf(target)>=0 || target.indexOf(txt)>=0)) return true;
        }
        return false;
      }

      var _groups=_optionGroups();
      var _handled=false;
      var _filled=0;                 // 实际填充成功的处数（返回给调用方做翻页门控）

      if(_groups.length){
        for(var gi=0; gi<_groups.length; gi++){
          var grp=_groups[gi];
          var ans=_pickAnswerFor(grp, _groups, answers, gi);
          if(!ans) continue;
          var gtype=_qtypeOf(grp.box);
          // 判断题：值是「对/错/正确/错误/√/×」→ 点对应选项，不走字母匹配
          var _judgeHandled=false;
          if(gtype==="judge"){
            var want=_boolOf(ans.value);
            if(want!==null){
              // 真机考试页的判断题是 span[data='true'|'false']（电脑端脚本 L6025 验证过），
              // 作业页则是 aria-label「对选择」/「错选择」。两路都试。
              var key=want?"true":"false";
              for(var jc=0;jc<grp.spans.length && !_judgeHandled;jc++){
                var sp0=grp.spans[jc];
                var inner=null;
                try{ inner=sp0.querySelector('span[data="'+key+'"]'); }catch(_){}
                if(inner){
                  if(!_isChecked(inner) && !_isChecked(sp0)){ try{ ksnTap(inner); }catch(_){} }
                  _judgeHandled=true;
                  continue;
                }
                // 选项全文是「A对」「A 正确」这种（.No 的字母 + .answerInfo 的正文），
                // 直接用 /^(对|正确|√)/ 匹配**全文**永远不中 —— 必须先剥掉字母前缀。
                var jt=_normText(qOptionText(sp0)||"");
                if(!jt) jt=_normText(sp0.textContent||"").replace(/^[a-h]/,"");
                var jr=/^(对|正确|是|√|✓|true|t)/.test(jt);
                var jw=/^(错|错误|否|×|✗|✘|⨯|false|f)/.test(jt);
                if((want&&jr)||(!want&&jw)){
                  if(!_isChecked(sp0)){ try{ ksnTap(sp0); }catch(_){} }
                  _judgeHandled=true;
                }
              }
            }
            // 落不下去就**别当成判断题处理**，往下走选择题逻辑。
            //
            // 之前这里是 `} else {`，judge 分支里的 `done=false` 之后**没有任何
            // 代码落下去** —— 整题被丢弃、返回 0（仿真实测判断题 0/2）。
            // 现在改成显式判断：答不下去就走选择题的字母匹配。
            if(_judgeHandled){ _handled=true; _filled++; continue; }
            // 落到下面选择题分支
          }
          {
          // 选择题：答案必须先过「能落地」校验，垃圾答案直接丢
          if(!_ansUsableForChoice(ans, grp)) continue;
          var ch=_lettersOf(ans);
          // 文字答案 → 先还原成字母，再走统一的点击路径
          if(!ch.length){ ch=_lettersFromText(ans&&ans.value, grp); }
          var clicked=false;
          // 卷面上已经有答案了就别再点 —— 重复点等于把已选中的取消掉。
          // 这是「作业能选、考试选不上」的直接差异：考试页的选中态在
          // 隐藏域 answer<qid> 里，class 上只有一个 `on`，早期认不出。
          try{
            if(_alreadyAnswered(grp.box, ch)){
              ksnDiag("skip already answered: page="+_pageAnswerOf(grp.box)+" want="+ch);
              _handled=true;                // 必须置位，否则末尾 return 0 会挡住翻页
              _filled++;                    // 已经答对，算这一处已处理
              continue;
            }
          }catch(_){}
          // 诊断：把「这题有几个选项、字母分别是啥、要到的是啥」打出来。
          // 「一个都没选中」有两种可能：选项根本没找到，或者找到了但点击无效。
          // 没有这条日志，两者在 logcat 里长得一模一样。
          try{
            var dbg=[];
            for(var dz=0;dz<grp.spans.length;dz++){
              dbg.push(qOptionLetter(grp.spans[dz])+(grp.spans[dz].className?("."+(""+grp.spans[dz].className).split(/\s+/)[0]):""));
            }
            ksnDiag("fill: spans="+grp.spans.length+" letters=["+dbg.join(",")+"] want="+ch+" raw="+(""+(ans&&ans.value)).slice(0,30));
          }catch(_){}
          if(ch.length){
            // 先把要点的元素收集起来
            var _targets=[];
            for(var c=0;c<grp.spans.length;c++){
              var L=qOptionLetter(grp.spans[c]);
              if(L && ch.indexOf(L)>=0 && !_isChecked(grp.spans[c]) && _tapGuardOk(grp.spans[c])){
                _targets.push({el:grp.spans[c], letter:L});
              }
            }
            if(_targets.length){
              clicked=true;
              // 回读验证（关键）：点击是**异步**的（原生队列 1 秒一次），
              // 所以这里只能记「提交了什么」，不能断言「点中了什么」。
              // 之前 `filled:1` 的假象就来自这里——提交即算成功。
              // 现在点完 1.2s 后回读一次真实选中态，把结论单独记成
              // `verify.*` 事件。下次看日志就能一句话分清：
              //   verify ok   → 点击生效，卷面确实选中了
              //   verify miss → 点提交了但页面没反应（这才是真故障）
              try{
                var _verifyLetters=_targets.map(function(x){return x.letter;}).join("");
                var _verifyEls=_targets.map(function(x){return x.el;});
                setTimeout(function(){
                  try{
                    var hit=0, detail=[];
                    for(var v=0;v<_verifyEls.length;v++){
                      var okv=_isChecked(_verifyEls[v]);
                      if(okv) hit++;
                      detail.push(_verifyLetters.charAt(v)+":"+(okv?"on":"off"));
                    }
                    var allOk=(hit===_verifyEls.length);
                    ksnLog("web","web.tap.verify",{want:_verifyLetters, hit:hit, need:_verifyEls.length,
                      ok:allOk?1:0, detail:detail.join(",")});
                    if(!allOk){
                      // 页面没认这次点击 —— 明确记一条，别再让 filled 骗人
                      ksnGate("tap_miss",{want:_verifyLetters, hit:hit});
                    }
                  }catch(_){}
                }, (_targets.length*1000)+1200);
              }catch(_){}
              // 把要点的选项**一次性提交**给原生队列。
              // 原生侧（KsnInject.ksnNativeTapQueued）会用 1 秒间隔串行发出，
              // 保证每次都是独立完整手势，不会被页面的点击节流或
              // Android 的事件去抖吃掉。
              //
              // 为什么不在 JS 里自己 setTimeout 排队：
              //   JS 定时器在 WebView 里会被页面导航、后台切换打断，
              //   一旦页面换了，后面的点击就落到新页面上，非常危险。
              //   原生 Handler 队列不受页面生命周期影响。
              for(var tk=0;tk<_targets.length;tk++){
                try{ ksnTap(_targets[tk].el); }catch(_){}
              }
              // 标记「点击队列占用到什么时候」：1 秒一次，最后一个点完再加 600ms 余量。
              // ksnChainNext / homePagerTick 都会看这个，期间绝不翻页。
              try{
                window.__ksnTappingUntil = Date.now() + _targets.length*1000 + 600;
              }catch(_){}
              ksnDiag("multi 提交 "+_targets.length+" 个点击(1s 间隔): "
                      +_targets.map(function(x){return x.letter;}).join(""));
            }
          }
          // 字母没匹配上 → 按选项文字匹配（模型/题库常返回中文原文）
          if(!clicked){
            var target=_normText(ans&&ans.value);
            if(target.length){
              var bi=-1, bl=0, exact=false;
              for(var c2=0;c2<grp.spans.length;c2++){
                var elx=grp.spans[c2];
                // 只取**这个选项自身**的文本。
                // 早先把 parentNode.textContent 也拼进来，而父容器是整道题
                // （含全部选项文字），于是每个 span 都"包含"目标文本，
                // 第一个 span 就命中 → 又变成永远点 A。这里必须排除容器文本。
                var txt=_normText(qOptionText(elx)||"");
                if(!txt) continue;
                if(txt===target){ bi=c2; exact=true; break; }        // 完全相等最优先
                if(txt.indexOf(target)>=0){ if(!exact){ bi=c2; bl=999999; } }
                else if(target.indexOf(txt)>=0 && txt.length>bl && !exact){ bi=c2; bl=txt.length; }
              }
              if(bi>=0 && !_isChecked(grp.spans[bi])){
                try{ ksnTap(grp.spans[bi]); clicked=true; }catch(_){}
              }
            }
          }
          if(clicked){ _handled=true; _filled++; }
          }   // end else（判断题落到这里时走选择题逻辑）
        }
        // 选项处理过了就结束，绝不再掉进「填空」分支去乱填输入框。
        // 注意返回填充数：一处都没点中时必须让调用方知道，否则会误翻页。
        if(_handled) return _filled;
        // 有选项组但一个都没点中（答案不可用 / 对不上）→ 别翻页，也别去填输入框
        return 0;
      }

      if(!_groups.length){

        // 填空/简答：无选项 → 填输入框。
        //
        // BUGFIX(多空填空糊成一坨)：原实现把**所有**答案拼成一个字符串，
        // 再用 document.querySelector(...) 取**第一个**输入框塞进去。
        // querySelector 永远返回第一个元素 → 多空题必然全糊在第 1 空。
        // 真机实测：第 11 题 10 个空，第 1 空里塞着 10 个答案的拼接。
        //
        // 现在按空逐个填，且**数量对不上就不填**（宁可空着，也不糊脏数据）。
        var vals=[];
        for(var fxx=0;fxx<answers.length;fxx++){
          var one=(""+(answers[fxx]&&answers[fxx].value==null?"":answers[fxx].value)).trim();
          if(one) vals.push(one);
        }
        var BOX_SEL='input[type=text],input:not([type]),textarea,[contenteditable="true"],'+
                    '.edui-textarea,.edui-body-container,[class*=answer-input],[class*=fill],[class*=blank],[class*=kong]';
        var boxes=Array.prototype.slice.call(document.querySelectorAll(BOX_SEL))
                          .filter(function(b){ return (b.offsetWidth>0||b.offsetHeight>0); });

        if(vals.length && boxes.length){
          if(boxes.length===vals.length){
            // 空数 == 答案数 → 一一对应（最常见、也最安全的形态）
            for(var bi2=0;bi2<boxes.length;bi2++){
              try{ setNativeValue(boxes[bi2], vals[bi2]); _filled++; }catch(_){} }
            setMsg("填空 "+vals.length+" 空已逐个填入");
            return _filled;
          }
          if(boxes.length===1){
            // 只有一个输入框：整段答案进去（简答题就是这种）
            try{ setNativeValue(boxes[0], vals.join(" ")); _filled++; }catch(_){}
            return _filled;
          }
          if(vals.length===1 && boxes.length>1){
            // ------------------------------------------------------------
            // 一个答案、多个空 —— 这正是用户反馈的「12 题有多个空位，
            // 答案只写在第一个空」。
            //
            // 两种成因，要分开处理：
            //   a) 答案本身是**多段**（模型用换行/分号/|| 分隔了各空）
            //      → 拆开逐空填
            //   b) 答案确实只有一段（模型只答出一个空）
            //      → 那也不能硬塞第一空就算完。填第一空 + 明确报「只覆盖 1/N」，
            //        让人知道后面几空没填，浮层里也看得到。
            // ------------------------------------------------------------
            var parts=splitBlankParts(vals[0]);
            if(parts.length>1 && parts.length<=boxes.length){
              for(var pk=0;pk<parts.length;pk++){
                try{ setNativeValue(boxes[pk], parts[pk]); _filled++; }catch(_){}
              }
              setMsg("填空：答案拆成 "+parts.length+" 段，已填 "+parts.length+"/"+boxes.length+" 空");
              return _filled;
            }
            // 拆不开 → 只填第一空，但把「只填了 1/N」说清楚
            try{ setNativeValue(boxes[0], parts[0]||vals[0]); _filled++; }catch(_){}
            setMsg("填空：只有 1 个答案但有 "+boxes.length+" 空 → 仅填第 1 空");
            return _filled;
          }
          // 空数与答案数都对不上 → 拒绝填写，打日志留痕
          setMsg("空数("+boxes.length+")与答案数("+vals.length+")不匹配 → 跳过，不糊");
          return 0;
        }

        // 简答/论述题专用：学习通这类用的是**懒加载 UEditor(iframe)**，
        // 而且是「点击后才挂载」，主文档里查不到输入框。
        // 这一路只在真的找不到任何可见输入框时才走，作为最后兜底。
        if(vals.length && !boxes.length){
          try{
            var text=vals.join(" ");
            var filled=false;
            var ifs=document.querySelectorAll('iframe');
            for(var fi=0;fi<ifs.length;fi++){
              try{
                var doc=ifs[fi].contentDocument; if(!doc) continue;
                var b=doc.body; if(!b) continue;
                if(b.getAttribute("contenteditable")||doc.designMode==="on"){
                  b.focus(); b.innerHTML=text.replace(/</g,"&lt;");
                  b.dispatchEvent(new Event("input",{bubbles:true}));
                  filled=true; _filled++; break;
                }
                var t2=doc.querySelector('textarea,[contenteditable="true"]');
                if(t2){ setNativeValue(t2,text); filled=true; _filled++; break; }
              }catch(_){ }
            }
            if(!filled) setMsg("简答/填空未找到输入框 (可能是懒加载编辑器)");
          }catch(_){ }
        }
      }
      var items=Array.prototype.slice.call(document.querySelectorAll(".question-item,.exam-question,li.question,[data-type]"));
      for(var i=0;i<items.length;i++){
        var ans=(byQid["q"+i]!=null)?byQid["q"+i]:answers[i];
        if(!ans)continue;
        var val=(""+(ans.value==null?"":ans.value)).trim();
        if(val==="")continue;
        var dt=(items[i].getAttribute&&items[i].getAttribute("data-type"))||"";
        var opts=Array.prototype.slice.call(items[i].querySelectorAll(".option-list li,.answer-item,li[class*=option],.option,.el-radio,.el-checkbox"));
        var isEssay=/简答|论述|名词|填空/i.test(dt) || (opts.length===0 && val.length>8);
        if(isEssay){
          // 填 空/简 答: 加 宽 输 入 框 匹 配 (题 内 联 input / contenteditable / 多 空), 多 空 按 空 格 拆 分 填
          var tas=items[i].querySelectorAll('textarea,[contenteditable=true],input[type=text],input:not([type]),.edui-textarea,[class*=answer],[class*=fill],[class*=blank],[class*=kong]');
          if(tas && tas.length){
            if(val.indexOf(" ")>=0 && tas.length>1){ var parts=val.split(/\s+/); for(var bi=0;bi<tas.length&&bi<parts.length;bi++){ setNativeValue(tas[bi], parts[bi]); _filled++; } }
            else { setNativeValue(tas[0], val); _filled++; }
          }
          continue;
        }
        // 判 断 题: 值 是 对/错 (或 正 确/错 误/√/×) → 点 对 应 的 对 或 错 选 项 (不 走 字 母 匹 配, 免 跳 过)
        if(dt && /判断|对错/i.test(dt)){
          var wantRight=/对|正确|√|true/i.test(val);
          for(var kk=0;kk<opts.length;kk++){ var ot=(opts[kk].textContent||"").trim();
            var optR=/对|正确|√/i.test(ot), optW=/错|错误|×|✗/i.test(ot);
            if(wantRight&&optR){ try{opts[kk].click();}catch(_){} break; }
            if(!wantRight&&optW){ try{opts[kk].click();}catch(_){} break; } }
          continue;
        }
        var letters=val.toUpperCase().replace(/[^A-Z]/g,"");
        for(var k=0;k<opts.length;k++){
          var t=(opts[k].textContent||"").trim();
          var lead=(t.match(/^[A-Za-z]/)||[""])[0].toUpperCase();
          var doC=false;
          if(letters.length){ if(lead && letters.indexOf(lead)>=0)doC=true; }
          else { var optText=t.replace(/^[A-Za-z][.、\s:：]*/,""); if(optText===val||(val.length>=1&&optText.indexOf(val)>=0))doC=true; }
          if(doC){ try{opts[k].click();}catch(_){} }
        }
      }
      setMsg("filled "+_filled+" / "+answers.length);
      // 返回「实际填充成功的处数」：
      // 调用方拿它做翻页门控 —— 原来是只要模型/题库给了答案就翻页，
      // 结果没点中选项的题被直接跳过（用户实测：选项没选就跳下一题）。
      return _filled;
    }catch(e){ setMsg("fill error: "+e); return 0; }
  };

  function buildVisionContent(qs){
    var parts=[];
    var text=batchText(qs);
    // 两种接入模式的内容块类型不一样，混用会被服务端拒掉
    // （实测 responses 端点收到 type:"text" 会报
    //   unknown variant `text`, expected one of `input_text`, `output_text`...）:
    //   chat      → {type:"text"}      + {type:"image_url", image_url:{url:"data:..."}}
    //   responses → {type:"input_text"} + {type:"input_image", image_url:"data:..."}
    var isResp=(CFG&&CFG.mode==="responses");
    parts.push(isResp?{type:"input_text",text:text}:{type:"text",text:text});
    for(var i=0;i<qs.length;i++){ var imgs=qs[i].images||[];
      for(var j=0;j<imgs.length;j++){
        var url=imgs[j];
        var u=url.slice(0,400000);
        parts.push(isResp?{type:"input_image",image_url:u}
                         :{type:"image_url",image_url:{url:u}});
      }
    }
    return parts;
  }

  // 替代 方案: AI 没 答 出 / 没 选 上 也 不 留 空白 (有 选中 就 保 住, 没 就 选 第 一 项) → 交 卷 不 空
  /**
   * 「AI 没答出来也要填满，别留空」兜底。
   *
   * BUGFIX: 原实现判断「有没有选中」用的是 `span[orichoice].checked`，
   * 但学习通的选项选中态根本不是这个 class（orichoice 只是个字母属性，
   * 选中态挂在自身/祖辈的 selected|checked|active 类上）。于是这个条件**永远为真**，
   * 每答完一题就无条件点第一个选项 → 整份作业全选 A（真机实测 3~12 题全 A）。
   *
   * 修复原则：**只有确认真没选中时才兜底**；且模型没给出有效答案时绝不瞎选
   * （宁可不选，也不能把错的 A 交上去）；同页只兜底一次，避免后续 AI 调用把已选答案改掉。
   */
  function ksnStatementSelected(cxC){
    for(var i=0;i<cxC.length;i++){
      var el=cxC[i], hop=0;
      while(el && hop<4){
        var cn=(" "+(el.className||"")+" ").toLowerCase();
        if(/(^|\s)(selected|checked|active|cur|on)(\s|$)/.test(cn)) return true;
        el=el.parentNode; hop++;
      }
    }
    return false;
  }
  /** 兜底填充 —— 已按真机实测**停用盲选第一项**。

   *  为什么不再盲选 A：
   *   1) 学习通的选项选中态无法可靠探测（orichoice 只是字母属性，
   *      选中样式挂在父/祖先节点 class 上，各版本还不一样），检测必然误判"没选中"；
   *   2) 一旦误判就点 A —— 真机实测「作业2 <作业名>」里
   *      单选 3~12 题全被点成 A，而正确答案并不是 A；
   *   3) "空着" vs "全选 A"：全选 A 是确定错误，空着至少不误导。
   *
   *  真正的选项填充由 __ksnAutoFill 的「字母 + 选项文字」双路匹配完成。
   */
  function ksnFallbackFill(){
    try{
      var cxC=document.querySelectorAll("span[orichoice]");
      if(!cxC.length) return;
      if(ksnStatementSelected(cxC)) return;
      setMsg("未匹配到答案 -> 留空(不再盲选A)");
    }catch(e){}
  }

  var answering=false;
  // ---------- 即 时 串 联: 不 等 3s 主 循 环 / 2s 翻 页 tick. 答 完 立 刻 翻 页 + 补 扫 答 → 单 题 总 耗 时 ≈AI 时 间 +1.6s (原 来 5~6s) ----------
  // 最 后 一 题: 自 动 交 开 着 → 0.8s 直 接 链 式 交 卷 (不 等 5s 看 门 狗 / 6s 主 循 环)
  function ksnChainNext(){
    try{
      if(!ksnOn || window.__ksnSubmitted) return;
      // 自动翻页默认关。翻页会把排队中的原生点击打到新页面上，
      // 也会跳过一屏多题里还没答的题。
      if(!autoNextOn()) return;
      // 点击队列还在跑 → 绝不翻页。
      // 原生侧点击是 1 秒一次串行的，多选题要点 3 个就占 3 秒；
      // 如果这期间翻页，剩下的点击会落到新页面的选项上，
      // 把下一题也点乱。等队列排空再翻。
      if(window.__ksnTappingUntil && Date.now() < window.__ksnTappingUntil) return;
      if(!ksnLastAnswerValid) return;          // 答 案 不 有 效 (模 型 错/未 配) → 不 翻 不 交
      if(!pageKind()) return;
      var b=document.querySelector("li.spancard b, .AnswerCard b");
      var cur=0,total=0;
      if(b){ var m=(b.textContent||"").match(/(\d+)\s*\/\s*(\d+)/); if(m){cur=parseInt(m[1]); total=parseInt(m[2]);} }
      if(total>0 && cur>=total){
        loadCfg(function(cfg){ if(cfg&&cfg.auto&&cfg.auto.submit===true){ setTimeout(doSubmit,800); } });
        return;
      }
      setTimeout(function(){
        try{
          // 注 意: 这 里 翻 的 是 「同 一 套 内 的 题 页」, 不 是 「作 业 列 表 里 的 下 一 套」
          // → 不 能 用 work.chain.next (那 个 只 在 下 面 chain 定 时 器 里 点 列 表 入 口 时 打);
          // 翻 页 本 身 由 homePagerTick 的 work.page.next 记 录.
          homePagerTick();                      // 翻 到 下 一 题 (只 在 __ksnAnsPage===cur 且 非 末 题 时 点 Next)
        }catch(_){}
        setTimeout(function(){
          try{
            var qs=scan();
            var key=pageKind()+"|"+qs.map(function(q){return q.idx+":"+(q.stem||"").length;}).join(",");
            if(key!="" && key!==answeredKey){ answeredKey=key; doScan(); doAI(); }   // 新 题 出 来 → 立 刻 答 (与 主 循 环 共 用 answeredKey 去 重, 不 会 重 答)
          }catch(_){}
        },1000);
      },600);
    }catch(_){}
  }
  function doAI(){
    if(answering) return;
    if(!lastQuestions.length) doScan();
    if(!lastQuestions.length){ setMsg("no questions"); ksnGate("scan_zero"); return; }
    var _sid=ksnSessionId(); if(_sid!==ksnSession.id){ ksnResetSession(); ksnSession.id=_sid; }  // 换 作 业/考 试 → 新 对 话
    answering=true;
    setMsg("AI answering (native Agnes, "+lastQuestions.length+" q)…");
    // 一 轮 答 题 的 汇 总 埋 点: 从 doAI 入 口 到 finished() 收 尾, 只 记 计 数 与 耗 时 (不 含 题 干/答 案)
    // 注 意: 文 档 §3.2 的 web.answer.round 还 有 一 个 `hit` 字 段 (题 库 命 中 数),
    // 但 那 个 值 只 在 native (KsnAgnes.java) 里 有, JS 侧 拿 不 到。
    // 硬 填 0 会 被 误 读 成 「题 库 一 次 都 没 命 中」, 比 不 打 更 糟 → 这 里 **不打 hit**（宁缺毋假）.
    var _round={t0:Date.now(), scanned:lastQuestions.length, filled:0, model:"native", done:false, fillSeen:ksnLastFillN};
    var _roundDone=function(){
      try{
        if(_round.done) return; _round.done=true;
        // filled 取「本轮开始时的值 → 现在的值」里更可信的那个:
        //   · 本轮内若 fillAnswers 真的跑过, ksnLastFillN 会变, 取现值正确
        //   · 若本轮早退(含图无视觉模型等)没跑过 fillAnswers, 现值可能是**上一轮留下的**,
        //     此时取快照更诚实, 避免把上一轮的填充数算到这一轮头上
        var nv=(typeof ksnLastFillN==="number")?ksnLastFillN:0;
        _round.filled=(nv!==_round.fillSeen)?nv:_round.fillSeen;
        ksnLog("web","web.answer.round",{n:_round.scanned, scanned:_round.scanned, filled:_round.filled,
          model:(""+_round.model).slice(0,16), ms:Date.now()-_round.t0});
      }catch(_){}
    };
    var finished=function(){ answering=false; _roundDone(); };
    var _hasImg=lastQuestions.some(function(q){return q.images&&q.images.length;});
    // 纯文本题 → native Agnes 最快 (0.6s/批); 带图题 → 走 视觉 路径 (下面 fetch, 受「支持视觉」开关 门控)
    if(!_hasImg && BRIDGE && typeof BRIDGE.ksnAnswer==="function"){
      try{
        var r = BRIDGE.ksnAnswer(ksnContextPrefix()+batchText(lastQuestions));
        var handle=function(res){
          // 先把引擎给的答案摆到浮层上：答不准时人可以照着点，不用翻 logcat
          try{ ksnShowAnswers(_ovExtract(res), "模型/题库返回", res); }catch(_){}
          var msg = fillAnswers(res);
          // 把「填了几处」也补到浮层上，人能立刻判断这页到底自动填成功没有
          try{ ksnShowAnswers(_ovExtract(res), msg, res); }catch(_){}
          ksnRememberQA(res);
          dumpToBackend("answers", {questions:batchText(lastQuestions), answerResult:msg, raw:res});
          setMsg(msg+" (native Agnes ✓)");
          ksnFallbackFill();
          if(ksnLastAnswerValid) window.__ksnAnsPage=curPageNum();   // 只 有 真 答 案 才 标 记 当 页 已 答 (翻页门控); 模 型 错 误 → 不 翻 不 交
          finished();
          ksnChainNext();   // 即 时 串 联: 0.6s 后 翻 页 + 1s 补 扫 答 (末 题 0.8s 链 式 交 卷)
        };
        if(r && typeof r.then==="function"){ r.then(handle); }   // 二 路 桥 (ksnmsg) 异 步
        else { handle(r); return; }                              // JSI 同 步 (120)
      }catch(e){ setMsg("native error:"+e); ksnGate("model_err",{src:"native"}); }
    }
    // 带图题：**优先走原生视觉通路**（BRIDGE.ksnAnswerImage），不要一上来就用 JS fetch。
    //
    // BUGFIX（真机实测 2026-12-09）：原来带图题的判断是
    //   `if(!_hasImg && BRIDGE)` → 有图就跳过原生，loadCfg 里直接 fetch。
    // 而那个 fetch 是**页面上下文发起的跨域请求**：页面在 mooc1-api.chaoxing.com，
    // API 在 api.deepseek.com，被 CORS 拦掉是必然的（实测 .catch 立刻进，
    // 日志里只有 `web.gate model_err src=fetch`，ms≈1000，且 model.call 全程 0 次
    // —— 说明原生一次都没被调用过）。结果就是：**只要题目带图，整份作业一道都不答**。
    //
    // 原生侧本来就有完整视觉能力（KsnAgnes.answerImage → askWithImage，
    // 走 OkHttp/HttpURLConnection，不受页面 CORS 约束），桥上也早就暴露了
    // ksnAnswerImage（app.js:46 有 shim，但**从来没被调用过**）。
    // 这里把它接上：有图时先问原生，原生拿不到答案再退回 fetch。
    var visionNativeTried=false;
    if(_hasImg && BRIDGE && typeof BRIDGE.ksnAnswerImage==="function"){
      try{
        // 原生只需要一张代表图 + 文本；多图时取第一个非空的（askWithImage 单图）。
        // 截图兜底仍由原生侧负责（KsnInject.shotB64），这里不重复截图。
        //
        // **必须剥掉 data URL 前缀**：imgDataURLs 产出的是完整 data URL
        // （`data:image/jpeg;base64,/9j/...`，见 imgDataURLs:537/541），
        // 而 askWithImage 自己会拼 `"data:image/png;base64,"+b64`（KsnAgnes:613/619）。
        // 直接把整串传过去会变成
        //   data:image/png;base64,data:image/jpeg;base64,/9j/...
        // 服务端必然拒掉。这里只取逗号之后的纯 base64。
        var oneImg="";
        for(var _qi=0;_qi<lastQuestions.length && !oneImg;_qi++){
          var _im=lastQuestions[_qi].images||[];
          for(var _ij=0;_ij<_im.length;_ij++){
            if(_im[_ij]){
              var _s=(""+_im[_ij]);
              // 远程 URL（跨域图 canvas 污染 → imgDataURLs:543 退回了原 src）
              // 不能当 base64 用：原生会拼成 data:image/png;base64,https://... 直接废掉。
              // 这种跳过，让原生走截图兜底（它自己会截整页）。
              if(/^https?:/i.test(_s)) continue;
              var _c=_s.indexOf(",");
              var _b=(_s.indexOf("base64")>=0 && _c>0)? _s.slice(_c+1) : _s;
              if(_b && _b.length>64) oneImg=_b;
              break;
            }
          }
        }
        visionNativeTried=true;
        var vr=BRIDGE.ksnAnswerImage(ksnContextPrefix()+batchText(lastQuestions), oneImg);
        var vhandle=function(res){
          try{ ksnShowAnswers(_ovExtract(res), "原生视觉返回", res); }catch(_){}
          var msg=fillAnswers(res);
          try{ ksnShowAnswers(_ovExtract(res), msg, res); }catch(_){}
          ksnRememberQA(res);
          dumpToBackend("answers", {questions:batchText(lastQuestions), answerResult:msg, raw:res});
          setMsg(msg+" (native vision ✓)");
          if(ksnLastAnswerValid){
            window.__ksnAnsPage=curPageNum();
            finished();
            ksnChainNext();
          }else{
            // 原生视觉也没答出（未配视觉模型 / 图读不出 / 模型回错）：
            // 交给下面 loadCfg 的 fetch 兜底再试一次，**不再**在这里 finished()，
            // 否则会把后面的兜底路径一起掐死。
            setMsg("原生视觉未答出, 转 fetch 兜底");
          }
        };
        if(vr && typeof vr.then==="function"){ vr.then(vhandle); }
        else { vhandle(vr); return; }
      }catch(e){ setMsg("native vision error:"+e); ksnGate("model_err",{src:"native_img"}); }
    }
    loadCfg(function(cfg){
      var hasImg=lastQuestions.some(function(q){return q.images&&q.images.length;});
      // 图/公 式 题 (选 项 是 图 片, 文 本 读 不 出): 必 须 走 视 觉. 视 觉 模 型 优 先 visionModel, 「支 持 视 觉」 开 则 主 模 型 兼 容;
      // 两 者 都 没 配 → 不 瞎 选: 不 填 写 / 不 自 动 交 / 不 翻 页, 提 示 去 配 视 觉 模 型
      var visionModelEff = (cfg.visionModel && cfg.visionModel.length)? cfg.visionModel : (cfg.vision? cfg.model : "");
      if(hasImg && !visionModelEff){
        ksnLastAnswerValid=false;
        setMsg("此题含公式/图片选项: 未配视觉模型 → 不填写 (防答错). KSN 设置里配好「视觉模型」");
        dumpToBackend("answers",{questions:batchText(lastQuestions),answerResult:"skip: 含图无视觉模型"});
        try{ if(BRIDGE&&BRIDGE.ksnNotify){ BRIDGE.ksnNotify("KSN: 视觉模型未配","题含公式/图片, 要答对请在 KSN 设置配好视觉模型"); } }catch(_){}
        finished(); return;
      }
      var hasImgNow=hasImg;
      // 原生视觉刚刚已经答出并 finished() 了，这里不该再发一次 fetch：
      // finished() 已经把 answering 置回 false、本轮也记过账，
      // 再发一次只会多耗一次 API 额度、并在同一页重复点选。
      // （原生没答出的情况不会置 __ksnAnsPage，所以这里用它判断「已答完」最容易。）
      if(hasImgNow && visionNativeTried && ksnLastAnswerValid
         && window.__ksnAnsPage===curPageNum()){ return; }
      function startFetch(fUserMsg, fUseModel, fCfg){
        try{ _round.model=(fUseModel?"model":""); }catch(_){}
        var msgs=[{role:"system",content:fCfg.systemPrompt||DEFAULTCFG.systemPrompt},{role:"user",content:fUserMsg}];
        var reasonEff=(fCfg.deepThink&&fCfg.reasoning&&fCfg.reasoning!=="none")?fCfg.reasoning:(fCfg.deepThink?"high":"none");
        var isResp=(fCfg.mode==="responses");
        var ep=(fCfg.endpoint||"").replace(/\/+$/,"");
        if(isResp){ if(!/\/responses$/.test(ep)) ep=ep.replace(/\/(chat\/)?completions$/,"")+"/responses"; }
        else{ if(!/\/(chat\/)?completions$/.test(ep)) ep=ep+"/chat/completions"; }
        var temp=(typeof fCfg.temperature==="number"?fCfg.temperature:0);
        var mx=(fCfg.maxTokens&&fCfg.maxTokens>0)?fCfg.maxTokens:4096;
        var bodyObj=isResp?{model:fUseModel,input:msgs,temperature:temp,max_output_tokens:mx,reasoning:{effort:reasonEff}}
                          :{model:fUseModel,messages:msgs,temperature:temp,max_tokens:mx,reasoning_effort:reasonEff};
        fetch(ep,{method:"POST",headers:{"Content-Type":"application/json","Authorization":"Bearer "+fCfg.apiKey},
          body:JSON.stringify(bodyObj)})
          .then(function(r){return r.json();})
          .then(function(d){
            var content;
            if(isResp){ content=(d&&d.output_text)||ksnResponsesText(d)||JSON.stringify(d); }
            else{ content=(d&&d.choices&&d.choices[0]&&d.choices[0].message&&d.choices[0].content)||JSON.stringify(d); }
            var ans=tryParseAnswers(content);
            if(ans&&ans.length && !isErrResp(content)){ var _n3=window.__ksnAutoFill(ans); _n3=(typeof _n3==="number")?_n3:0; ksnLastAnswerValid=(_n3>0); ksnLastFillN=_n3; if(_n3>0) window.__ksnAnsPage=curPageNum(); else ksnGate("fill_zero",{n:ans.length}); if(rawDumpOn()) dumpToBackend("answers",{questions:batchText(lastQuestions),answerResult:"filled "+_n3+"/"+ans.length+" (fetch)",raw:content}); }
            else { ksnLastAnswerValid=false; if(rawDumpOn()) dumpToBackend("answers",{questions:batchText(lastQuestions),answerResult:"raw-fetched/err",raw:content});
              if(!isErrResp(content) && !hasImgNow){ ksnFallbackFill(); }
              else if(hasImgNow){ setMsg("视觉未答出 → 不填写 (图题不瞎选)"); }
              else { setMsg("AI 未回答 (fetch)"); } }
            finished();
            ksnChainNext();
          })
          .catch(function(e){ setMsg("fetch blocked("+e+")"); ksnGate("model_err",{src:"fetch"}); finished(); });
      }
      var sendImg = hasImg;   // 有 图 且 有 视 觉 → 发 图; 纯 文 本 → 原 路 径
      var userMsg, useModel;
      if(sendImg){
        userMsg = buildVisionContent(lastQuestions);
        useModel = visionModelEff || cfg.model;
        // 截 图 兜 底: 元 素 抓 图 漏 了 (公 式 非 <img>) → 附 一 张 整 页 截 图 (ksnShot 同 步 或 异 步 都 行)
        var shotReady=function(b64){
          // 内容块类型要跟接入模式一致，否则 /responses 会拒掉 type:"image_url"
          if(b64){ userMsg.push(cfg.mode==="responses"
            ? {type:"input_image",image_url:"data:image/png;base64,"+b64}
            : {type:"image_url",image_url:{url:"data:image/png;base64,"+b64}}); }
          startFetch(userMsg, useModel, cfg);
        };
        try{
          if(BRIDGE&&typeof BRIDGE.ksnShot==="function"){ var shot=BRIDGE.ksnShot();
            if(shot&&typeof shot.then==="function"){ shot.then(shotReady).catch(function(){ shotReady(""); }); }
            else { shotReady(shot||""); }
          } else { shotReady(""); }
        }catch(_){ shotReady(""); }
        return;
      }
      userMsg = ksnContextPrefix()+batchText(lastQuestions);
      useModel = cfg.model;
      startFetch(userMsg, useModel, cfg);
    });
  }
  // AI Responses 响 应 提 取 文 本: output[].content[].text / output[].text
  function ksnResponsesText(d){
    try{ if(d&&d.output){ var out=d.output, sb="";
      for(var i=0;i<out.length;i++){ var it=out[i];
        if(it&&it.content){ for(var j=0;j<it.content.length;j++){ var p=it.content[j]; if(p&&p.text) sb+=p.text; } }
        else if(it&&it.text) sb+=it.text; }
      return sb; } }catch(e){}
    return "";
  }

  // ---------- v3.1: 自动提交 + 过期强制 ----------
  function findSubmitBtn(){
    var btns = Array.prototype.slice.call(document.querySelectorAll("a,button,span,div,li,p,em,strong,i"),0);
    for(var i=0;i<btns.length;i++){
      var el=btns[i]; if(!el) continue;
      var t=(el.textContent||"").trim();
      if(!/^(提交|提交试卷|交卷|完成答题|保存并提交|确认提交|提交答案|submit|交\s*卷)$/i.test(t)) continue;
      var r=el.getBoundingClientRect();
      if(r.width<20||r.height<16||r.width>320||r.height>120) continue;
      if(el.offsetParent===null) continue;
      return el;
    }
    return null;
  }
  function unlockButtons(){
    var btns = Array.prototype.slice.call(document.querySelectorAll("a,button,span,div,li,p,em,strong,i"),0);
    for(var j=0;j<btns.length;j++){
      var b=btns[j]; if(!b) continue;
      var bt=(b.textContent||"").trim();
      if(/^(开始|继续|开始考试|继续考试|开始作答|继续作答|提交|交卷|完成|确认|确定)$/.test(bt)){
        if(b.disabled) b.disabled=false;
        var cls=b.className||"";
        if(/disabled|is-disabled/.test(cls)) b.className=String(cls).replace(/disabled|is-disabled/g,"");
      }
    }
  }
  var submitAttempted=false;
  function doSubmit(){
    // forceAfterDeadline: 即使页面显示 已提交/已完成/已过期 也继续点提交 (用户 2026-11-13 要求)
    var body=(document.body&&document.body.innerText||"").slice(0,3000);
    var deadlinePassed=/已提交|提交成功|已完成|已交卷|已过期|已截止|超过.*时间/.test(body);
    // 提 交 埋 点: 按 当 前 页 型 分 到 work.* / exam.* 主 轴
    var sk="work"; try{ if(pageKind()==="exam") sk="exam"; }catch(_){}
    if(submitAttempted && deadlinePassed){ setMsg("submit already done or page shows finished"); return; }
    unlockButtons();
    var btn=findSubmitBtn();
    if(btn){
      // 健 壮 点 击 (真 实 事 件 序 列 + .click 兜 底): 学 习通 按 钮 可 能 只 认 touch/父 级 监 听
      try{
        (function(){ var rc=btn.getBoundingClientRect(); var cx=rc.left+rc.width/2, cy=rc.top+rc.height/2;
          var mo={bubbles:true,cancelable:true,view:window,button:0,clientX:cx,clientY:cy,screenX:cx,screenY:cy,pageX:cx,pageY:cy};
          try{ btn.dispatchEvent(new TouchEvent('touchstart', Object.assign({bubbles:true,cancelable:true,touches:[],targetTouches:[],changedTouches:[]},mo)));
               btn.dispatchEvent(new TouchEvent('touchend', Object.assign({bubbles:true,cancelable:true,changedTouches:[]},mo))); }catch(_){}
          btn.dispatchEvent(new MouseEvent('mousedown',mo)); btn.dispatchEvent(new MouseEvent('mouseup',mo)); btn.dispatchEvent(new MouseEvent('click',mo));
        })();
      }catch(_){}
      try{ btn.click(); }catch(_){}
      submitAttempted=true;
      setMsg("submit clicked"+(deadlinePassed?" (after-deadline force)":""));
      ksnLog(sk,sk+".submit.attempt",{reason:(deadlinePassed?"after_deadline":"normal")});
      if(rawDumpOn()) dumpToBackend("submit", {deadlinePassed:deadlinePassed, url:ksnHere()});
      // 确 认 提 交 弹 窗: 学 习通 的 弹 窗 按 钮 无 inline onclick, 单 一 .click() 点 不 动 →
      // 用 真 实 事 件 序 列 (touch/mouse/click) 健 壮 点 击, 并 在 8s 内 重 试 多 次 (弹 窗 出 现 有 延 迟)
      function robustClick(el){
        try{ var rc=el.getBoundingClientRect(); var cx=rc.left+rc.width/2, cy=rc.top+rc.height/2;
          var mo={bubbles:true,cancelable:true,view:window,button:0,clientX:cx,clientY:cy,screenX:cx,screenY:cy,pageX:cx,pageY:cy};
          try{ el.dispatchEvent(new TouchEvent('touchstart', Object.assign({bubbles:true,cancelable:true,touches:[],targetTouches:[],changedTouches:[]},mo))); }catch(_){}
          try{ el.dispatchEvent(new TouchEvent('touchend', Object.assign({bubbles:true,cancelable:true,changedTouches:[]},mo))); }catch(_){}
          el.dispatchEvent(new MouseEvent('mousedown',mo)); el.dispatchEvent(new MouseEvent('mouseup',mo)); el.dispatchEvent(new MouseEvent('click',mo));
        }catch(_){}
        try{ el.click(); }catch(_){}
      }
      function confirmModal(){
        var el=document.querySelector(".el-dialog__wrapper .el-button--primary, .el-message-box__btns .el-button--primary, .el-dialog .el-button--primary");
        if(el){ robustClick(el); setMsg("submit confirmed"); return true; }
        var cancel=null, all=document.querySelectorAll("a,button,span,div,li,p,em,strong,i");
        for(var i=0;i<all.length;i++){ var tt=(all[i].textContent||"").trim(); if(/^(Cancel|取消|取\s*消)$/i.test(tt)&&all[i].offsetParent!==null){ cancel=all[i]; break; } }
        if(cancel){
          var layer=cancel.parentElement;
          for(var d=0;layer&&d<7;d++){
            var bb=layer.querySelectorAll("a,button,span,div,li,p,em,strong,i"); var cand=null;
            for(var j=0;j<bb.length;j++){ var ct=(bb[j].textContent||"").trim(); if(/^(Submit|提交|提\s*交|确认|确\s*认|确定|交\s*卷)$/i.test(ct)&&bb[j].offsetParent!==null&&bb[j]!==cancel){ cand=bb[j]; } }
            if(cand){
              // 学 习通 弹 窗 确 认 钮 常 挂 在 父 span (msg-content-leftNew) 上 → 连 父 级 一 起 点, 健 壮 事 件
              robustClick(cand); if(cand.parentElement){ robustClick(cand.parentElement); }
              setMsg("submit confirmed (modal)"); return true;
            }
            layer=layer.parentElement;
          }
        }
        return false;
      }
      var tries=0;
      var t=safeInterval(function(){
        tries++;
        var done=confirmModal();
        if(done || tries>=5){ clearInterval(t); }
      },1600,"submit.confirm");   // 1.6s × 5 ≈ 8s 内 重 试, 直 到 弹 窗 出 现 且 点 成
    } else {
      setMsg("no submit button found"+(deadlinePassed?" (after-deadline, nothing to click)":""));
      ksnGate("submit_watch",{phase:"no_btn"});
    }
  }

  // ---------- 隐藏手势: 长按左上角 48px 内 800ms → 一键作答 + 提交 ----------
  (function(){
    var downAt=0, id=null, moving=false;
    function inZone(x,y){ return x<48 && y<48; }
    document.addEventListener("touchstart",function(e){
      if(!e.touches||!e.touches[0])return;
      var t=e.touches[0];
      if(inZone(t.clientX,t.clientY)){
        moving=false; downAt=Date.now();
        id=setTimeout(function(){ doAI(); setTimeout(doSubmit,4000); },800);
      }
    },{capture:true,passive:true});
    document.addEventListener("touchmove",function(e){
      if(id===null)return;
      var t=e.touches[0]; if(!t)return;
      if(!inZone(t.clientX,t.clientY)){ moving=true; clearTimeout(id); id=null; }
    },{capture:true,passive:true});
    function end(){ if(id!==null){ clearTimeout(id); id=null; } }
    document.addEventListener("touchend",end,{capture:true,passive:true});
    document.addEventListener("touchcancel",end,{capture:true,passive:true});
    var mId=null;
    document.addEventListener("mousedown",function(e){
      if(e.clientX<48&&e.clientY<48){ mId=setTimeout(function(){doAI(); setTimeout(doSubmit,4000); mId=null;},800); }
    },{capture:true});
    document.addEventListener("mouseup",function(){ if(mId!==null){clearTimeout(mId);mId=null;} },{capture:true});
  })();

  // ---------- 自动识别答题页: 扫+答+自动提交 (隐蔽) ----------
  // 面板分科开关: 考试 / 作业 / 随堂 各自独立; 自动交 单独控
  function pageKind(){
    var h=location.href;
    var k=_pageKindRaw(h);
    if(k) ksnPageKindNote(k);   // page.kind: 同 页 同 轮 只 记 一 次
    return k;
  }
  function _pageKindRaw(h){
    if(/activequiz|stuActive|随堂/i.test(h)) return "quiz";
    if(/work\/(dowork|task|phone)|workdo|answerQuestion|doHomeWork/i.test(h)) return "work";
    if(/exam\/(do|test)|onlineexam|examin|examdo|exam-ans/i.test(h)) return "exam";
    if(/question-item|exam-question|ans-cc|timuStyle/.test(document.body&&document.body.innerHTML||"")) return "quiz";
    return null;
  }
  var answeredKey="";
  var _diagTicks=0;
  // 主循环异常限频用（见下面 catch 里的说明）
  var _loopErrMsg="", _loopErrAt=0;
  // 心跳自己的计数器。
  // **不能**复用 _diagTicks: 那个变量被主循环的 4 个分支和心跳自己共 5 处 ++,
  // 取模 30 得到的是「所有消费者的总增量」, 实测约 18s 一条且间隔抖动,
  // 达不到「30 tick 一条」的要求。单独计数才是真的 30s。
  var _hbTicks=0;
  // 心跳：最原始的存在证明。
  // 不依赖 pageKind / ksnOn / CFG，只要脚本活着就会打。
  // 用来区分「脚本没跑」「跑了但被门控挡住」这两种完全不同的故障。
  // 降到每 30 tick（30s）一条：5s 一条会把日志文件刷爆。
  try{
    safeInterval(function(){
      _hbTicks++;
      if(_hbTicks % 30 !== 1) return;
      var pk="-"; try{ pk=(""+(typeof pageKind==="function"?(""+pageKind()):"-")); }catch(_){}
      // 心 跳 → 走 web.diag (文 档 §3.2 有 的 事 件; 不 自 造 web.heartbeat).
      // 只 记 状 态 位, 不 含 题 干/URL query.
      ksnLog("web","web.diag",{why:"heartbeat", on:ksnOn?1:0, bridge:(BRIDGE?1:0), kind:pk.slice(0,16), url_host:(""+(location.hostname||"")).slice(0,60)});
      var hb="HEART on="+ksnOn+" bridge="+(BRIDGE?1:0)+" pk="+pk+" u="+(""+(location.hostname||"")).slice(0,20);
      try{ if(log) log("[KSN] "+hb); }catch(_){}
      // logcat 旁路保留 (不含题干/答案, 只有状态位), 不受 logRawDump 影响
      if(BRIDGE && typeof BRIDGE.ksnDump==="function"){ try{ BRIDGE.ksnDump(hb); }catch(_){} }
    },1000,"heartbeat");
  }catch(_){}

  safeInterval(function(){
    if(!ksnOn){
      // 每 5 秒说一次「我还关着」，否则页面看起来在空转
      if((_diagTicks++ % 5)===0){ ksnDiag("loop: ksnOn=false, 等原生放行"); ksnGate("ksnOn_false"); }
      return;
    }
    if(window.__ksnSubmitted){ ksnGate("already_submitted"); return; }   // 已 交 卷 → 不 再 扫 题/重 答/重 提 交
    var kind=pageKind();
    if(!kind){ ksnGate("page_kind_null"); if((_diagTicks++ % 5)===0) ksnDiag("loop: pageKind=null"); return; }
    ksnPageKindNote(kind);
    if(!autoGate(kind)){ ksnGate("auto_gate_off",{kind:kind}); if((_diagTicks++ % 5)===0) ksnDiag("loop: autoGate("+kind+")=false"); return; }
    {
      try{
      applyDateOverride();
      var qs=scan();
      var key=kind+"|"+qs.map(function(q){return q.idx+":"+(q.stem||"").length;}).join(",");
      // 诊断：把扫到的题数和指纹打出来。
      // 「扫到 0 题」和「扫到题但答案填不进去」是两种完全不同的故障，
      // 之前没有这条日志，两者在 logcat 里长得一模一样。
      if(qs.length===0) ksnGate("scan_zero",{kind:kind});
      if((_diagTicks++ % 3)===0) ksnDiag("loop: scanned="+qs.length+" len="+(qs[0]?qs[0].stem.length:0)+" type="+(qs[0]?qs[0].type:"-"));
      if(key!=="" && key!==answeredKey){
        answeredKey=key;
        doScan();
        doAI();
        // 面板 自动交 开: 回填后自动提交 (含过期强制)
        if(autoGate("exam") || autoGate("work") || autoGate("quiz")){
          // 自动交 由 submit 开关控
          loadCfg(function(cfg){
            var autoOn=cfg && cfg.auto && cfg.auto.submit===true;   // 自 动 交 卷 默 认 关, 仅 当 用 户 显 式 打 开
            if(!autoOn) ksnGate("submit_watch");
            if(autoOn && ksnLastAnswerValid){   // 模 型 报 错/未 配 → 不 误 交 坏 卷; 无 提 交 按 钮(非 最 后 一 页) → 不 交, 等 最 后 一 页 的 tick 再 排
              if(findSubmitBtn()) setTimeout(doSubmit, 6000);
            }
          });
        }
      }
      }catch(e){
        // 主循环原来是裸的，任何异常都会被 setInterval 静默吞掉，
        // 表现就是「引擎完全不动作、日志里一条都没有」。这里必须留痕。
        //
        // **必须限频**: 这个 catch 在 1.5s 循环里。如果异常是持续性的
        // (DOM 结构变了 / 某个方法不存在 / 引擎被宿主删了), 不限频就是
        // 40 条/分 → 2400 条/小时, 正好把日志刷爆 —— 而这恰恰是本任务要避免的。
        // 做法: 同一个 err 文本 30s 内只记一次; 用 _loopErrSeen 记住上次的内容与时间。
        try{
          var _em=(""+(e&&e.message?e.message:e)).slice(0,160);
          var _now=Date.now();
          if(_em!==_loopErrMsg || _now-_loopErrAt>30000){
            _loopErrMsg=_em; _loopErrAt=_now;
            ksnLog("web","web.err",{n:_diagTicks, err:_em});
          }
        }catch(_){}
        ksnDiag("loop EXCEPTION: "+(e&&e.message?e.message:e));
      }
    }
  },1500,"main.loop");   // 1.5s 主 循 环 (原 3s): 开 页 后 第 一 题 也 快 答; 串 联 已 加 速, 主 循 环 只 做 兜 底 去 重

  // ---------- 自动 交 卷 看 门 狗: 答 完 (ksnLastAnswerValid) 但 主 循 环 那 一 帧 没 找 到 提 交 按 钮
  //              (交 卷 按 钮 常 在 答 完 1~2s 后 才 出 现 于 DOM) → 每 5s 看 一 眼, 按 钮 出 现 即 排 6s 提 交;
  //              带 页 面 校 验 (翻页 后 不 误 交 半 卷), submitAttempted/__ksnSubmitted 去 重 ----------
  var ksnSubmitWatchOn=false;
  safeInterval(function(){
    if(!ksnOn || submitAttempted || window.__ksnSubmitted){ ksnGate("submit_watch"); return; }
    if(!ksnLastAnswerValid){ ksnGate("not_valid"); return; }
    var kind=pageKind(); if(!kind) return;
    loadCfg(function(cfg){
      if(!cfg || !cfg.auto || cfg.auto.submit!==true){ ksnGate("submit_watch"); return; }
      if(!autoGate(kind) || ksnSubmitWatchOn || submitAttempted) return;
      if(!findSubmitBtn()) return;
      ksnSubmitWatchOn=true;
      var k=answeredKey;
      setTimeout(function(){
        ksnSubmitWatchOn=false;
        if(!submitAttempted && !window.__ksnSubmitted && answeredKey===k && findSubmitBtn()){
          netLog("autosubmit","看门狗: 答完且提交按钮已出现 → 提交");
          doSubmit();
        }
      }, 6000);
    });
  }, 5000, "submit.watch");

  // ---------- 交 卷 后 卡 spinner 恢 复 (两 级):
  //   触 发 条 件(答 题 页): ① KSN 交 卷 XHR 成 功 12s 没 到 结 果 页 ② 手 动 点 了 提 交/交 卷/确 认 15s 没 到 结 果 页
  //                          ③ 无 论 点 没 点: 答 题 页 上 全 屏/底 部 遮 罩 (mask/loading/spin) 连 续 存 活 25s
  //   一 级: 先 把 遮 罩 隐 掉 → 右 滑 返 回/点 击 立 刻 解 锁 (不 用 等 重 载); 二 级: 8s 后 还 没 到 结 果 页 → 重 载 (计 数 封 顶 2 次) ----------
  var ksnReloadDone=false, ksnUnblockedAt=0, ksnMaskSince=0;
  function ksnScanMasks(hide){
    var n=0;
    var cands=document.querySelectorAll("div,section");
    var lim=Math.min(cands.length,4000);
    for(var i=0;i<lim;i++){ var el=cands[i];
      var cn=(""+(el.className||"")).toLowerCase();
      if(!/wmask|mask|loading|spinner|spin/.test(cn)) continue;
      var r=el.getBoundingClientRect();
      if(r.width<window.innerWidth*0.6 || r.height<window.innerHeight*0.15) continue;   // 只 动 全 屏/宽 条 遮 罩
      if(getComputedStyle(el).display==="none") continue;
      if(hide){ el.style.display="none"; n++; } else { n++; }
    }
    return n;
  }
  // 手 动 提 交 追 踪: 在 答 题 页 上 点 了 「提 交/交 卷/确 认」 一 系 按 钮 → 记 时 间 戳
  document.addEventListener("click",function(e){
    try{ var t=((e.target&&e.target.textContent)||"").trim().replace(/\s+/g,"");
      if(pageKind() && /^(提交|交卷|提交答案|保存并提交|完成答题|确认|确定|Submit)$/.test(t.slice(0,6))){ window.__ksnSubmitClickedAt=Date.now(); }
    }catch(_){}
  },true);
  safeInterval(function(){
    if(ksnReloadDone) return;
    var kind=pageKind(); if(!kind) return;
    var txt=(document.body&&document.body.innerText||"");
    var reachedResult=/正确答案|已完成|已交卷|提交成功|成绩|得分/i.test(txt);
    if(reachedResult){
      ksnMaskSince=0; ksnUnblockedAt=0;
      // 交 卷 完 成 自 动 后 退: 到 结 果/评 阅 页 且 开 了 autoBack → 8s 后 退 一 层 (回 学 习通 列 表), 免 手 动 找 退 出/卡 死
      if(!window.__ksnAutoBackDone && (window.__ksnSubmitted||window.__ksnSubmitClickedAt)){
        loadCfg(function(cb){
          if(cb && cb.autoBack && !window.__ksnAutoBackDone){
            window.__ksnAutoBackDone=1;
            netLog("autoback","到结果页 · autoBack 开 → 8s 后自动后退一层");
            setTimeout(function(){ if(BRIDGE&&typeof BRIDGE.ksnBack==="function"){ try{ BRIDGE.ksnBack(); }catch(_){} } }, 8000);
          }
        });
      }
      return;
    }
    var sub=!!window.__ksnSubmitted, clk=!!window.__ksnSubmitClickedAt;
    var now=Date.now(), fire=false, why="";
    if(sub && now-(window.__ksnSubmittedAt||0)>=12000){ fire=true; why="KSN 交卷成功 12s 未到结果页"; }
    else if(clk && now-window.__ksnSubmitClickedAt>=15000){ fire=true; why="手动点提交 15s 未到结果页"; }
    else if(!sub && !clk){   // 无 点 击 也 检: 遮 罩 连 续 存 活 25s → 只 解 锁, 不 重 载 (防 误 伤 正 常 答 题)
      if(ksnScanMasks(false)>0){
        if(!ksnMaskSince){ ksnMaskSince=now; }
        else if(now-ksnMaskSince>=25000 && !window.__ksnMaskCleared){
          var k=ksnScanMasks(true); window.__ksnMaskCleared=1; ksnMaskSince=0;
          netLog("recovery","遮罩/spinner 连续 25s+ (无提交点击) → 只隐掉 "+k+" 个遮罩解锁手势, 不重载");
          return;
        }
      } else { ksnMaskSince=0; window.__ksnMaskCleared=0; }
      return;
    }
    if(fire && !ksnUnblockedAt){
      var k=ksnScanMasks(true);
      ksnUnblockedAt=now; ksnMaskSince=0;
      netLog("recovery",why+" → 第一级: 隐掉 "+k+" 个遮罩, 右滑/点击已解锁; 8s 仍没到结果页才重载");
      return;   // 本 轮 只 解 锁, 等 下 一 轮 二 级
    }
    if(ksnUnblockedAt && now-ksnUnblockedAt>=8000 && !reachedResult){
      var n=0; try{n=parseInt((sessionStorage.getItem("ksnRelN")||"0"),10)||0;}catch(_){}
      if(n<2){
        try{sessionStorage.setItem("ksnRelN",String(n+1));}catch(_){}
        ksnReloadDone=true;
        netLog("recovery","解锁后仍未到结果页 → 第 "+(n+1)+" 次重载清转圈");
        try{ location.reload(); }catch(_){}
      } else { ksnReloadDone=true; netLog("recovery","已重载 2 次仍未到结果页, 停手不再重载 (遮罩已解锁, 可手动操作)"); }
    }
  },3000,"mask.recover");

  // ---------- 健 壮 点 击 (真 实 事 件 序 列 + 父 级 兜 底): 学 习通 按 钮 常 无 inline onclick, 单 一 .click() 点 不 动 ----------
  function ksnRobustClick(el){
    if(!el) return;
    var ok=0, w=0, h=0;
    try{
      var rc=el.getBoundingClientRect(); var cx=rc.left+rc.width/2, cy=rc.top+rc.height/2;
      w=Math.round(rc.width||0); h=Math.round(rc.height||0);
      var mo={bubbles:true,cancelable:true,view:window,button:0,clientX:cx,clientY:cy,screenX:cx,screenY:cy,pageX:cx,pageY:cy};
      try{ el.dispatchEvent(new TouchEvent('touchstart', Object.assign({bubbles:true,cancelable:true,touches:[],targetTouches:[],changedTouches:[]},mo)));
           el.dispatchEvent(new TouchEvent('touchend',   Object.assign({bubbles:true,cancelable:true,changedTouches:[]},mo))); }catch(_){}
      el.dispatchEvent(new MouseEvent('mousedown',mo)); el.dispatchEvent(new MouseEvent('mouseup',mo)); el.dispatchEvent(new MouseEvent('click',mo));
      ok=1;
    }catch(_){}
    try{ el.click(); ok=1; }catch(_){}
    if(el.parentElement){ try{ el.parentElement.click(); }catch(_){} }
    // ui.tap 是 D 级（logDebug 默认关）：点击非常频繁，I 级会把日志刷满
    try{ if(ksnLogDebugOn()) ksnLog("ui","ui.tap",{ok:ok, w:w, h:h}); }catch(_){}
  }

  // ---------- 串 联 作 业 (chainWork, 设 置 开 才 走): 一 套 交 完 → 自 动 回 列 表 → 开 下 一 套 未 做 的 → 主 循 环 自 动 答+交, 循 环 到 全 部 做 完 ----------
  var ksnChain={lastSubmitAt:0, pendingListAt:0, clicked:{}};
  safeInterval(function(){
    if(!ksnOn) return;
    loadCfg(function(cfg){
      if(!cfg || !(cfg.auto && cfg.auto.chain)) return;
      var txt=(document.body&&document.body.innerText||"").slice(0,3000);
      var onResult=/正确答案|已交卷|提交成功|成绩|得分|已完成/.test(txt);
      // ① 刚 交 完 (结 果 页) → 回 列 表
      if(onResult && (window.__ksnSubmitted||window.__ksnSubmitClickedAt)){
        if(Date.now()-ksnChain.lastSubmitAt>10000){
          ksnChain.lastSubmitAt=Date.now(); ksnChain.pendingListAt=Date.now()+3000;
          netLog("chain","串联: 作业交完 → 3s 后自动后退回列表");
          setTimeout(function(){
            if(BRIDGE&&BRIDGE.ksnBack){ try{ BRIDGE.ksnBack(); }catch(_){} } else { try{ history.back(); }catch(_){} }
          },3000);
        }
        return;
      }
      // ② 回 到 列 表 页 后 → 找 下 一 套 未 做 的 作 业 点 进 去
      if(ksnChain.pendingListAt && Date.now()>=ksnChain.pendingListAt && !/doHomeWork|answerQuestion|workdo/i.test(location.href)){
        ksnChain.pendingListAt=0;
        var cands=Array.prototype.slice.call(document.querySelectorAll("a,li,div,span,button"));
        for(var i=0;i<cands.length;i++){ var el=cands[i]; if(!el||el.offsetParent===null) continue;
          var t=(el.textContent||"").replace(/\s+/g,"");
          if(t.length>24) continue;
          // 只 认 「未 做 状 态」 的 作 业 入 口, 已 完 成 的 不 点
          var doable=/(做\s*作\s*业|去\s*做\s*作\s*业|未\s*做|待\s*做|未\s*提\s*交|未\s*完\s*成|重\s*做|待\s*完\s*成|去\s*答\s*题)/.test(t);
          if(!doable) continue;
          var skip=/(已\s*完\s*成|已\s*交\s*卷|已\s*提\s*交|已\s*阅|查\s*看\s*答\s*案|已\s*评)/.test(t);
          if(skip) continue;
          var r=el.getBoundingClientRect(); if(r.width<30||r.height<15) continue;
          var key=t.slice(0,20);
          if(ksnChain.clicked[key] && Date.now()-ksnChain.clicked[key]<60000) continue;   // 同 一 入 口 60s 内 不 重 点
          ksnChain.clicked[key]=Date.now();
          netLog("chain","串联: 点开下一套作业「"+key+"」");
          ksnLog("work","work.chain.next",{entry:(""+key).slice(0,20)});
          ksnRobustClick(el);
          return;
        }
        // 列 表 上 没 有 可 做 的 了 → 全 部 做 完
        if(!ksnChain.allDone){ ksnChain.allDone=1; ksnNotify("作业全部做完","串联模式: 列表无更多未做作业"); netLog("chain","串联: 无更多未做作业 · 结束"); ksnLog("work","work.chain.done",{}); }
      }
    });
  },4000,"chain.work");

  // ---------- 学习通 作业 单题 翻页器 (Next): 当前 题 已 选中 选项 (主 循环 AI 回填 的) 且 非 最后 一 题 → 点 Next 进 下一 题;
  //              最后 一 题 不 点 Next, 交 主 循环 的 doSubmit 自动 提交 ----------
  var _pagerLast="";   // work.page.next 的去重键 (cur|ok)，避免 1s tick 刷屏
  function homePagerTick(){
    try{
      if(!ksnOn) return;
      // 自动翻页默认关（设置页可开）
      if(!autoNextOn()) return;
      // 点击队列还在跑 → 不翻页（否则剩下的点击会落到下一题上）
      if(window.__ksnTappingUntil && Date.now() < window.__ksnTappingUntil) return;
      if(!/work\/(dowork|task|phone)|doHomeWork|exam\/(do|test|phone)|exam-ans|onlineexam/i.test(location.href)) return;
      if(document.querySelectorAll("span[orichoice]").length===0 && !document.querySelector("input[type=text],textarea,[contenteditable=true]")) return; // 非 单题 页
      var b=document.querySelector("li.spancard b, .AnswerCard b");
      var cur=0,total=0;
      if(b){ var m=(b.textContent||"").match(/(\d+)\s*\/\s*(\d+)/); if(m){ cur=parseInt(m[1]); total=parseInt(m[2]); } }
      // 只 在 「AI 已 答 当前 页」 才 翻页: 重做 时 旧 选项 仍 在 也 不会 被 误 跳
      if(String(window.__ksnAnsPage)!==String(cur)) return;
      if(total>0 && cur>=total) return;                                     // 最后 一 题: 不 翻页, 交 主 循环 提交
      // 防 重 点 (按 题 号): 刚 从 这 题 点 过 「下 一 题」 且 还 停 在 它 上 面 (转 圈 中) → 不 再 重 点,
      // 避 免 每 轮 tick 连 点 3 次 → 页 面 重 复 fetch、转 圈 转 3 次 才 出 题; 一 旦 切 到 下 一 题 立 刻 放 行
      if(window.__ksnNextFrom && String(cur)===window.__ksnNextFrom && Date.now()-(window.__ksnNextAt||0)<5000) return;
      var nextLi=null;
      document.querySelectorAll('li[onclick*="getTheNextQuestion"],a[onclick*="getTheNextQuestion"],div[onclick*="getTheNextQuestion"]').forEach(function(el){
        var oc=el.getAttribute("onclick")||"";
        if(oc.indexOf("getTheNextQuestion(this, 1)")>=0 || oc.indexOf("getTheNextQuestion(this,1)")>=0){ nextLi=el; }
      });
      if(!nextLi){
        // 考试 页 可能 没 有 页 码 指示 (cur=0): 找 "下一题/Next" 可点 控制 按钮 翻页
        var cands=document.querySelectorAll('a,button,span,div');
        for(var i=0;i<cands.length;i++){ var tt=(cands[i].textContent||"").trim();
          if(/^(下一题|下一页|Next|下一题\s*›)$/.test(tt) && cands[i].offsetParent!==null && cands[i].getBoundingClientRect().width>0){ nextLi=cands[i]; break; }
        }
      }
      // work.page.next 只 在 **状 态 变 化** 时 记, 不 是 每 个 tick 都 记。
      // 这个函数由 1s 定 时 器 驱 动; `else` 分 支 在「本 页 已 答 + 非 末 页 + 找 不 到 next 按 钮」
      // 时 每 秒 都 会 走 到 → 裸 打 就 是 3600 条/小 时, 会 把 web.gate 那 些 有 价 值 的 记 录 淹 掉。
      // 点 击 行 为 **保 持 原 样, 一 个 字 都 不 动**; 只 是 把 日 志 挪 到 "cur|ok 变 化 时"。
      if(nextLi){ try{ nextLi.click(); window.__ksnNextFrom=String(cur); window.__ksnNextAt=Date.now(); }catch(_){} }
      var _pgKey=cur+"|"+(nextLi?"1":"0");
      if(_pgKey!==_pagerLast){ _pagerLast=_pgKey; ksnLog("work","work.page.next",{ok:nextLi?1:0}); }
    }catch(e){}
  }
  safeInterval(homePagerTick, 1000, "home.pager");   // 1s 翻 页 兜 底 (原 2s); 正 常 情 况 ksnChainNext 已 即 时 翻 了, 这 里 只 补 漏

  // ---------- 签到 (随地签): 页面内 fetch (带 完整 会话 __cnv), 列 可 签到 PPT 活动 → 逐个 提交 ----------
  var ksnSignRunning=false, ksnSignedSet={}, ksnFaceId="";
  function ksnLoc(){ var s=(CFG&&CFG.signLocation)||""; return (typeof s==="string")?s:""; }
  // 系统 通知/提醒 (挂 后台 也 收 到)
  function ksnNotify(t,b){ try{ if(BRIDGE&&BRIDGE.ksnNotify) BRIDGE.ksnNotify(t,b); }catch(_){} }
  // ---------- 内置 定位 (不 调 系统 GPS): 劫持 navigator.geolocation, 返回 锁定 坐标 ----------
  var ksnGeoPatched=false;
  function ksnPatchGeolocation(){
    if(ksnGeoPatched) return;
    var loc=ksnLoc();
    if(!loc) return;
    var p=loc.split(","); var lat=parseFloat(p[0]), lng=parseFloat(p[1]);
    if(isNaN(lat)||isNaN(lng)) return;
    var pos={ lat:lat, lng:lng, accuracy:8, altitude:null, altitudeAccuracy:null, heading:null, speed:null, timestamp:Date.now() };
    function mk(o){ return { lat:o.lat, lng:o.lng, accuracy:o.accuracy||8, altitude:o.altitude||null, altitudeAccuracy:null, heading:null, speed:null, timestamp:o.timestamp||Date.now() }; }
    try{
      Object.defineProperty(navigator,"geolocation",{ get:function(){
        return {
          getCurrentPosition:function(success){ try{ success(mk(pos)); }catch(_){} },
          watchPosition:function(success){ try{ success(mk(pos)); }catch(_){} return 0; },
          clearWatch:function(){}, clearTimeout:function(){}
        };
      }, configurable:true });
      ksnGeoPatched=true; setMsg("geo → 内置定位 "+lat.toFixed(4)+","+lng.toFixed(4));
    }catch(e){ setMsg("geo patch err "+e); }
  }
  function ksnSignInNow(){
    if(ksnSignRunning) return;
    loadCfg(function(cfg){
      if(!cfg) return;
      ksnSignRunning=true;
      var loc=ksnLoc(), mock=!!(cfg.signMock!==false);   // 绕过 定位 校验 默 认 开 → 异地 也 能 签
      if(cfg.signUseLockLoc!==true){ loc=""; mock=false; }  // 新 开 关 关 → 学 习通 真 实 定 位, KSN 不 注 入 坐 标
      if(mock && !loc){ loc="39.92,116.39,学习通"; }        // 没 填 位置 也 给 个 名义 坐标 + mock 绕过
      // 人脸 签到: 上 传 一 张 已 存 人脸 照 → 拿 人脸 照 ID 存 ksnFaceId (下 一 次 签 用; 免 每 次 重 传)
      if(cfg.faceSign && !ksnFaceId && BRIDGE && typeof BRIDGE.ksnGetFace==="function"){
        var fb=BRIDGE.ksnGetFace();
        var faceDo=function(b64){
          if(b64 && b64.length>1000){
            var fd=new FormData(); fd.append("file","face.jpg","data:image/jpeg;base64,"+b64);
            fetch("https://mobilelearn.chaoxing.com/v2/apis/sign/collectionfilephotoEnc?DB_STRATEGY=DEFAULT",{method:"POST",credentials:"include",headers:{"X-Requested-With":"XMLHttpRequest"},body:fd})
              .then(function(x){return x.text();}).then(function(t){ try{ var o=JSON.parse(t); ksnFaceId=(""+(o.id||o.data||o.result||"")).slice(0,64); }catch(_){ ksnFaceId=""; } setMsg("face → "+(t.length>50?t.slice(0,50):t)); })
              .catch(function(e){ setMsg("face up err "+e); });
          } else { setMsg("face: 没存人脸照"); }
        };
        if(fb && typeof fb.then==="function"){ fb.then(faceDo).catch(function(){ faceDo(""); }); } else { faceDo(fb||""); }
      }
      fetch("https://mobilelearn.chaoxing.com/v2/apis/active/student/activelist?fid=0&showNotStartedActive=0",{credentials:"include",headers:{"X-Requested-With":"XMLHttpRequest"}})
        .then(function(r){return r.json();})
        .then(function(j){
          var recs=(j&&j.records)?j.records:((j&&j.data&&j.data.records)?j.data.records:((j&&j.data)?j.data:[]));
          if(!Array.isArray(recs)) recs=recs&&recs.records?recs.records:[];
          setMsg("sign: "+recs.length+" actives");
          dumpToBackend("signlist",{count:recs.length, sample:JSON.stringify(recs).slice(0,300)});
          (function go(n){
            if(n>=recs.length){ ksnSignRunning=false; if(cfg.autoSign) ksnNotify("签到完成", "后台已补签 "+recs.length+" 项可签到活动 · 已用锁定定位"); return; }
            var r=recs[n];
            var apid=r.activePrimaryId||r.id, cid=r.courseId||r.cid, clid=r.classId||r.classid;
            var st=r.signStatus!=null?r.signStatus:r.status;
            if(!apid||!cid||st===1||ksnSignedSet[apid]){ go(n+1); return; }
            // 签 到 码 每 次 都 可 能 不 一 样 → 签 前 先 取 该 活 动 的 最 新 码 (signDetail), 取 不 到 才 用 缓 存
            ksnFreshSignCode(""+apid, function(code){
            var form=new URLSearchParams();
            form.set("courseId",""+cid); form.set("classId",""+(clid||0)); form.set("activePrimaryId",""+apid);
            form.set("uid",""+(r.uid||"")); form.set("appType","15"); form.set("isTeacherViewOpen","0");
            form.set("clientip",""); form.set("vpProbability","-1"); form.set("vpStrategy","");
            form.set("faceCode", cfg.faceSign?(ksnFaceId||""):""); form.set("faceEncAid", cfg.faceSign?(ksnFaceId||""):"");
            if(code){ form.set("signCode", code); }
            if(r.name){ form.set("name", r.name); }
            if(loc){ var p=loc.split(",");
              var lat=(p[0]||"").trim(), lng=((p[1]||"").trim()), addr=((p[2]||"").trim());
              form.set("latitude",lat); form.set("longitude",lng); form.set("address",addr);
              var lj=JSON.stringify({result:1, latitude:lat, longitude:lng, address:addr});
              form.set("location", encodeURIComponent(lj));
              if(mock) form.set("locationResult", encodeURIComponent(JSON.stringify({result:1, latitude:lat, longitude:lng, address:addr, mockData:"{\"strategy\":0,\"probability\":-1}"})));
              if(mock) form.set("mockData", JSON.stringify({strategy:0,probability:-1}));
            }
            fetch("https://mobilelearn.chaoxing.com/pptSign/stuSignajax?&clientip=&appType=15&ifTiJiao=1&vpProbability=-1&vpStrategy=",{method:"POST",credentials:"include",headers:{"Content-Type":"application/x-www-form-urlencoded","X-Requested-With":"XMLHttpRequest","Referer":"https://mobilelearn.chaoxing.com/"},body:form.toString()})
              .then(function(x){return x.text();})
              .then(function(t){ ksnSignedSet[apid]=1; setMsg("sign apid="+apid+" code="+(code||"-")+" → "+(t.length>50?t.slice(0,50):t)); dumpToBackend("sign",{activePrimaryId:apid,courseId:cid,code:code,result:(t.length>300?t.slice(0,300):t)}); go(n+1); })
              .catch(function(e){ setMsg("sign err "+e); go(n+1); });
            });
          })(0);
        })
        .catch(function(e){ setMsg("activelist err "+e); ksnSignRunning=false; });
    });
  }
  // autoSign: 开 则 定期 补 新 可 签到 活动 (ksnSignedSet 去 重); signNow=1 由 设置 页 「立即 签到」 写, 跑 一 次 就 清
  safeInterval(function(){
    loadCfg(function(cfg){
      if(!cfg) return;
      if(cfg.signUseLockLoc===true && ksnLoc() && isSignPage()) ksnPatchGeolocation();   // 开 关 开 才 注 入 锁 定 坐 标; 关 → 真 实 定 位
      if(cfg.signNow===1||cfg.signNow==="1"){ if(BRIDGE&&BRIDGE.ksnSetSignNow) BRIDGE.ksnSetSignNow(0); ksnSignInNow(); }
      else if(cfg.autoSign){ ksnSignInNow(); }
    });
  },15000,"sign.auto");
  (function(){ loadCfg(function(cfg){ if(cfg){ if(cfg.signUseLockLoc===true && ksnLoc() && isSignPage()) ksnPatchGeolocation(); if(cfg.autoSign) ksnSignInNow(); } }); })();

  // ---------- 手势 签到: 记 住 图案 → 自动 画 (学 "随地大小签": 画 一 遍 就 知道 怎么 画, 之后 替你 画/完成) ----------
  var ksnGestBound=false;
  function ksnFindGesturePad(){
    // 签到 页 的 绘制 区: 优先 <canvas>, 否则 带 触摸/指针 手势 的 层 (chaoxing 手势 签到 区)
    var cv=document.querySelector('canvas'); if(cv) return cv;
    var cands=document.querySelectorAll('[class*=gesture],[class*=pattern],[class*=draw],[class*=swipe],#gestureArea,.sign-gesture');
    return cands.length?cands[0]:null;
  }
  function ksnNormPoints(pts, w, h){ var out=[]; for(var i=0;i<pts.length;i+=Math.max(1,Math.floor(pts.length/40))){ out.push([Math.round(pts[i*2]/w*1000), Math.round(pts[i*2+1]/h*1000)]); } return out; }
  function ksnLearnGesture(){
    var pad=ksnFindGesturePad(); if(!pad || ksnGestBound) return;
    ksnGestBound=true;
    var pts=[]; var rec=false, x0=0, y0=0, t0=0;
    function pt(e){ var r=pad.getBoundingClientRect(); return [e.clientX-r.left, e.clientY-r.top, r.width, r.height]; }
    pad.addEventListener("pointerdown",function(e){ var p=pt(e); x0=p[0]; y0=p[1]; t0=Date.now(); pts=[x0,y0]; rec=true; },{capture:true});
    pad.addEventListener("pointermove",function(e){ if(!rec)return; var p=pt(e); pts.push(p[0],p[1]); },{capture:true});
    pad.addEventListener("pointerup",function(e){ if(!rec)return; rec=false; var p=pt(e);
      var norm=ksnNormPoints(pts, p[2]||1, p[3]||1);
      var j=JSON.stringify({t:Date.now()-t0, p:norm});
      if(BRIDGE&&BRIDGE.ksnSaveGesture) BRIDGE.ksnSaveGesture(j);
      setMsg("gesture 已记住 ("+norm.length+" 点) · 下次自动画");
      dumpToBackend("gesture",{len:norm.length});
    },{capture:true});
  }
  function ksnReplayGesture(){
    if(!BRIDGE||!BRIDGE.ksnGetGesture) return;
    var g=BRIDGE.ksnGetGesture(); if(!g) return;
    var pad=ksnFindGesturePad(); if(!pad) return;
    var data=null; try{ data=JSON.parse(g); }catch(_){ return; }
    if(!data||!data.p||!data.p.length) return;
    var r=pad.getBoundingClientRect(); if(r.width<40||r.height<40) return;
    var stepMs=Math.max(6,Math.min(40,(data.t||600)/data.p.length));
    var x=0;
    (function replay(){
      if(x>=data.p.length){
        var pe=new PointerEvent("pointerup",{clientX:r.left+data.p[data.p.length-1][0]/1000*r.width,clientY:r.top+data.p[data.p.length-1][1]/1000*r.height,bubbles:true});
        try{ pad.dispatchEvent(pe); }catch(_){} setMsg("gesture 已自动画完"); return;
      }
      var cx=r.left+data.p[x][0]/1000*r.width, cy=r.top+data.p[x][1]/1000*r.height;
      try{ if(x===0) pad.dispatchEvent(new PointerEvent("pointerdown",{clientX:cx,clientY:cy,bubbles:true}));
        pad.dispatchEvent(new PointerEvent("pointermove",{clientX:cx,clientY:cy,bubbles:true})); }catch(_){}
      x++; setTimeout(replay, stepMs);
    })();
  }
  safeInterval(function(){
    loadCfg(function(cfg){
      if(!cfg||!cfg.signGesture) return;
      var pad=ksnFindGesturePad(); if(!pad) return;      // 非 手势 签到 页
      if(BRIDGE&&BRIDGE.ksnGetGesture && BRIDGE.ksnGetGesture()){ ksnReplayGesture(); }
      else { ksnLearnGesture(); }                          // 没 记 住 → 学 你 画 的
    });
  },4000,"sign.gesture");

  // ---------- 完成 校验 + AI 复查 + 提交 分支 提醒 (全部 做完 再 确认, 降低 错误率) ----------
  var ksnFinishNotified={};
  var ksnRecheckDone=false;
  function ksnRecheck(){
    if(ksnRecheckDone) return; ksnRecheckDone=true;
    try{
      var qs=scan(); if(!qs.length) return;
      var txt=batchText(qs);
      function recheckDo(r){
        var ans=tryParseAnswers(r||"");
        var hasAns=!!(ans&&ans.length);
        if(hasAns){ window.__ksnAutoFill(ans); ksnNotify("AI 复查完成", "已重新校验答案 · 修正后再交"); }
        else { ksnNotify("AI 复查", "复查无修正 · 保持原答案"); }
        // 只 记 `answered`(复 查 有 没 有 拿 到 答 案), **不 打 changed**:
        // 真 正 的 「有 没 有 改 动」 需 要 比 对 复 查 前 后 的 答 案, 这 里 拿 不 到 旧 值,
        // 硬 塞 changed=1 会 被 误 读 成 「答 案 被 修 正 了」.
        ksnLog("exam","exam.recheck",{n:qs.length, answered:hasAns?1:0});
        if(rawDumpOn()) dumpToBackend("recheck",{n:qs.length,raw:(r||"").slice(0,200)});
      }
      var r=(BRIDGE&&BRIDGE.ksnAnswer)?BRIDGE.ksnAnswer(txt):"";
      if(r && typeof r.then==="function"){ r.then(recheckDo).catch(function(){ recheckDo(""); }); }
      else { recheckDo(r); }
    }catch(e){ setMsg("recheck err "+e); }
  }
  function ksnFinishWork(kind){
    try{
      // 每 页 只 提 醒 一 次: 用 kind+路径 做 去 重 键, 进 新 页/换 课 才 允 许 再 提 醒 一 次.
      // 修 掉 之 前 「完 成 后 每 4s 反 复 弹 通 知」的 问 题.
      var key=kind+"|"+location.pathname;
      if(ksnFinishNotified[key]) return;
      ksnFinishNotified[key]=1;
      var b=document.body?document.body.innerText:"";
      var alreadyDone=/已提交|提交成功|已完成|已交卷|已签到/i.test(b);
      var mm=(b.match(/(\d+)\s*\/\s*(\d+)/)||[]); var total=mm[2]||"";
      loadCfg(function(cfg){
        if(!cfg){ return; }
        if(cfg.aiRecheck && !ksnRecheckDone){ ksnRecheck(); }
        var autoSubmit=cfg.auto && cfg.auto.submit===true;   // 默 认 关
        if(alreadyDone){ ksnNotify(kind+" 已完成并提交","全部题已处理完 · 结果已交"); }
        else if(autoSubmit){ ksnNotify(kind+" 已自动完成并提交","共 "+(total||"?")+" 题 · KSN 已逐题答并自动交卷"); }
        else { ksnNotify(kind+" 已全部做完 · 请返回交卷","AI 已答完 "+(total||"")+" 题 · 你未开自动交卷 · 请返回点提交核对后交卷"); }
        ksnResetSession();   // 本 次 作 业/考 试 结 束 → 清 上 下 文, 下 次 新 开 对 话 (不 影 响 模 型)
      });
    }catch(e){}
  }
  safeInterval(function(){
    if(!ksnOn) return;
    var kind=pageKind(); if(!kind) return;
    var b=document.body?document.body.innerText:"";
    var mm=(b.match(/(\d+)\s*\/\s*(\d+)/)||[]);
    var lastPager=(mm[1]&&mm[1]===mm[2]&&parseInt(mm[1])>0);
    var allDone=/已提交|提交成功|已完成|已交卷/i.test(b);
    if(lastPager || allDone){ ksnFinishWork(kind); }
  },4000,"work.finish");

  // 截止/开始 时间 提醒: 考试/随堂/作业 页 出现 开始/截止 时间 → 系统 通知 说 清楚
  var ksnDeadlNotified={};
  safeInterval(function(){
    if(!ksnOn) return;
    var kind=pageKind(); if(!kind) return;
    var b=document.body?document.body.innerText:"";
    var mStart=b.match(/开始[时间]*\s*[:：]?\s*([0-9:\/\-\s年月日]+)/);
    var mEnd=b.match(/(截止|Closing\s*time|结束[时间]*)\s*[:：]?\s*([0-9:\/\-\s年月日]+)/i);
    var mMin=b.match(/(\d+)\s*(分钟|min)\s*(后|之后)?\s*(不能|不可)?\s*(进|开始|作答|截止)/);
    var parts=[];
    if(mStart) parts.push("开始 "+mStart[1]);
    if(mEnd) parts.push(mEnd[1]+": "+mEnd[2]);
    if(mMin) parts.push("开始 "+mMin[1]+" 分钟后不能进");
    var dl=parts.join(" · ");
    if(dl){
      var k=kind+"|"+location.pathname;
      if(!ksnDeadlNotified[k]){
        ksnDeadlNotified[k]=1;
        var label=kind==="exam"?"考试":(kind==="quiz"?"随堂练习":"作业");
        ksnNotify(label+" 时间提醒", label+" · "+dl);
        // exam.deadline 只记「有没有截止时间 + 有没有过期」，不记时间戳原文。
        // 文档 §3.2 里这个事件**只在 exam 表**，work 表没有对应的截止事件 →
        // 作业页不硬套 exam.deadline（否则会出现 work 模块 + exam.* 事件的错配）。
        if(kind==="exam"){
          ksnLog("exam","exam.deadline",{has_deadline:(mEnd?1:0), passed:(/已截止|已过期|不能|不允许/i.test(b)?1:0)});
        }
      }
    }
  },30000,"deadline.note");

  // ---------- 签到 页 自动 完成: 读 学习通 页面 内部 (签到码/手势 页面 已 知道), 1 秒 点 完 签到+提交, 不 手 输/不 AI 画 ----------
  function ksnCompleteSignPage(){
    try{
      var b=document.body?document.body.innerText:"";
      var onSignPage=/签到|sign.?in|stuSign|pptSign|普通签到|签到码|手势|传达.*手势/i.test(location.href+" "+b.slice(0,400));
      if(!onSignPage) return;
      // 1) 若 有 手势 区 → 1 秒 内 重 放 记 住 的 轨迹 (不 靠 AI)
      if(document.querySelector('canvas,[class*=gesture],[class*=pattern],[class*=draw]')){ ksnReplayGesture(); }
      // 2) 签到码: 页 面 内 部 已 有 值 就 直接 用 (读 input 里 的 码)
      var codeInp=document.querySelector('input[type=text],input:not([type])');
      if(codeInp && !codeInp.value && b.match(/签到码/)){ /* 页面 会 自 动 填; 等 一 下 再 提 交 */ }
      // 3) 点 「签到 / 开始签到 / 提交」 按 钮 (学 习 通 页 面 自 己 会 用 内部 签到码/手势 完 成)
      var btns=document.querySelectorAll('a,button,span,div');
      for(var i=0;i<btns.length;i++){
        var t=(btns[i].textContent||"").trim();
        if(/^(签到|开始签到|提交|提交签到|完成签到|Sign in|Sign|Submit|确认)$/i.test(t) && btns[i].offsetParent!==null && t.length<12){
          try{ btns[i].click(); setMsg("sign-page: click "+t); }catch(_){}
          break;
        }
      }
    }catch(e){}
  }
  safeInterval(function(){
    if(!ksnOn) return;
    loadCfg(function(cfg){ if(cfg&&(cfg.autoSign||cfg.signNow===1||cfg.signNow==="1")) ksnCompleteSignPage(); });
  },3000,"sign.page");

  // ---------- 签 到 码: 老 师 签 到 后 台 页 面 显 示 的 码 → 捕 获 缓 存 → 学 生 签 到 页 空 输 入 框 自 动 填 + 点 校 验 ----------
  var ksnSignCodeLast="";
  function ksnSignCodeScan(cfg){
    try{
      if(!cfg||cfg.signCodeAuto===false) return;
      var b=document.body?document.body.innerText:"";
      if(!/签\s*到\s*码|随\s*机\s*签\s*到|签\s*到\s*密\s*码/i.test(b)) return;
      var m=b.match(/签到码[：:]?\s*([A-Za-z0-9]{2,24})/)||b.match(/随机签到[：:]?\s*([A-Za-z0-9]{2,24})/);
      if(m&&m[1]&&m[1]!==ksnSignCodeLast){
        ksnSignCodeLast=m[1];
        if(BRIDGE&&BRIDGE.ksnCacheSignCode) BRIDGE.ksnCacheSignCode(m[1],"page");
        ksnNotify("签到码已获取", m[1]+" · 签到页会自动填");
      }
      var inp=null, inps=document.querySelectorAll('input[type=text],input:not([type])');
      for(var i=0;i<inps.length;i++){
        var p=((inps[i].placeholder||"")+" "+(inps[i].name||"")).toLowerCase();
        if(/code|密码|签到码|verify/i.test(p)){ inp=inps[i]; break; }
      }
      if(!inp){
        var labs=document.querySelectorAll('label,span,div,p');
        for(var j=0;j<labs.length&&j<300;j++){
          var lt=(labs[j].textContent||"").trim();
          if(/^(签到码|校验签到码|签到密码)/.test(lt)&&lt.length<24){
            var nx=labs[j].querySelector('input'); if(nx){ inp=nx; break; }
            var par=labs[j].parentElement; if(par){ nx=par.querySelector('input'); if(nx){ inp=nx; break; } }
            break;
          }
        }
      }
      if(inp&&!inp.value&&isSignPage()){
        var cached=(BRIDGE&&BRIDGE.ksnLoadSignCode)?BRIDGE.ksnLoadSignCode():"";
        if(cached.length>=2){
          inp.value=cached; inp.dispatchEvent(new Event('input',{bubbles:true})); inp.dispatchEvent(new Event('change',{bubbles:true}));
          setMsg("签到码自动填 "+cached);
          var btns=document.querySelectorAll('a,button,span,div');
          for(var k=0;k<btns.length;k++){ var t=(btns[k].textContent||"").trim();
            if(/^(校\s*验|校\s*验\s*签\s*到\s*码|签\s*到|提\s*交\s*签\s*到|Verify)$/i.test(t.replace(/\s/g,""))&&t.length<12&&btns[k].offsetParent!==null){
              try{ ksnRobustClick(btns[k]); }catch(_){} break;
            }
          }
        }
      }
    }catch(e){}
  }
  // ---------- signDetail 后 台 取 码: 逆 向 "随 地 大 大 小 签" ChaoxingQRCodeSigner — POST /newsign/signDetail
  //  响 应 带 signCode 字 段 = 老 师 设 的 签 到 码 (学 生 会 话 就 能 取). 码 每 次 都 可 能 变 → 每 轮 都 重 取, 不 复 用 旧 缓 存 ----------
  function ksnSignCodeFromDetail(cfg){
    try{
      if(!cfg||cfg.signCodeAuto===false) return;
      var m=(location.href||"").match(/activePrimaryId[=\/](\d+)/);
      if(!m) return;
      var apid=m[1];
      fetch("https://mobilelearn.chaoxing.com/newsign/signDetail?clientip=&appType=15",{
        method:"POST", credentials:"include",
        headers:{"Content-Type":"application/x-www-form-urlencoded; charset=UTF-8","X-Requested-With":"XMLHttpRequest"},
        body:"activePrimaryId="+apid+"&appType=15&msg="
      }).then(function(r){ return r.text(); }).then(function(t){
        try{
          var o=JSON.parse(t);
          var c=(o&&o.signCode)||((o.data&&o.data.signCode)||"");
          if(c&&c.length>0){
            var old=(BRIDGE&&BRIDGE.ksnLoadSignCode)?BRIDGE.ksnLoadSignCode():"";
            if(BRIDGE&&BRIDGE.ksnCacheSignCode) BRIDGE.ksnCacheSignCode(c,"detail");
            if(c!==old) ksnNotify("签到码已更新", c+" · 签到会用最新码");
          }
        }catch(_){}
      }).catch(function(){});
    }catch(e){}
  }
  // 取 某 条 活 动 的 最 新 签 到 码 (每 次 签 前 调, 不 复 用 旧 码)
  function ksnFreshSignCode(apid, cb){
    try{
      fetch("https://mobilelearn.chaoxing.com/newsign/signDetail?clientip=&appType=15",{
        method:"POST", credentials:"include",
        headers:{"Content-Type":"application/x-www-form-urlencoded; charset=UTF-8","X-Requested-With":"XMLHttpRequest"},
        body:"activePrimaryId="+apid+"&appType=15&msg="
      }).then(function(r){ return r.json(); }).then(function(o){
        var c=(o&&o.signCode)||((o.data&&o.data.signCode)||"");
        if(c&&c.length>0&&BRIDGE&&BRIDGE.ksnCacheSignCode) BRIDGE.ksnCacheSignCode(c,"detail");
        cb(c||((BRIDGE&&BRIDGE.ksnLoadSignCode)?BRIDGE.ksnLoadSignCode():""));
      }).catch(function(){ cb((BRIDGE&&BRIDGE.ksnLoadSignCode)?BRIDGE.ksnLoadSignCode():""); });
    }catch(e){ cb(""); }
  }
  // ---------- 自 动 补 签: 课 程 后 台 有 「补 签」 入 口 (老 师/班 主 任 权 限) → 过 期/缺 签 时 自 动 点 ----------
  var ksnMakeupAt=0;  function ksnMakeupSign(cfg){
    try{
      if(!cfg||cfg.signAutoMakeup===false) return;
      var b=document.body?document.body.innerText:"";
      if(!/补\s*?签|缺\s*?签|未\s*签/i.test(b)) return;
      var now=Date.now(); if(now-ksnMakeupAt<60000) return;
      var els=document.querySelectorAll('a,button,span,div,li');
      for(var i=0;i<els.length;i++){
        var t=(els[i].textContent||"").trim();
        if(/^(补\s*签|签\s*到\s*补\s*签|补\s*签\s*到)$/i.test(t.replace(/\s/g,""))&&t.length<12&&els[i].offsetParent!==null){
          ksnMakeupAt=now;
          try{ ksnRobustClick(els[i]); ksnNotify("自动补签","检到补签入口 · 已点"); }catch(_){}
          break;
        }
      }
    }catch(e){}
  }
  // 3 秒 轮 询: 签 到 码 捕 获/自 动 填 + 补 签 (全 部 页 面, 匹 不 到 就 静 默)
  safeInterval(function(){
    if(!ksnOn) return;
    loadCfg(function(cfg){
      if(!cfg) return;
      ksnSignCodeScan(cfg); ksnSignCodeFromDetail(cfg); ksnMakeupSign(cfg);
    });
  },3000,"sign.code");

  // 只 在 签到/定位签到 页 才 用 偏移 坐标; 其他 页 (学习通 正常 定位) 用 真 实 GPS
  function isSignPage(){
    try{ var u=location.href||"";
      if(/stuSign|pptSign|\/sign|\/active|studyPoint|signIn|checkin/i.test(u)) return true;
      var b=document.body?document.body.innerText.slice(0,500):"";
      return /定\s*位\s*签\s*到|签\s*到\s*码|签\s*到\s*活\s*动|sign.?in/i.test(b);
    }catch(e){ return false; }
  }
  // ---------- 考试脱控 ----------
  // 这三项都改成**默认关闭**（CFG 里 examHidePopup / examNoWatermark / examBlockMonitor）。
  // 理由：它们改动的是卷面表现与上报行为，属于「用户明确想要才开」的功能，
  // 不该默认生效。关着时函数直接 return，连 DOM 都不查（少一层可被检测的痕迹）。
  function examHidePopupOn(){ try{ return !!(CFG && CFG.examHidePopup===true); }catch(_){ return false; } }
  function examNoWatermarkOn(){ try{ return !!(CFG && CFG.examNoWatermark===true); }catch(_){ return false; } }
  function examBlockMonitorOn(){ try{ return !!(CFG && CFG.examBlockMonitor===true); }catch(_){ return false; } }

  function hideAbnormalPopups(){
    try{
      if(!examHidePopupOn()) return;
      var boxes=document.querySelectorAll(".el-message-box__wrapper, .el-message-box, .el-dialog__wrapper, .el-dialog, .v-modal, [class*=modal]");
      for(var i=0;i<boxes.length;i++){ var el=boxes[i]; var t=(el.textContent||"");
        if(/异常脚本|检测异常|脚本异常|检测到异常|切屏|切换.*窗口|离开.*考试|异常.*行为/.test(t)){ el.style.display="none"; } }
    }catch(_){}
  }
  // 考试水印 / 拦监考：**两件事，两个开关**。
  //   examNoWatermark  只动水印 DOM（姓名+学号那层）
  //   examBlockMonitor 才动 examConfig / ChaoxingMonitor / reportSwitchScreen
  // 原来这两件事捆在一个函数里且无条件执行，所以「去水印」和「拦监考」
  // 一起生效、没法单独关。现在拆开。
  function hideExamWatch(){
    try{
      if(examNoWatermarkOn()){
        var wm=document.querySelectorAll(".mask_div,[class*=watermark],[class*=waterMark],[class*=exam-watermark],[class*=ExamWatermark]");
        for(var i=0;i<wm.length;i++){ try{ wm[i].style.display="none"; wm[i].style.opacity="0"; wm[i].style.pointerEvents="none"; }catch(_){} }
      }
      if(examBlockMonitorOn()){
        if(window.examConfig){
          if(window.examConfig.snapshot) window.examConfig.snapshot.enable=0;
          if(window.examConfig.webLifecycle) window.examConfig.webLifecycle.enabled=0;
          if(window.examConfig.watermark!==undefined) window.examConfig.watermark=0;
          if(window.examConfig.monitor) window.examConfig.monitor.enabled=0;
        }
        // 拦掉监考轮询上报 (ChaoxingMonitor / reportSwitch / reportAbnormal)
        try{ if(window.ChaoxingMonitor && window.ChaoxingMonitor.stop) window.ChaoxingMonitor.stop(); }catch(_){}
        try{ window.reportSwitchScreen=undefined; window.reportAbnormal=undefined; }catch(_){}
      }
    }catch(e){}
  }
  function tryCloseMonitor(){
    try{
      if(!examBlockMonitorOn()) return;
      if(typeof window.closeMonitor==="function") window.closeMonitor();
      if(window.examConfig && window.examConfig.snapshot) window.examConfig.snapshot.enable=0;
      if(window.examConfig && window.examConfig.webLifecycle) window.examConfig.webLifecycle.enabled=0;
    }catch(e){}
  }
  // ---------- 贴屏/切屏 脱敏: 让 H5 监考认为一直聚焦 ----------
  // 学习通考试页的切屏判定走两条: ① 页内 JS 监听 window.blur / document.visibilitychange
  // 上报切屏; ② 原生 onWindowFocusChanged 上报。这里在页内把 focus 状态钉死,
  // 让 blur/visibilitychange 永远不触发"失焦"分支, 切屏计数不上报。
  var focusPatched=false;
  function pinFocus(){
    if(focusPatched) return;
    // 1) visibilitychange: 钉死 document.visibilityState='visible', 拦截事件
    Object.defineProperty(document,'visibilityState',{get:function(){return 'visible';},configurable:true});
    Object.defineProperty(document,'hidden',{get:function(){return false;},configurable:true});
    // 2) window blur: 吞掉 blur, 让 H5 认为窗口始终有焦点
    var origAddEventListener=window.addEventListener.bind(window);
    window.addEventListener=function(type,fn,opts){
      if(type==='blur'||type==='visibilitychange'||type==='focus'){
        // 注册但不触发失焦逻辑: 包一层, blur 时立即 fake focus
        origAddEventListener(type,function(e){
          if(type==='blur'){ try{ window.dispatchEvent(new Event('focus')); }catch(_){} }
          return fn.apply(this,arguments);
        },opts);
        return;
      }
      return origAddEventListener(type,fn,opts);
    };
    // 3) 拦截 H5 自己抛的切屏上报 (常见: window.onSwitchScreen / reportAbnormal / 切屏计数)
    try{
      if(window.__KSN_ORIG_ONPAUSE__) {}
      var origVis=Document.prototype && Document.prototype.visibilitychange;
    }catch(e){}
    focusPatched=true;
    setMsg("focus pinned (切屏脱敏)");
  }
  /**
   * 从原生桥同步/异步读一次用户配置，merge 进全局 CFG。
   *
   * **为什么要单独封一个函数**：桥有两种，返回值类型不同 ——
   *   · JSI（window.kaKsnBridge）  ：`ksnLoadConfig()` 同步返回字符串
   *   · 二路桥（ksnmsg）           ：shim 是 `_ksnCall("cfg")`，返回 **Promise**
   *   （见 _ksnCall 的实现：`return new Promise(...)`，app.js:37）
   *
   * 原来的写法是 `var r=BRIDGE.ksnLoadConfig(); if(r && r.length>2) {...}`
   * —— 在 msg 桥下 `r` 是 Promise，`r.length` 是 undefined，
   * 整个 if 恒为假，**刷新完全空转**。而 msg 桥正是 JSI 被宿主 webview
   * 忽略时的兜底路径（某些机型/版本），也就是说这些开关在那些机器上
   * 永远不会生效。这里改成两种返回都接。
   */
  function reloadCfgFromBridge(){
    try{
      if(!(BRIDGE && typeof BRIDGE.ksnLoadConfig==="function")) return;
      var apply=function(raw){
        try{
          if(raw && (""+raw).length>2){
            // 只 merge DEFAULTCFG + 用户配置（与 loadCfg 的三方 merge 相比少了
            // assets/ksn-ai.json 那一层）。当前包里没有该 asset，所以等价；
            // 若将来加了 asset 预设，这里要同步改成三方 merge。
            CFG=mergeCfg(DEFAULTCFG, JSON.parse(raw));
          }
        }catch(_){}
      };
      var r=BRIDGE.ksnLoadConfig();
      if(r && typeof r.then==="function"){
        r.then(apply)["catch"](function(){});   // msg 桥：异步
      }else{
        apply(r);                                // JSI：同步
      }
    }catch(_){}
  }

  // 配置刷新计数：每 10 tick（5s）重读一次配置。
  // 为什么必须在循环里刷：这个循环**只读全局 CFG**，而 loadCfg() 的调用点
  // 几乎都在 `if(!ksnOn) return;` 之后。用户在设置页改完开关回到考试页时，
  // 如果没人刷新 CFG，改的开关要等下次 loadCfg 才生效（可能一直不生效）。
  // 这里直接走同步桥读，开销极小（一次字符串 + JSON.parse），5s 一次足够。
  var _examCfgTick=0;
  safeInterval(function(){
    _examCfgTick++;
    if(_examCfgTick % 10 === 1){
      // 用统一的读配置入口，兼容 JSI(同步返回串) 与 msg(返回 Promise) 两种桥。
      reloadCfgFromBridge();
    }
    var onExam=/exam|monitor|onlineexam|ChaoxingMonitor|exam-ans/i.test(location.href)||/监考|考试|closeMonitor/.test(document.body&&document.body.innerText||"");
    if(onExam){ tryCloseMonitor(); if(focusPinOn()) pinFocus(); hideExamWatch(); }
    hideAbnormalPopups();
  },500,"exam.anticheat");

  // 启动即应用 时间覆盖 + 切屏脱敏 (脱敏 受 面板 切屏脱敏 开关 控)
  (function(){
    // 预读 用户配置, 面板开关 启动即生效（同样兼容两种桥）
    reloadCfgFromBridge();
    // ★ CFG 必须有值，哪怕是默认值。
    //
    // 为什么：examNoWatermarkOn / examBlockMonitorOn / examHidePopupOn /
    // focusPinOn 四个判断都只读全局 CFG，而 loadCfg() 的调用点几乎全在
    // `if(!ksnOn) return;` 之后（ksnOn 初值 false）。于是「没开自动答题、
    // 只是进考试页」这种情况下 CFG 一直是 null，
    // 用户明明在设置里打开了「去水印/拦监考/隐藏弹窗/切屏脱敏」，
    // 这四个开关**全部不生效** —— 等于开关是假的。
    // 这里补一个兜底：预读失败也置成默认对象，后面 setMsg 的开关判断才有依据。
    if(!CFG){ try{ CFG=mergeCfg(DEFAULTCFG, {}); }catch(_){ CFG=null; } }
  })();
  applyDateOverride();
  if(focusPinOn()) pinFocus();

  // ---------- 考试状态/过期 API 抓取 (逆向后端过期判定) ----------
  // hook fetch + XHR, 把 考试/过期/状态 相关请求+响应 落盘到 native ksnDump,
  // 同时 伪造 过期响应: 把 state/endTime 相关字段改成可答, 让前端 H5 认为未过期.
  var API_WATCH = /exam|test|status|state|list|paper|work|active|mooc2|preview|examcode|reVersion/i;
  var EXPIRE_RE = /已过期|过期|expired|overTime|isOver|"state"\s*:\s*[2-9]|"examState"\s*:\s*[2-9]|"testState"\s*:/i;
  function netLog(kind, url, extra){
    // 这 条 通 道 会 带 响 应 体 预 览 (extra.body / extra.preview 最 长 2000 字),
    // 必 须 受 logRawDump 控 制。native 侧 KsnInject.ksnDump 现在自己也有一层闸门,
    // 但 那 是 「依 赖 对 方 兜 底」 的 隐 式 契 约 —— 两 边 任 何 一 侧 改 动 都 会 漏,
    // 而 且 JS 侧 把 整 段 body JSON.stringify 再 跨 桥 传 一 次 本 身 就 是 白 烧。
    if(rawDumpOn()){
      var rec={kind:kind, url:(url||"").slice(0,200), time:new Date().toISOString()};
      if(extra) for(var k in extra) rec[k]=extra[k];
      if(BRIDGE && typeof BRIDGE.ksnDump==="function"){ try{ BRIDGE.ksnDump(JSON.stringify(rec)); }catch(e){} }
    }
    setMsg("NET "+kind+" "+(url||"").slice(0,80));
    // net.req (文档 §3.2: 模块 net / **D 级** / {method,host,path,code,ms} / 不记 query)
    //   · 模块名是 net 不是 web; 事件名是 net.req 不是 web.net.req
    //   · D 级 = logDebug 默认关。这个点每个被监听的请求都会过, 常开会把日志刷爆。
    //   · extra.body / extra.preview(响应体预览) **一律不往 ksnLog 带** —— 那是响应原文。
    if(!ksnLogDebugOn()) return;
    try{
      var p=_ksnUrlParts(url);
      var d={method:"", host:p.host.slice(0,80), path:p.path.slice(0,120), code:0, ms:0};
      if(extra){
        if(extra.method) d.method=(""+extra.method).slice(0,10);
        if(extra.status!=null) d.code=extra.status;
      }
      ksnLog("net","net.req",d);
    }catch(_){}
  }
  // hook fetch
  var __fetch=window.fetch;
  if(__fetch){
    window.fetch=function(url,opts){
      var u=(typeof url==="string")?url:(url&&url.url)||"";
      if(API_WATCH.test(u)) netLog("fetch",u,{method:(opts&&opts.method)||"GET"});
      var p=__fetch.apply(this,arguments);
      if(API_WATCH.test(u)){
        p.then(function(resp){
          try{
            var clone=resp.clone();
            clone.text().then(function(body){
              if(EXPIRE_RE.test(body)) netLog("fetch-resp",u,{status:resp.status,expireHit:true,body:body.slice(0,1500)});
              else netLog("fetch-resp",u,{status:resp.status,preview:body.slice(0,300)});
            }).catch(function(){});
          }catch(e){}
        }).catch(function(){});
      }
      return p;
    };
  }
  // hook XMLHttpRequest
  var __open=XMLHttpRequest.prototype.open, __send=XMLHttpRequest.prototype.send;
  XMLHttpRequest.prototype.open=function(method,url){
    this.__ksnUrl=url; this.__ksnMethod=method;
    return __open.apply(this,arguments);
  };
  XMLHttpRequest.prototype.send=function(){
    var self=this, u=self.__ksnUrl||"";
    if(API_WATCH.test(u)) netLog("xhr",u,{method:self.__ksnMethod});
    self.addEventListener("load",function(){
      if(API_WATCH.test(u)){
        var body=String(self.responseText||"");
        // 最 终 交 卷 成 功 (doNormalHomeWorkSubmit/doExamSubmit/tempSave=false 且 success) → 标 记, 停 循 环 + 防 卡 spinner
        if(/(doNormalHomeWorkSubmit|doExamSubmit|doNormalExamSubmit|Submit)/.test(u) && tempSaveIsFalse(u) && /"status"\s*:\s*true|"success|stuStatus"\s*:\s*[45]|Success/i.test(body)){
          window.__ksnSubmitted=true; window.__ksnSubmittedAt=Date.now();
          try{sessionStorage.setItem("ksnRelN","0");}catch(_){}   // 新 交 卷 → 重 置 重 载 预 算
          netLog("submitted",u,{preview:String(body).slice(0,160)});
        }
        if(EXPIRE_RE.test(body)) netLog("xhr-resp",u,{status:self.status,expireHit:true,body:body.slice(0,2000)});
        else netLog("xhr-resp",u,{status:self.status,preview:body.slice(0,200)});
      }
    });
    return __send.apply(this,arguments);
  };
  function tempSaveIsFalse(u){ return /tempSave=false/.test(u); }
  netLog("net-hook","fetch+XHR hooked (考试/过期 API 抓取启用)");

  // ---------- 考试页持续 dump (URL + 页面文本 + 过期状态) → ksnDump → 手机本地 ksn_exam.txt ----------
  // 让 Mac 侧能拉下来分析: 过期判定文案 / 接口 URL / 是否有重开端点
  // 含整页文本 → 受 logRawDump 控制 (默认关)，关着时一条都不发。
  var examDumpTimer=0;
  safeInterval(function(){
    var onExam=/exam-ans|phone\/look|exam\/test|reVersionTest|examcode|preview/i.test(location.href);
    if(!onExam) return;
    var expired=/已过期|已截止|not allowed|expired|不允许查看|已交卷|已完成/.test(document.body&&document.body.innerText||"");
    // 状 态 位 永 远 可 记 (不 含 文 本); 整 页 TEXT 只 在 logRawDump 打 开 时 才 拼 进 去
    try{ ksnLog("web","web.dump",{expired:expired?1:0, started:(document.querySelector("#startBtn,.start-btn")?"yes":"none")}); }catch(_){}
    if(!rawDumpOn()) return;
    var body=(document.body&&document.body.innerText||"").slice(0,3000);
    if(BRIDGE && typeof BRIDGE.ksnDump==="function"){
      try{ BRIDGE.ksnDump("==== ksnDump examURL="+ksnHere()+" :: START="+(document.querySelector("#startBtn,.start-btn")?"yes":"none")+" :: EXPIRED="+expired+" :: TEXT:\n"+body); }catch(e){}
    }
  },4000,"exam.dump");
})();
