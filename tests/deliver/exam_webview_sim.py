#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""exam_webview_sim.py —— 手机 WebView 等价的考试页仿真器

═══════════════════════════════════════════════════════════════════
它和 tests/deliver/exam_fixture_server.py（v4）的区别
═══════════════════════════════════════════════════════════════════

v4 那个复现器结构是按「电脑网页版 userscript 的选择器」猜的，
选项绑的是 **click**。所以在它上面 `el.click()` 一定成功 ——
真机上失效的那个 bug 在它上面**不可能出现**。

本文件按 work/REAL_DOM.md §10 的**真机 realdom 实测结构**渲染，
并且把「选项怎么绑事件」做成可切换的参数：

    /            → 默认 bind=touch（只绑 touchend，复刻真机）
    /?bind=click → 只绑 click（老式桌面页 / 对照）
    /?bind=both  → touch + click 都绑，页面自己防重
    /?bind=both-naive → 都绑但不防重（最容易把选中翻回去）

页面**不监听**什么「兼容性兜底」事件、也不在 click 里假装成功。
`el.click()` 在 bind=touch 页面上派发的 click 没有任何监听器 →
选中态**真的不变**。这就是真机上「日志说填了、卷面一个没选」的复刻。

═══════════════════════════════════════════════════════════════════
结构（真机实测，逐条来自 REAL_DOM.md §10）
═══════════════════════════════════════════════════════════════════

  <div class="answerMain questionWrap singleQuesId ans-cc-exam" data="<qid>">
    <input type="hidden" name="type<qid>" value="1">          ← 题型 code
    <input type="hidden" name="questionId" id="questionId">
    <input type="hidden" name="typeName<qid>" value="多选题">  ← 中文题型
    <input type="text" name="hidetext" style="display:none">
    <input type="hidden" id="answers<qid>" name="answers<qid>">
    <div class="answerCon "><div class="pad30">
      <div class="tit">
        <span class="asFlagBtn"><span class="lb">标记</span></span>
        <h3>多选题 （共4题，20.0分）</h3>
        2.<span>（5.0分）</span><p>题干</p>
      </div>
      <div class="mulChoice answerList radioList " name="A">
        <span class="No">A</span>                            ← 裸字母，无点号
        <div class="answerInfo"><cc><p>双向</p></cc></div>
      </div> …
    </div></div>
  </div>

═══════════════════════════════════════════════════════════════════
怎么用
═══════════════════════════════════════════════════════════════════

    python tests/deliver/exam_webview_sim.py            # 默认 8791
    python tests/deliver/exam_webview_sim.py 9000       # 指定端口

浏览器（本机）：
    http://127.0.0.1:8791/?bind=touch      ← 真机行为
    http://127.0.0.1:8791/?bind=click      ← 对照

手机 / 模拟器（学习通 WebView）：
    adb root
    adb shell 'mount -o rw,remount /system'
    adb shell 'echo "10.0.2.2 mooc1-api.chaoxing.com" >> /system/etc/hosts'
    然后正常点进任意考试。用完记得删掉那行。

页面自带三块自检面板（不用连 logcat）：
    · 绑定方式与本页的监听器清单
    · 每题「期望答案 / 卷面实际选中 / 是否一致」
    · 一键按钮：用裸 .click() 试一次、用 ksnTap 事件序列试一次 ——
      在同一页面上**肉眼对比**两者结果。这就是交付要的 before/after。

═══════════════════════════════════════════════════════════════════
诚实说明（能力边界）
═══════════════════════════════════════════════════════════════════

能用它验证的：
  ✔ 「选项到底有没有被选中」—— 页面上有真实的 DOM 状态与视觉态
  ✔ 事件绑定方式对选中结果的影响（click vs touch）
  ✔ 裸 .click() 与 ksnTap() 在同一页面上的差异

**不能**用它验证的：
  ✘ 真机的 class 是否真的就是这样（本页结构抄自 REAL_DOM.md §10，
    但那是某一卷某几题的采样，单选页的选项容器 class 实测未覆盖）
  ✘ 拼图滑块：真机考试入口有验证码，本页**没有**做，见 README 说明。
    滑块属于反自动化的一环，仿真它没有验证价值（滑不滑得过跟答题无关），
    所以这里只在页面顶部标注「本页不含滑块」，不假装有。
  ✘ 选中态的真实 class 名：真机未实测过选中前后的 class 差异
    （没敢在真卷上点）。本页用 .check_answer / .check_answer_dx，
    这两个来自电脑网页版脚本，**在真机上可能是错的**。
    但这一点**不影响**本次结论：本页的绑定方式（谁接收哪个事件）
    才是决定「点得动点不动」的东西，选中态 class 只影响「怎么判读结果」。
"""
import json
import os
import sys
import http.server
import socketserver
from urllib.parse import urlparse, parse_qs

PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 8791
HERE = os.path.dirname(os.path.abspath(__file__))

with open(os.path.join(HERE, 'sim_questions.json'), encoding='utf-8') as f:
    SPEC = json.load(f)
QUESTIONS = SPEC['questions']
DEFAULT_BIND = SPEC.get('bindDefault', 'touch')
BINDS = ['click', 'touch', 'both', 'both-naive']
BIND_NOTE = {
    'click': '只绑 click —— 老式桌面页。裸 .click() 一定成功，测不出真机 bug。',
    'touch': '只绑 touchstart+touchend —— 复刻真机。裸 .click() 不会改变任何状态。',
    'both': 'touch 与 click 都绑，页面自己防重（真实 H5 的常规写法）。',
    'both-naive': 'touch 与 click 都绑、且不防重。一次完整触摸序列 toggle 两次。',
}

PAGE = r'''<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1">
<title>考试</title>
<style>
  *{box-sizing:border-box;-webkit-tap-highlight-color:transparent;}
  body{margin:0;padding:10px 10px 90px;
       font:16px/1.6 -apple-system,"PingFang SC","Microsoft YaHei",sans-serif;
       background:#f2f3f5;color:#222;}
  .simhdr{background:#1a1a1a;color:#fff;border-radius:8px;padding:10px 12px;
          font:12px/1.7 ui-monospace,Consolas,monospace;margin-bottom:10px;
          word-break:break-word;overflow-wrap:anywhere;}
  .simhdr b{color:#ffd54f;}
  .simhdr .warn{color:#ff8a65;}
  .panel{background:#fff;border-radius:8px;padding:10px 12px;margin-bottom:10px;
         font:12px/1.7 ui-monospace,Consolas,monospace;
         word-break:break-word;overflow-wrap:anywhere;}
  .panel h4{margin:0 0 6px;font:600 13px/1.4 inherit;}
  .panel .row{padding:2px 0;}
  .panel pre{margin:0;white-space:pre-wrap;word-break:break-all;}
  .ok{color:#1b8a3a;} .bad{color:#c62828;} .dim{color:#888;}
  .btns{display:flex;gap:6px;margin:8px 0;flex-wrap:wrap;}
  .btns button{flex:1 1 96px;padding:10px 6px;border:none;border-radius:6px;
               font:600 12px/1.25 inherit;color:#fff;background:#546e7a;}
  .btns button.touch{background:#2e7d32;} .btns button.click{background:#c62828;}
  .btns button:disabled{opacity:.45;}

  /* ---- 以下 class 名来自 REAL_DOM.md §10 实测 ---- */
  .answerMain{margin-bottom:10px;}
  .answerMain.paddBot100{padding-bottom:12px;}
  .answerCon{background:#fff;border-radius:8px;}
  .pad30{padding:14px;}
  .tit{position:relative;}
  .tit h3{font:400 13px/1.6 inherit;color:#8a8a8a;margin:0 0 6px;}
  .tit p{font-size:17px;font-weight:500;margin:8px 0 16px;line-height:1.55;}
  .asFlagBtn{float:right;font-size:13px;color:#999;}
  .asFlagBtn .lb{margin-left:2px;}

  .answerList{display:flex;align-items:flex-start;gap:10px;
              padding:12px 12px;margin-bottom:10px;
              background:#fafafa;border:1px solid #e6e6e6;border-radius:8px;
              cursor:pointer;}
  .answerList .No{flex:0 0 22px;font-weight:600;color:#333;line-height:1.5;}
  .answerList .answerInfo{flex:1 1 auto;min-width:0;}
  .answerList .answerInfo cc{display:block;}
  .answerList .answerInfo p{margin:0;line-height:1.5;word-break:break-word;}

  /* 选中态：真机实测未覆盖，这里沿用电脑版的 class 名，仅作「可判读」用 */
  .answerList.check_answer,.answerList.check_answer_dx{
      background:#e8f1ff;border-color:#5b9bff;}
  .answerList.check_answer .No,.answerList.check_answer_dx .No{color:#1a5fd0;}

  .completionList .editorItem{margin-bottom:10px;}
  .answer-input{width:100%;padding:12px;font-size:16px;border:1px solid #ddd;
                border-radius:8px;background:#fafafa;}

  .nav{position:fixed;left:0;right:0;bottom:0;display:flex;gap:8px;
       padding:10px;background:#fff;border-top:1px solid #e0e0e0;}
  .nav button{flex:1;padding:14px;border:none;border-radius:8px;
              font:600 15px/1 inherit;background:#eef0f2;color:#333;}
  .nav button:disabled{opacity:.4;}
  .nav #nextQuestion{background:#1e88e5;color:#fff;}
  /* 自检块会很长；不换行会把整页撑宽，截图上就看不到右边 */
  #selftest{background:#fff;border-radius:8px;padding:10px 12px;margin:10px 0 0;
            font:12px/1.7 ui-monospace,Consolas,monospace;
            white-space:pre-wrap;word-break:break-all;overflow-wrap:anywhere;}
</style>
</head>
<body>

<div class="simhdr">
  <b>仿真器</b> bind=<b id="bindName">__BIND__</b><br>
  __BIND_NOTE__<br>
  <span class="warn">本页不含拼图滑块</span>
  <span class="dim">（真机入口有；与「选项能否选中」无关，未仿真）</span><br>
  <span class="dim">单选题选项容器 class 真机未实测，本页按 .answerList 渲染。</span>
</div>

<div class="panel">
  <h4>① 绑定自检</h4>
  <div id="bindCheck" class="row">…</div>
</div>

<div class="panel">
  <h4>② 同一页面上的 before / after（点一下看差异）</h4>
  <div class="dim">先「重置」，再点「裸 .click()」，观察第 ③ 块；再「重置」，点「ksnTap 事件序列」。</div>
  <div class="btns">
    <button id="btnReset">重置</button>
  </div>
  <div class="btns">
    <button id="btnClick" class="click">裸 .click()</button>
    <button id="btnTapSrc" class="touch">ksnTap 源码版</button>
    <button id="btnTapFix" class="touch">ksnTap 修正版</button>
  </div>
  <div class="dim">三个按钮都把**当前这题**的正确答案当作要点的选项。</div>
  <div class="dim" id="tapDiag"></div>
</div>

<div class="panel">
  <h4>③ 卷面结果（每题：期望 / 实际 / 一致？）</h4>
  <div id="result">…</div>
</div>

<div id="examRoot"></div>

<div class="nav">
  <button id="preQuestion">上一题</button>
  <button id="nextQuestion">下一题</button>
</div>

<script>
// 期望答案表（服务端注入）
var SPEC = __SPEC__;
var BIND = '__BIND__';
var questions = SPEC.questions;
var cur = 0;

// ============================================================ 页面内自检
// 记录每个选项上真实挂上的监听器，直接显示出来 —— 不用猜。
window.__simListeners = {};   // name -> [event types]
function noteListener(name, type) {
  (window.__simListeners[name] = window.__simListeners[name] || []).push(type);
}

function lettersOf(v) { return Array.isArray(v) ? '' : String(v).toUpperCase().replace(/[^A-Z]/g, ''); }

// ============================================================ 渲染（与 sim_dom.js 同结构）
function el(tag, cls, text) {
  var e = document.createElement(tag);
  if (cls) e.className = cls;
  if (text != null) e.textContent = text;
  return e;
}

function bindRow(row, allRows, q) {
  function fire() { toggle(row, allRows, q); }
  if (BIND === 'click') {
    row.addEventListener('click', fire);                  noteListener(row.getAttribute('name'), 'click');
  } else if (BIND === 'touch') {
    // 真机：只认 touchstart + touchend。**没有 click 监听器。**
    // 所以 el.click() 派发的 click 事件在这里没有任何接收者。
    var touching = false;
    row.addEventListener('touchstart', function () { touching = true; });
    row.addEventListener('touchend', function () { if (touching) { touching = false; fire(); } });
    noteListener(row.getAttribute('name'), 'touchstart');
    noteListener(row.getAttribute('name'), 'touchend');
  } else if (BIND === 'both') {
    var guard = false;
    row.addEventListener('touchstart', function () {});
    row.addEventListener('touchend', function () {
      guard = true; fire();
      setTimeout(function () { guard = false; }, 0);
    });
    row.addEventListener('click', function () { if (!guard) fire(); });
    noteListener(row.getAttribute('name'), 'touchstart');
    noteListener(row.getAttribute('name'), 'touchend');
    noteListener(row.getAttribute('name'), 'click');
  } else {
    row.addEventListener('touchstart', function () {});
    row.addEventListener('touchend', fire);
    row.addEventListener('click', fire);
    noteListener(row.getAttribute('name'), 'touchstart');
    noteListener(row.getAttribute('name'), 'touchend');
    noteListener(row.getAttribute('name'), 'click');
  }
}

function isMulti(q) {
  return q.multi !== undefined ? !!q.multi
    : (/多选/.test(q.typeName || '') || String(q.typeCode) === '1');
}

// 点之前先判「这一策略能点出什么」。单选要一次点击命中正确项；
// 多选要把每个正确字母各点一次。这里统一按「逐个点期望的选项」处理。
function tapAll(rows, fn) {
  for (var i = 0; i < rows.length; i++) fn(rows[i]);
}

function toggle(row, allRows, q) {
  var multi = isMulti(q);
  var cls = multi ? 'check_answer_dx' : 'check_answer';
  if (multi) {
    row.classList.toggle(cls);                        // 多选：再点一次取消
  } else {
    for (var i = 0; i < allRows.length; i++) allRows[i].classList.remove('check_answer');
    row.classList.add(cls);
  }
  renderResult();
}

function hidden(name, id, value) {
  var i = document.createElement('input');
  i.type = 'hidden'; i.name = name;
  if (id) i.id = id;
  i.value = value;
  return i;
}

function buildQuestion(q, total) {
  var box = el('div', 'answerMain questionWrap singleQuesId ans-cc-exam paddBot100');
  box.setAttribute('data', String(q.qid));

  box.appendChild(hidden('type' + q.qid, null, q.typeCode));
  box.appendChild(hidden('questionId', 'questionId', String(q.qid)));
  box.appendChild(hidden('typeName' + q.qid, null, q.typeName));
  var ht = document.createElement('input');
  ht.type = 'text'; ht.name = 'hidetext'; ht.style.display = 'none';
  box.appendChild(ht);
  box.appendChild(hidden('answers' + q.qid, 'answers' + q.qid, ''));

  var con = el('div', 'answerCon ');
  var pad = el('div', 'pad30');
  con.appendChild(pad); box.appendChild(con);

  var tit = el('div', 'tit');
  var flag = el('span', 'asFlagBtn');
  flag.appendChild(el('span', 'lb', '标记'));
  tit.appendChild(flag);
  tit.appendChild(el('h3', null, q.typeName + ' （共' + total + '题，' + (100 / total).toFixed(1) + '分）'));
  tit.appendChild(document.createTextNode(q.num + '.'));
  var sc = el('span', null, '（' + (100 / total).toFixed(1) + '分）');
  sc.style.color = '#999';
  tit.appendChild(sc);
  tit.appendChild(el('p', null, q.stem));
  pad.appendChild(tit);

  var rows = [];
  if (q.opts && q.opts.length) {
    for (var i = 0; i < q.opts.length; i++) {
      var o = q.opts[i];
      var row = el('div', (isMulti(q) ? 'mulChoice ' : '') + 'answerList radioList ');
      row.setAttribute('name', o.L);
      row.appendChild(el('span', 'No', o.L));           // 裸字母，无点号
      var ai = el('div', 'answerInfo');
      var cc = document.createElement('cc');
      cc.appendChild(el('p', null, o.text));
      ai.appendChild(cc);
      row.appendChild(ai);
      pad.appendChild(row);
      rows.push(row);
    }
    for (var b = 0; b < rows.length; b++) bindRow(rows[b], rows, q);
  } else {
    var cl = el('div', 'completionList');
    for (var k = 0; k < (q.blanks || 1); k++) {
      var item = el('div', 'editorItem');
      var inp = document.createElement('input');
      inp.type = 'text'; inp.className = 'answer-input';
      inp.placeholder = '第 ' + (k + 1) + ' 空';
      item.appendChild(inp);
      cl.appendChild(item);
    }
    pad.appendChild(cl);
  }
  return { box: box, rows: rows };
}

var built = null;
function render() {
  var root = document.getElementById('examRoot');
  root.innerHTML = '';
  built = buildQuestion(questions[cur], questions.length);
  root.appendChild(built.box);
  document.getElementById('preQuestion').disabled = (cur === 0);
  document.getElementById('nextQuestion').disabled = (cur === questions.length - 1);
  renderResult();
  renderBindCheck();
}

// ============================================================ 结果面板
function selectedLetters() {
  var out = [];
  for (var i = 0; i < built.rows.length; i++) {
    var r = built.rows[i];
    if (r.classList.contains('check_answer') || r.classList.contains('check_answer_dx')) {
      out.push(r.querySelector('.No').textContent.trim());
    }
  }
  return out.sort().join('');
}
function selectedBlanks() {
  var ins = built.box.querySelectorAll('input.answer-input');
  return Array.prototype.map.call(ins, function (el) { return (el.value || '').trim(); });
}
function fmt(v) { return Array.isArray(v) ? v.join(' | ') : (v === '' ? '（空）' : v); }

function renderResult() {
  var lines = [];
  for (var i = 0; i < questions.length; i++) {
    var q = questions[i];
    var exp = fmt(q.expect);
    if (i !== cur) {
      lines.push('<div class="row dim">#' + q.num + ' ' + q.typeName + ' 期望 ' + exp +
        ' <span class="dim">（不在本屏，单题翻页）</span></div>');
      continue;
    }
    var got = q.opts && q.opts.length ? selectedLetters() : selectedBlanks();
    var same;
    if (Array.isArray(q.expect)) {
      same = Array.isArray(got) && got.length === q.expect.length &&
        q.expect.every(function (v, k) { return (got[k] || '') === v; });
    } else {
      same = !Array.isArray(got) && got === String(q.expect).split('').sort().join('');
    }
    lines.push('<div class="row">#' + q.num + ' ' + q.typeName +
      ' &nbsp;期望 <b>' + exp + '</b> &nbsp;实际 <b class="' + (same ? 'ok' : 'bad') + '">' +
      fmt(got) + '</b> &nbsp;' + (same ? '<span class="ok">一致</span>' : '<span class="bad">不一致</span>') +
      '</div>');
  }
  document.getElementById('result').innerHTML = lines.join('');
}

function renderBindCheck() {
  var names = Object.keys(window.__simListeners);
  var types = {};
  names.forEach(function (n) {
    window.__simListeners[n].forEach(function (t) { types[t] = (types[t] || 0) + 1; });
  });
  var typeStr = Object.keys(types).map(function (t) { return t + '×' + types[t]; }).join('  ') || '（无）';
  var hasClick = !!types.click;
  var html = '';
  html += '<div class="row">选项上真实挂的监听器：<b>' + typeStr + '</b></div>';
  html += '<div class="row ' + (hasClick ? 'dim' : 'bad') + '">' +
    (hasClick ? '本页有 click 监听器 → el.click() 会改变选中态'
              : '本页<b>没有</b> click 监听器 → el.click() 派发的 click 没有任何接收者，选中态不变') +
    '</div>';
  document.getElementById('bindCheck').innerHTML = html;
}

// ============================================================ ksnTap 的三个版本
// ① 照 app.js 现状（三层：原生注入 → 合成 touch → 原生 click）。
//    本页没有 kaKsnBridge，所以第 ① 层不生效，实际只剩合成事件。
//    而合成 touch 把**普通对象**当 Touch → WebIDL 抛 TypeError → 被 try/catch 吞掉。
function ksnTap_source(elTarget) {
  if (!elTarget) return;
  var tapped = false;
  // ① 原生注入（本页没有 BRIDGE，恒不生效）
  try {
    if (window.BRIDGE && typeof window.BRIDGE.ksnNativeTap === 'function') {
      var r0 = elTarget.getBoundingClientRect();
      var cx0 = r0.left + r0.width / 2, cy0 = r0.top + r0.height / 2;
      if (cx0 > 0 && cy0 > 0) { window.BRIDGE.ksnNativeTap(cx0, cy0); tapped = true; }
    }
  } catch (_) {}
  // ② 合成事件序列
  try {
    var rc = elTarget.getBoundingClientRect();
    var cx = rc.left + rc.width / 2, cy = rc.top + rc.height / 2;
    var mo = { bubbles: true, cancelable: true, view: window, button: 0,
               clientX: cx, clientY: cy, screenX: cx, screenY: cy, pageX: cx, pageY: cy };
    try {
      var mkT = function (type) {
        var t = { identifier: Date.now(), target: elTarget,
                  clientX: cx, clientY: cy, pageX: cx, pageY: cy, screenX: cx, screenY: cy };
        return new TouchEvent(type, { bubbles: true, cancelable: true,
          touches: type === 'touchend' ? [] : [t],
          targetTouches: type === 'touchend' ? [] : [t],
          changedTouches: [t] });
      };
      elTarget.dispatchEvent(mkT('touchstart'));
      elTarget.dispatchEvent(mkT('touchend'));
    } catch (_) {}
    try { elTarget.dispatchEvent(new MouseEvent('mousedown', mo)); } catch (_) {}
    try { elTarget.dispatchEvent(new MouseEvent('mouseup', mo)); } catch (_) {}
    try { elTarget.dispatchEvent(new MouseEvent('click', mo)); } catch (_) {}
  } catch (_) {}
  // ③ 原生 click 兜底
  try { elTarget.click(); } catch (_) {}
  return tapped;
}

// ② 只为「合成事件」这一层修正两处：
//      · touch 用 new Touch() 造真 Touch 对象
//      · click 只派发一次（源码 MouseEvent("click") + el.click() = 两次 → 多选被翻回去）
function ksnTap_synthFixed(elTarget) {
  if (!elTarget) return { touch: false, err: '' };
  var rc = elTarget.getBoundingClientRect();
  var cx = rc.left + rc.width / 2, cy = rc.top + rc.height / 2;
  var mo = { bubbles: true, cancelable: true, view: window, button: 0,
             clientX: cx, clientY: cy, screenX: cx, screenY: cy, pageX: cx, pageY: cy };
  var out = { touch: false, err: '' };
  try {
    var t = new Touch({ identifier: Date.now(), target: elTarget,
                        clientX: cx, clientY: cy, pageX: cx, pageY: cy, screenX: cx, screenY: cy });
    elTarget.dispatchEvent(new TouchEvent('touchstart', { bubbles: true, cancelable: true,
      touches: [t], targetTouches: [t], changedTouches: [t] }));
    elTarget.dispatchEvent(new TouchEvent('touchend', { bubbles: true, cancelable: true,
      touches: [], targetTouches: [], changedTouches: [t] }));
    out.touch = true;
  } catch (e) { out.err = e.message; }
  try { elTarget.dispatchEvent(new MouseEvent('mousedown', mo)); } catch (_) {}
  try { elTarget.dispatchEvent(new MouseEvent('mouseup', mo)); } catch (_) {}
  try { elTarget.dispatchEvent(new MouseEvent('click', mo)); } catch (_) {}   // 只这一次
  return out;
}

// 从期望答案找到「应该点哪些选项元素」。
// 字母解析**必须**跟 app.js 的 _lettersOf 一致：整串都是 A-H 才算字母答案。
// 否则 "#include <stdio.h>" 会被粗暴地 strip 成 "INCLUDESTDIOH" 而误当成字母。
function lettersOf(v) {
  if (Array.isArray(v)) return [];
  var s = String(v).trim();
  if (!s) return [];
  s = s.replace(/^(?:正确)?(?:答案|选项)\s*[:：]?\s*/i, '').replace(/^选\s*/i, '');
  s = s.replace(/^[（(【\[]\s*/, '').replace(/\s*[）)】\]]$/, '');
  var t = s.replace(/[,，、;；\/|＋+\s]+/g, '');
  if (!t || !/^[A-Ha-h]+$/.test(t)) return [];      // 不是纯字母答案
  var seen = {}, out = [];
  for (var i = 0; i < t.length; i++) {
    var c = t.charAt(i).toUpperCase();
    if (!seen[c]) { seen[c] = 1; out.push(c); }
  }
  return out;
}

function targetRows(q) {
  if (!q.opts || !q.opts.length) return [];
  var Ls = lettersOf(q.answer);
  var out = [];
  if (Ls.length) {
    for (var i = 0; i < Ls.length; i++) {
      for (var j = 0; j < built.rows.length; j++) {
        if (built.rows[j].getAttribute('name') === Ls[i]) { out.push(built.rows[j]); break; }
      }
    }
    return out;
  }
  // 判断题 / 选项原文答案：按选项正文匹配（完全相等优先，其次包含）
  var want = String(q.answer).trim();
  var exact = [], loose = [];
  for (var k = 0; k < built.rows.length; k++) {
    var tx = built.rows[k].querySelector('.answerInfo').textContent.trim();
    if (tx === want) exact.push(built.rows[k]);
    else if (tx.indexOf(want) >= 0 || want.indexOf(tx) >= 0) loose.push(built.rows[k]);
  }
  return exact.length ? exact : loose;
}

function resetSelection() {
  for (var i = 0; i < built.rows.length; i++) {
    built.rows[i].classList.remove('check_answer', 'check_answer_dx');
  }
  var ins = built.box.querySelectorAll('input.answer-input');
  Array.prototype.forEach.call(ins, function (x) { x.value = ''; });
  renderResult();
}

document.getElementById('btnReset').onclick = resetSelection;
document.getElementById('btnClick').onclick = function () {
  var q = questions[cur], rows = targetRows(q);
  if (!rows.length) { flash('本题没有可点的选项（填空请用 verify_sim.js）'); return; }
  tapAll(rows, function (r) { r.click(); });   // ← 只有这一句。这就是「修前」的做法。
  renderResult();
  flash('裸 .click() 已执行 → 看第 ③ 块');
};
document.getElementById('btnTapSrc').onclick = function () {
  var q = questions[cur], rows = targetRows(q);
  if (!rows.length) { flash('本题没有可点的选项'); return; }
  var before = selectedLetters();
  tapAll(rows, ksnTap_source);
  renderResult();
  var after = selectedLetters();
  // 关键诊断：touch 分支到底有没有成功派发出去
  var diag = document.getElementById('tapDiag');
  var touchWorks = false;
  try {
    var probe = document.createElement('div');
    document.body.appendChild(probe);
    var tt = new Touch({ identifier: 1, target: probe, clientX: 1, clientY: 1 });
    new TouchEvent('touchstart', { bubbles: true, touches: [tt], targetTouches: [tt], changedTouches: [tt] });
    touchWorks = true;
    probe.remove();
  } catch (e) { touchWorks = false; }
  diag.innerHTML = '源码版执行完：选中 ' + (before || '空') + ' → <b>' + (after || '空') + '</b>' +
    '<br>本浏览器能否用 new Touch() 造 Touch 对象：<b class="' + (touchWorks ? 'ok' : 'bad') + '">' +
    (touchWorks ? '可以' : '不可以') + '</b>' +
    (touchWorks ? '<br><span class="bad">但源码把普通对象当 Touch → TouchEvent 构造函数抛 TypeError，' +
      '整段 touch 派发被 try/catch 静默吞掉 → 实际只剩 mousedown/mouseup/click + el.click()</span>' : '');
  flash('ksnTap 源码版已执行');
};
document.getElementById('btnTapFix').onclick = function () {
  var q = questions[cur], rows = targetRows(q);
  if (!rows.length) { flash('本题没有可点的选项'); return; }
  var before = selectedLetters();
  var res = { touch: false, err: '' };
  tapAll(rows, function (r) { res = ksnTap_synthFixed(r); });
  renderResult();
  var after = selectedLetters();
  var diag = document.getElementById('tapDiag');
  diag.innerHTML = '修正版执行完：选中 ' + (before || '空') + ' → <b>' + (after || '空') + '</b>' +
    '<br>touch 序列派发：<b class="' + (res.touch ? 'ok' : 'bad') + '">' +
    (res.touch ? '成功' : '失败 ' + res.err) + '</b>' +
    '<br>click 只派发<b>一次</b>（源码派发两次 → click 绑定页面上多选会被翻回去）';
  flash('ksnTap 修正版已执行');
};
function flash(msg) {
  var d = document.createElement('div');
  d.textContent = msg;
  d.style.cssText = 'position:fixed;left:50%;top:12px;transform:translateX(-50%);' +
    'background:#333;color:#fff;padding:8px 14px;border-radius:20px;font-size:13px;z-index:9';
  document.body.appendChild(d);
  setTimeout(function () { d.remove(); }, 1200);
}

document.getElementById('preQuestion').onclick = function () { if (cur > 0) { cur--; render(); } };
document.getElementById('nextQuestion').onclick = function () {
  if (cur < questions.length - 1) { cur++; render(); }
};

window.getTheNextQuestion = function () { document.getElementById('nextQuestion').click(); };
window.examConfig = { endTime: Date.now() + 3600 * 1000, snapshot: {}, webLifecycle: {} };
window.examEndTime = Date.now() + 3600 * 1000;

render();

// ============================================================ 自动化自检
// ?selftest=1 → 在**真实浏览器引擎**里跑一遍 before/after，把结果写进 DOM。
// 配合 `chrome --headless --dump-dom` 就能离线取到结果，不必手点。
// 这比单靠 node 的 DOM 桩更有说服力：验证的是同一个页面在真 Blink 里的行为。
if (/[?&]selftest=1/.test(location.search)) {
  var lines = [];
  function pad(s, n) {
    s = String(s); var w = 0;
    for (var i = 0; i < s.length; i++) w += s.charCodeAt(i) > 255 ? 2 : 1;
    while (w < n) { s += ' '; w++; }
    return s;
  }
  // 先报清楚：这个浏览器能不能用 new Touch() 造 Touch 对象
  var canTouchCtor = false, touchErr = '';
  try {
    var probe = document.createElement('div');
    document.body.appendChild(probe);
    var pt = new Touch({ identifier: 1, target: probe, clientX: 1, clientY: 1 });
    new TouchEvent('touchstart', { bubbles: true, touches: [pt], targetTouches: [pt], changedTouches: [pt] });
    canTouchCtor = true;
    probe.remove();
  } catch (e) { touchErr = e.message; }

  lines.push('bind=' + BIND);
  lines.push('new Touch() 可用=' + canTouchCtor + (touchErr ? '  错误=' + touchErr : ''));
  lines.push(pad('题', 5) + pad('题型', 9) + pad('期望', 10) +
             pad('裸.click()', 13) + pad('ksnTap现状', 13) + '合成修正');
  for (var qi = 0; qi < questions.length; qi++) {
    var q = questions[qi];
    cur = qi; render();
    if (!q.opts || !q.opts.length) {
      lines.push(pad('#' + q.num, 5) + pad(q.typeName, 9) + pad(fmt(q.expect), 10) +
        pad('(填空,不测)', 13) + pad('(填空,不测)', 13) + '(填空,不测)');
      continue;
    }
    var trs = targetRows(q);
    var expStr = fmt(q.expect);
    function mark(v) { return v === expStr ? v + ' ✔' : (v || '空') + ' ✘'; }

    resetSelection(); tapAll(trs, function (r) { r.click(); });   var a = selectedLetters();
    resetSelection(); tapAll(trs, ksnTap_source);                 var b = selectedLetters();
    resetSelection(); tapAll(trs, function (r) { ksnTap_synthFixed(r); }); var c = selectedLetters();

    lines.push(pad('#' + q.num, 5) + pad(q.typeName, 9) + pad(expStr, 10) +
      pad(mark(a), 13) + pad(mark(b), 13) + mark(c));
  }
  resetSelection();
  cur = 0; render();
  var out = document.createElement('pre');
  out.id = 'selftest';
  out.textContent = lines.join('\n');
  document.body.appendChild(out);
  console.log('[SIM-SELFTEST]\n' + lines.join('\n'));
}
console.log('[SIM] bind=' + BIND + ' questions=' + questions.length);
</script>
</body>
</html>'''


def render_page(bind):
    html = (PAGE
            .replace('__BIND__', bind)
            .replace('__BIND_NOTE__', BIND_NOTE[bind])
            .replace('__SPEC__', json.dumps(SPEC, ensure_ascii=False)))
    return html


class Handler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        u = urlparse(self.path)
        if u.path in ('/favicon.ico',):
            self.send_response(204)
            self.end_headers()
            return
        qs = parse_qs(u.query)
        bind = (qs.get('bind') or [DEFAULT_BIND])[0]
        if bind not in BINDS:
            self.send_response(400)
            self.send_header('Content-Type', 'text/plain; charset=utf-8')
            self.end_headers()
            self.wfile.write(('未知 bind=%s，可选：%s' % (bind, ' / '.join(BINDS))).encode('utf-8'))
            return
        body = render_page(bind).encode('utf-8')
        self.send_response(200)
        self.send_header('Content-Type', 'text/html; charset=utf-8')
        self.send_header('Content-Length', str(len(body)))
        self.send_header('Cache-Control', 'no-store')
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, fmt, *args):
        sys.stderr.write('[SIM] %s\n' % (self.path[:120],))


def main():
    # Windows 控制台默认 GBK，中文与箭头会崩在 print 上
    try:
        sys.stdout.reconfigure(encoding='utf-8', errors='replace')
        sys.stderr.reconfigure(encoding='utf-8', errors='replace')
    except Exception:
        pass

    socketserver.TCPServer.allow_reuse_address = True
    with socketserver.ThreadingTCPServer(('0.0.0.0', PORT), Handler) as httpd:
        print('=' * 70)
        print('手机 WebView 等价考试页仿真器')
        print('  题数：%d（单选3 / 多选2 / 判断2 / 填空1）' % len(QUESTIONS))
        print('  结构来源：work/REAL_DOM.md §10 真机 realdom 实测')
        print('  监听 0.0.0.0:%d' % PORT)
        print()
        print('  本机浏览器：')
        print('    http://127.0.0.1:%d/?bind=touch    ← 真机行为（默认）' % PORT)
        print('    http://127.0.0.1:%d/?bind=click    ← 对照：裸 .click() 能成功' % PORT)
        print('    http://127.0.0.1:%d/?bind=both     ← 两者都绑 + 页面防重' % PORT)
        print()
        print('  页面里点「裸 .click()」和「ksnTap 事件序列」两个按钮即可肉眼看到差异。')
        print()
        print('  手机/模拟器（让学习通 WebView 自己加载）：')
        print("    adb root && adb shell 'mount -o rw,remount /system'")
        print("    adb shell 'echo \"10.0.2.2 mooc1-api.chaoxing.com\" >> /system/etc/hosts'")
        print()
        print('  [!] 本页不含拼图滑块（真机考试入口有），滑块与答题无关故未仿真。')
        print('=' * 70)
        try:
            httpd.serve_forever()
        except KeyboardInterrupt:
            print('\n已停止')


if __name__ == '__main__':
    main()
