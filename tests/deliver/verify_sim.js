/**
 * verify_sim.js —— 在「手机 WebView 等价」的考试页仿真上跑 app.js 的真实回填函数
 *
 * 与 tests/exam_fix_test.js 同一套思路：**把 app.js 里的真函数原样抠出来跑**，
 * 不重写逻辑、不桩掉内部实现。区别是这里用的 DOM 桩（tests/deliver/sim_dom.js）
 * 会**真的派发事件**：
 *
 *   · el.click()   → 只派发 click（跟浏览器一致）        ← 现有桩只 +1 计数器
 *   · ksnTap(el)   → touchstart/touchend/mousedown/mouseup/click
 *
 * 所以「页面只绑 touchend」这件事第一次能被测出来。
 *
 * 三个变量独立扫描：
 *   绑定方式  bind  = click | touch | both       （真机 = touch）
 *   点击实现  tap   = before(裸 .click()) | now(源码现状) | judge(判断题改走选择题)
 *   TouchEvent 构造器 = on | off（off 模拟老 WebView，ksnTap 静默失效）
 *
 * 用法：
 *   node tests/deliver/verify_sim.js            # 全矩阵
 *   node tests/deliver/verify_sim.js -v         # 额外打印每题细节
 *   node tests/deliver/verify_sim.js --json     # 机器可读结果
 */
'use strict';
const fs = require('fs');
const path = require('path');
const SimDom = require('./sim_dom.js');

const HERE = __dirname;
const ROOT = path.resolve(HERE, '..', '..');
const APPJS = path.join(ROOT, 'KSNStudy', 'src', 'assets', 'app.js');
const SPEC = JSON.parse(fs.readFileSync(path.join(HERE, 'sim_questions.json'), 'utf8'));

const VERBOSE = process.argv.includes('-v') || process.argv.includes('--verbose');
const AS_JSON = process.argv.includes('--json');

const src = fs.readFileSync(APPJS, 'utf8');

// ------------------------------------------------------------ 源码切片
// 比 exam_fix_test.js 的裸大括号计数稳一点：跳过字符串、模板串与注释，
// 免得题干里的中文标点 / 正则里的括号影响配对。
function scanBlock(s, open) {
  let d = 0;
  for (let i = open; i < s.length; i++) {
    const c = s[i];
    if (c === '"' || c === "'" || c === '`') {          // 跳过字符串
      const q = c;
      i++;
      while (i < s.length) {
        if (s[i] === '\\') { i += 2; continue; }
        if (s[i] === q) break;
        i++;
      }
      continue;
    }
    if (c === '/' && s[i + 1] === '/') { while (i < s.length && s[i] !== '\n') i++; continue; }
    if (c === '/' && s[i + 1] === '*') { i = s.indexOf('*/', i + 2); if (i < 0) return -1; i++; continue; }
    if (c === '{') d++;
    else if (c === '}') { d--; if (d === 0) return i + 1; }
  }
  return -1;
}

function sliceRaw(src, startRe) {
  const re = new RegExp(startRe);
  const m = re.exec(src);
  if (!m) throw new Error('切片失败: ' + startRe);
  const open = src.indexOf('{', m.index + m[0].length - 1);
  const end = scanBlock(src, open);
  if (end < 0) throw new Error('花括号不配对: ' + startRe);
  return src.slice(m.index, end);
}

function sliceVarStr(src, name) {
  const m = new RegExp('\\n\\s*var\\s+' + name + '\\s*=').exec(src);
  if (!m) throw new Error('找不到 var ' + name);
  const semi = src.indexOf(';', m.index);
  return src.slice(m.index, semi + 1);
}

// __ksnAutoFill 的函数体（'window.__ksnAutoFill=function(...){...}' → 'function(...){...}'）
function sliceAutoFill(src) {
  const m = /\n\s*window\.__ksnAutoFill\s*=\s*function\s*\(/.exec(src);
  if (!m) throw new Error('找不到 __ksnAutoFill');
  const open = src.indexOf('{', m.index + m[0].length - 1);
  const end = scanBlock(src, open);
  if (end < 0) throw new Error('__ksnAutoFill 花括号不配对');
  const head = src.lastIndexOf('function', open);
  return src.slice(head, end);
}

const DEPS = [
  sliceVarStr(src, 'QBOX_SEL'),
  sliceRaw(src, '\n\\s*function\\s+qtype\\s*\\('),
  sliceRaw(src, '\n\\s*function\\s+qOptionElsByStructure\\s*\\('),
  sliceRaw(src, '\n\\s*function\\s+qOptionEls\\s*\\('),
  sliceRaw(src, '\n\\s*function\\s+qOptionLetter\\s*\\('),
  sliceRaw(src, '\n\\s*function\\s+qOptionText\\s*\\(')
].join('\n');

const AUTOFILL = sliceAutoFill(src);

// ------------------------------------------------------------ 点击实现变体
// 全部只在内存里改抠出来的那份副本，**不动 KSNStudy/src**。
const TAPS = {
  // 「现状」：app.js 现在的写法，一字不改（含 ①原生注入 ②合成事件 ③原生 click）
  now: (body) => body,
  // 「修前」：把三处 ksnTap 调用换回裸 .click()（今天加 ksnTap 之前的样子）。
  // 用正则按形状替换，不写死行号 —— app.js 正在被别人改，行号会漂。
  before: (body) => body
    .replace(/ksnTap\((grp\.spans\[[a-z0-9]+\])\)/g, '__oldClick($1)')
    .replace(/ksnTap\(_el\)/g, '__oldClick(_el)'),
  // 「只做合成 touch」：去掉 ①原生注入，只保留 ②合成事件序列 + ③原生 click。
  // 用来单独观察「isTrusted 不通过」这一层 —— 真机上合成事件能不能生效。
  synthOnly: (body) => body.replace(
    /if\(BRIDGE && typeof BRIDGE\.ksnNativeTap==="function" && el\.getBoundingClientRect\)\{/,
    'if(false && BRIDGE && typeof BRIDGE.ksnNativeTap==="function" && el.getBoundingClientRect){'
  ),
  // 「合成 touch 写正确」：touch 用 new Touch() 造真 Touch 对象，click 只派发一次。
  // 源码的 mkT 把普通对象塞进 changedTouches → WebIDL 要求 sequence<Touch> → 直接抛 TypeError。
  touchFix: (body) => body.replace(
    /var t=\{identifier:Date\.now\(\),target:el,clientX:cx,clientY:cy,pageX:cx,pageY:cy,screenX:cx,screenY:cy\};/,
    'var t=new Touch({identifier:Date.now(),target:el,clientX:cx,clientY:cy,pageX:cx,pageY:cy,screenX:cx,screenY:cy});'
  ),
  // 「click 只派发一次」：删掉 ③ 的 el.click()（② 里已经派发过 MouseEvent("click")）
  oneClick: (body) => body.replace(
    /\/\/ ③ 原生 click 兜底\s*\n\s*try\{ el\.click\(\); \}catch\(_\)\{\}/,
    '/* ③ 原生 click 已由上面的 MouseEvent("click") 代表，删掉避免双 toggle */'
  ),
  // 「合成两处都修（无原生注入）」：touchFix + oneClick，并去掉原生注入
  allSynth: (body) => TAPS.synthOnly(TAPS.oneClick(TAPS.touchFix(body))),
  // 「合成两处修 + 判断题下放」
  full: (body) => TAPS.judge(TAPS.allSynth(body)),
  // 「诊断」：把判断题分支短路，让它落到选择题逻辑（验证判断题不动的原因）
  judge: (body) => body.replace(/if\(gtype==="judge"\)\{/, 'if(gtype==="judge"&&false){')
};
// ------------------------------------------------------------ 补丁完整性自检
// app.js 正在被别人改，所以我那些「字符串替换」的补丁很可能某天就悄悄失效，
// 失效后矩阵会全部变成同一个数字，看起来像「结论变了」，其实是补丁没打上。
// 这里逐个补丁对比 before/after，没变动就报出来。
function patchReport() {
  const out = [];
  const base = AUTOFILL;
  const probe = (name, from, to, expectChanged) => {
    const a = from(base);
    const b = from(a);
    const changed = a !== base;
    const idempotent = a === b;
    out.push({
      patch: name, changed, idempotent,
      ok: changed === expectChanged && idempotent,
      note: changed
        ? (idempotent ? '' : '不确定：重复应用还会继续变')
        : '没打上（源码形状变了？）'
    });
  };
  const tapCalls = /ksnTap\(grp\.spans\[|ksnTap\(_el\)/.test(base);
  out.push({
    patch: '源码里仍有 ksnTap 选项调用', changed: tapCalls, idempotent: true,
    ok: tapCalls, note: tapCalls ? '' : '选项点击已不是 ksnTap，before/now 两列会重合'
  });
  for (const [name, expectChanged] of [['before', true], ['synthOnly', true],
    ['touchFix', true], ['oneClick', true], ['judge', true]]) {
    probe(name, TAPS[name], null, expectChanged);
  }
  return out;
}

// ------------------------------------------------------------ 沙箱
function makeRun(tapName, opts) {
  opts = opts || {};
  let body = AUTOFILL;
  const patched = TAPS[tapName](body);
  const changed = patched !== body;

  const prelude = [
    'var __oldClick=function(el){ if(el&&el.click) el.click(); };',
    'var __log=[];'
  ].join('\n');

  const code = DEPS + '\n' + prelude + '\nvar __fn=' + patched + ';\n' +
    'return {fill:__fn, srcChanged:' + changed + ', log:__log};';

  // TouchEvent 传 null 就是「这个 WebView 没有 TouchEvent 构造器」
  const factory = new Function('document', 'window', 'setNativeValue', 'setMsg', 'CFG',
    'TouchEvent', 'MouseEvent', 'Event', 'Touch', code);

  return function run(doc, page) {
    const win = { document: doc, getComputedStyle: () => ({}) };
    const setNativeValue = (el, val) => {
      el.value = val;
      try { el.dispatchEvent(new Event('input', { bubbles: true })); } catch (_) {}
      try { el.dispatchEvent(new Event('change', { bubbles: true })); } catch (_) {}
    };
    const setMsg = () => {};
    const sb = factory(doc, win, setNativeValue, setMsg, {},
      opts.noTouchCtor ? null : SimDom.TouchEvent,
      SimDom.MouseEvent, SimDom.Event, SimDom.Touch);
    return { fill: sb.fill, log: sb.log };
  };
}

// ------------------------------------------------------------ 期望答案
// 后端下发的 answers 数组（qid 由 scan() 按 DOM 顺序生成 → q0..qN）
function answersFor(list) {
  return list.map((q, i) => ({ qid: 'q' + i, value: q.answer }));
}
function flatAnswers(q) {
  return Array.isArray(q.answer) ? q.answer : [q.answer];
}

// 逐题跑：单题翻页 → 每屏只放一道题（复刻真机 task-exam 的一屏一题）
// 每题都用**全新的 document**，避免上一题的节点泄漏到这一题。
function runOne(makeRunner, bind, q, opts) {
  opts = opts || {};
  const doc = new SimDom.Dom();
  const page = SimDom.buildExam(doc, [q], { bind, trustedOnly: !!opts.trustedOnly });
  page.goto(0);
  // _pickAnswerFor：1 题 1 答案 + 1 组 → 直接给这一题，所以答案里只放它自己
  const ans = flatAnswers(q).map((v, k) => ({ qid: 'q' + k, value: v }));
  let ret;
  try { ret = makeRunner(doc, page).fill(ans); } catch (e) { return { err: '' + e }; }
  const got = q.opts && q.opts.length ? page.selectedLetters() : page.selectedBlanks();
  return { ret: ret, got: got, blocked: page.blocked };
}

function eqExpected(q, got) {
  if (Array.isArray(q.expect)) {
    return Array.isArray(got) && got.length === q.expect.length &&
      q.expect.every((v, i) => ('' + (got[i] || '')).trim() === v);
  }
  // 字母串：按集合比（顺序不重要），但必须完全一致
  if (Array.isArray(got)) return false;
  const a = ('' + got).split('').sort().join('');
  const b = ('' + q.expect).split('').sort().join('');
  return a === b;
}

// ------------------------------------------------------------ 跑矩阵
const BINDS = ['click', 'touch', 'both', 'both-naive'];
const TAP_LIST = [
  { key: 'before', label: '修前（选项裸 .click()）' },
  { key: 'now', label: '现状源码（ksnTap 三层）' },
  { key: 'synthOnly', label: '现状 + 去掉原生注入' },
  { key: 'touchFix', label: '现状 + touch 用真 Touch' },
  { key: 'oneClick', label: '现状 + click 只发一次' },
  { key: 'allSynth', label: '合成两处都修（无原生注入）' },
  { key: 'judge', label: '现状 + 判断题落到选择题' },
  { key: 'full', label: '合成两处修 + 判断题下放' }
];

function runMatrix(noTouchCtor, opts) {
  opts = opts || {};
  const rows = [];
  for (const tap of TAP_LIST) {
    for (const bind of BINDS) {
      const makeRunner = makeRun(tap.key, { noTouchCtor });
      const per = [];
      for (const q of SPEC.questions) {
        const r = runOne(makeRunner, bind, q, opts);
        per.push({
          num: q.num, typeName: q.typeName, stem: q.stem,
          expect: q.expect, got: r.got, ret: r.ret, err: r.err,
          ok: !r.err && eqExpected(q, r.got)
        });
      }
      rows.push({
        tap: tap.key, tapLabel: tap.label, bind, noTouchCtor: !!noTouchCtor,
        per, pass: per.filter(p => p.ok).length, total: per.length
      });
    }
  }
  return rows;
}

const rows = runMatrix(false);
const rowsNoTouch = runMatrix(true);

// ------------------------------------------------------------ 输出
function fmtLetter(v) {
  var s;
  if (Array.isArray(v)) s = v.map(x => x || '∅').join(' | ');
  else s = (v === '' ? '（空）' : v);
  return trunc(s, 16);
}
function fmtExpect(q) {
  var s = Array.isArray(q) ? q.join(' | ') : q;
  return trunc(s, 10);
}
// 截到指定显示宽度（中文算 2），超出用 … 收尾。只为表格对齐，不影响断言。
function trunc(s, n) {
  s = '' + s;
  if (pad(s, 0).length <= 0) return s;
  var w = 0, out = '';
  for (var i = 0; i < s.length; i++) {
    var cw = s.charCodeAt(i) > 255 ? 2 : 1;
    if (w + cw > n - 1) return out + '…';
    out += s[i]; w += cw;
  }
  return s;
}

if (AS_JSON) {
  console.log(JSON.stringify({ rows, rowsNoTouch, questions: SPEC.questions }, null, 2));
  process.exit(0);
}

const B = '\u2550'.repeat(74);
console.log('\n' + B);
console.log('手机 WebView 等价考试页仿真 · 回填验证');
console.log(B);
console.log('源码   : ' + path.relative(ROOT, APPJS) + '  (' + src.length + ' B)');
console.log('题数   : ' + SPEC.questions.length +
  '（单选3 / 多选2 / 判断2 / 填空1，含 6 选项 A-F 与「正文就是字母 C」的歧义题）');
console.log('DOM 桩 : tests/deliver/sim_dom.js（真事件派发，click() 只派发 click）');
console.log('');

// ---- 主表
console.log('【主矩阵】绑定方式 × 点击实现');
console.log('-'.repeat(76));
console.log(pad('点击实现', 32) + pad('绑定', 12) + pad('逐题一致', 10) + '未选中');
for (const r of rows) {
  const ok = r.pass === r.total;
  const bad = r.per.filter(p => !p.ok).map(p => '#' + p.num).join(',');
  console.log(pad(r.tapLabel, 32) + pad(r.bind, 12) + pad(r.pass + '/' + r.total, 10) +
    (ok ? '—' : bad));
}
console.log('');
console.log('  bind=click      选项只绑 click（老式桌面页 / 之前所有复现器）');
console.log('  bind=touch      选项只绑 touchstart+touchend  ← 真机');
console.log('  bind=both       两者都绑且页面自己防重（真实 H5 的常规写法）');
console.log('  bind=both-naive 两者都绑且不防重（一次触摸 = toggle 两次）');
console.log('');

// ---- 逐题明细
function detail(sel, title) {
  if (!sel) return;
  console.log('【逐题明细】' + (title || sel.tapLabel + ' × bind=' + sel.bind));
  console.log('-'.repeat(76));
  console.log(pad('题', 5) + pad('题型', 9) + pad('期望', 10) + pad('实际选中', 20) + pad('返回', 6) + '结论');
  for (const p of sel.per) {
    console.log(pad('#' + p.num, 5) + pad(p.typeName, 9) + pad(fmtExpect(p.expect), 10) +
      pad(fmtLetter(p.got), 20) + pad('' + p.ret, 6) + (p.ok ? 'PASS' : 'FAIL') +
      (p.err ? '  ERR ' + p.err : ''));
  }
  console.log('');
}
detail(R2('before', 'touch'));
detail(R2('now', 'touch'));
detail(R2('now', 'click'), '现状源码 × bind=click（对照：桌面式绑定）');
detail(R2('full', 'touch'), '合成两处修 + 判断题下放 × bind=touch');

// ============================================================ 结论区
function R2(tap, bind) { return rows.find(r => r.tap === tap && r.bind === bind); }
const beforeTouch = R2('before', 'touch');
const nowTouch = R2('now', 'touch');
const nowClick = R2('now', 'click');
const beforeClick = R2('before', 'click');
const synthTouch = R2('allSynth', 'touch');
const fullTouch = R2('full', 'touch');
const fullClick = R2('full', 'click');
const fullNaive = R2('full', 'both-naive');

console.log(B);
console.log('结论（每条都由上面的矩阵直接支撑，不是推演）');
console.log(B);

// ① 复现 touch 绑定打不动
const b0 = beforeTouch.per.filter(p => !p.ok && p.ret > 0);
console.log('① 复现「选项没选中」——键鼠式 .click() 打不动 touch 绑定页');
console.log('   bind=touch + 修前：卷面 ' + beforeTouch.pass + '/' + beforeTouch.total +
  '，而 __ksnAutoFill 仍返回 ' + sumRet(beforeTouch) + '（>0）');
for (const p of b0) {
  console.log('     #' + p.num + ' ' + pad(p.typeName, 9) + '返回=' + p.ret +
    '  期望=' + fmtExpect(p.expect) + '  卷面=' + fmtLetter(p.got));
}
console.log('   → 这正是真机日志「filled 1/1 但卷面一个没选」的形状：返回值与实际状态脱钩。');
console.log('   对照 bind=click + 修前：卷面 ' + beforeClick.pass + '/' + beforeClick.total +
  '（失败的只有判断题）→ 这个 bug 只在「绑定方式 = touch」时出现，');
console.log('   所以桌面 HTML 复现器（含 tests/deliver/exam_fixture_server.py）永远测不出来。');
console.log('');

// ② 现状源码
console.log('② 现状源码（ksnTap 三层：原生注入 → 合成 touch → 原生 click）');
console.log('   bind=touch：' + nowTouch.pass + '/' + nowTouch.total +
  '（与修前 ' + beforeTouch.pass + '/' + beforeTouch.total + ' 相同）');
const noBridge = (rows.find(r => r.tap === 'synthOnly' && r.bind === 'touch')).pass;
console.log('   本仿真没有 kaKsnBridge → ①原生注入那层不生效，只剩合成事件。');
console.log('   去掉原生注入后 bind=touch 仍是 ' + noBridge + '/' + nowTouch.total +
  ' → **在这张 touchend-only 页面上，ksnTap 一条都没点中**。');
console.log('');

// ③ 为什么合成 touch 没生效
console.log('③ 关键原因：合成 touch 在 WebIDL 层就抛异常了（不是页面不认）');
console.log('   源码 L1041-1049 的 mkT 把**普通 JS 对象**放进 touches/changedTouches：');
console.log('       var t={identifier:Date.now(),target:el,...};');
console.log('       return new TouchEvent(type,{...,changedTouches:[t]});');
console.log('   WebIDL 里 changedTouches 是 sequence<Touch>，传普通对象 → 构造函数抛 TypeError。');
console.log('   实测（本机 Chrome/Blink）：');
console.log('       TypeError: Failed to read the \'changedTouches\' property from');
console.log('                  \'TouchEventInit\': Failed to convert value to \'Touch\'.');
console.log('   而这两行包在 try{}catch(_){} 里 → 异常被静默吞掉 → touch 事件根本没发出去。');
console.log('   证据：本仿真对「touch 用 new Touch() 造对象」的补丁；');
console.log('     bind=touch 现状 ' + nowTouch.pass + '/' + nowTouch.total +
  ' → touchFix ' + R2('touchFix', 'touch').pass + '/' + nowTouch.total);
console.log('');

// ④ click 双派发
console.log('④ 隐患：ksnTap 对一次点击派发**两次** click');
console.log('   L1053 dispatchEvent(new MouseEvent("click")) + L1056 el.click()');
console.log('   在 bind=click 页面上 = 一次点击 toggle 两次 → 多选被翻回去：');
console.log('     bind=click：修前 ' + beforeClick.pass + '/' + beforeClick.total +
  ' → 现状 ' + nowClick.pass + '/' + nowClick.total);
console.log('     bind=both-naive：修前 ' + R2('before', 'both-naive').pass +
  ' → 现状 ' + R2('now', 'both-naive').pass);
console.log('   删掉末尾那次 el.click()：bind=click ' + R2('oneClick', 'click').pass +
  '/' + nowClick.total + '，both-naive ' + R2('oneClick', 'both-naive').pass + '/' + nowClick.total);
console.log('');

// ⑤ 判断题
const judgeNow = nowTouch.per.filter(p => p.typeName === '判断题');
const judgeShort = R2('judge', 'touch').per.filter(p => p.typeName === '判断题');
console.log('⑤ 隐患：判断题在**任何绑定下都不填** —— 与 touch/click 完全无关');
for (const p of judgeNow) {
  console.log('     #' + p.num + ' 判断题 期望=' + fmtExpect(p.expect) +
    ' 卷面=' + fmtLetter(p.got) + ' 返回=' + p.ret);
}
console.log('   原因：gtype==="judge" 时进判断题分支，用 /^(对|正确|√)/ 去匹配**选项全文**；');
console.log('         真实选项全文是 "A对"（.No 的 A + .answerInfo 的 对），_normText 后 "a对" 不中。');
console.log('         L1372 注释说「落不下去就往下走选择题逻辑」，但那是 } else {，');
console.log('         done=false 之后**没有代码落下去** → 整题被丢弃，返回 0。');
console.log('   验证：短路 if(gtype==="judge") 后判断题 ' +
  judgeShort.filter(p => p.ok).length + '/' + judgeShort.length + ' 通过（bind=touch）');
// 判断题的失败是**逻辑**问题，与绑定无关。要隔离它，得在「点击本身能成功」的
// 工况上验 —— bind=click 下裸 click 本来就能点中。
const judgeClick = nowClick.per.filter(p => p.typeName === '判断题');
const judgeClickShort = R2('judge', 'click').per.filter(p => p.typeName === '判断题');
const judgeFull = R2('full', 'click').per.filter(p => p.typeName === '判断题');
console.log('   在 bind=click（点击本身有效）上隔离验证：');
console.log('     现状     判断题 ' + judgeClick.filter(p => p.ok).length + '/' + judgeClick.length + ' 通过');
console.log('     只短路判断题分支  ' + judgeClickShort.filter(p => p.ok).length + '/' + judgeClickShort.length + ' 通过');
console.log('     两处都修          ' + judgeFull.filter(p => p.ok).length + '/' + judgeFull.length + ' 通过');
console.log('');

// ⑥ 全绿
console.log('⑥ 合成两处修好（真 Touch + 单次 click）+ 判断题下放：');
for (const bind of BINDS) {
  const r = R2('full', bind);
  console.log('   bind=' + pad(bind, 12) + r.pass + '/' + r.total +
    (r.pass === r.total ? '  PASS' : '  FAIL ← 见 ⑦'));
}
console.log('');

// ⑦ both-naive 无解
console.log('⑦ 已知无解：bind=both-naive（页面同时听 touch 与 click 且自己不防重）');
console.log('   一次完整触摸序列必然 toggle 两次。两处都修后仍是 ' +
  fullNaive.pass + '/' + fullNaive.total + '。');
console.log('   只能靠「点完读回选中态，不一致再补一次」的闭环兜，合成事件本身解决不了。');
console.log('');

// ⑧ 可信事件
console.log('⑧ 另一层（本仿真单独开关）：页面若用 ev.isTrusted 挡合成事件');
const trusted = runMatrix(false, { trustedOnly: true });
const tNow = trusted.find(r => r.tap === 'now' && r.bind === 'touch');
const tFull = trusted.find(r => r.tap === 'full' && r.bind === 'touch');
console.log('   原生注入不可用时（没有 bridge），就算把合成事件写对：');
console.log('     bind=touch 现状(trustedOnly) ' + tNow.pass + '/' + tNow.total +
  '，两处都修(trustedOnly) ' + tFull.pass + '/' + tFull.total);
console.log('   → 如果真机 H5 真的 checks isTrusted，那 JS 层**无论怎么写都点不动**，');
console.log('     必须走 kaKsnBridge.ksnNativeTap（系统注入 MotionEvent，isTrusted=true）。');
console.log('     这条我没有真机证据（没在真卷上验证过 isTrusted 的行为），');
console.log('     所以只作为「若真如此」的一层提示，不计入主断言。');
console.log('');

// ============================================================ 断言
const wrong = [];
function need(cond, msg) { if (!cond) wrong.push(msg); }

// 补丁完整性
const patches = patchReport();
const badPatch = patches.filter(p => !p.ok);
if (badPatch.length) {
  console.log('补丁完整性检查：');
  for (const p of patches) {
    console.log('  ' + (p.ok ? 'OK  ' : 'BAD ') + p.patch + (p.note ? '  ← ' + p.note : ''));
  }
  console.log('');
}
need(badPatch.length === 0, '补丁未能全部应用/幂等：' + badPatch.map(p => p.patch).join(', '));

// A. 复现
need(beforeTouch.pass < beforeTouch.total / 2,
  'A. bind=touch + 裸 .click() 应大面积失败，实际 ' + beforeTouch.pass + '/' + beforeTouch.total);
need(b0.length >= 4, 'A. 应复刻「返回值>0 但卷面空」，实际 ' + b0.length + ' 例');
// B. 对照
need(beforeClick.pass === beforeClick.total - 2,
  'B. bind=click + 裸 .click() 应只有 2 道判断题失败，实际 ' + beforeClick.pass + '/' + beforeClick.total);
// C. 现状源码在 touch 页面上也点不中（合成 touch 抛异常）
need(nowTouch.pass === beforeTouch.pass,
  'C. 现状源码在 bind=touch 上应与修前同为 ' + beforeTouch.pass + '，实际 ' + nowTouch.pass);
// D. 把 touch 用真 Touch 造 → touch 页面恢复
need(R2('touchFix', 'touch').pass > nowTouch.pass,
  'D. touch 改成 new Touch() 后 bind=touch 应改善，实际 ' + R2('touchFix', 'touch').pass);
// E. click 双派发在 click 绑定上造成多选失败
need(nowClick.pass < beforeClick.pass,
  'E. ksnTap 双 click 应在 bind=click 上造成新的多选失败');
need(R2('oneClick', 'click').pass > nowClick.pass,
  'E. 删掉多余 el.click() 后 bind=click 应恢复');
// F. 判断题（在 bind=click 上隔离，那里点击本身有效）
need(judgeClick.every(p => !p.ok), 'F. 判断题在 bind=click 下也应全部失败（逻辑问题）');
need(judgeClickShort.every(p => p.ok), 'F. 短路判断题分支后 bind=click 判断题应全部通过');
// G. 全绿 & both-naive 无解
need(fullTouch.pass === fullTouch.total, 'G. 两处都修后 bind=touch 应全绿');
need(fullClick.pass === fullClick.total, 'G. 两处都修后 bind=click 应全绿');
need(fullNaive.pass === fullNaive.total - 2,
  'G. bind=both-naive 两处都修后应仍失败 2 道多选，实际 ' + fullNaive.pass + '/' + fullNaive.total);

console.log(B);
if (wrong.length) {
  console.log('断言失败 ' + wrong.length + ' 条：');
  wrong.forEach(w => console.log('  - ' + w));
  console.log(B);
  process.exit(1);
}
console.log('断言全部通过：');
console.log('  ✔ 复现  touch 绑定下裸 .click() 打不动（返回>0、卷面空）');
console.log('  ✔ 对照  click 绑定下同一份代码正常 → 桌面复现器永远测不出这个 bug');
console.log('  ✔ 现状  ksnTap 在 touchend-only 页面上**也点不动**（合成 touch 构造就抛异常）');
console.log('  ✔ 修复  把 touch 换成 new Touch() + click 只发一次 → touch 页面全绿');
console.log('  ✔ 新发现 判断题在两种绑定下都不填 —— 与 touch 无关的独立 bug');
console.log('  已知未解：bind=both-naive（页面不防重）合成事件无解；');
console.log('           页面若 checks isTrusted，JS 层无解，只能走 kaKsnBridge.ksnNativeTap');
console.log(B + '\n');

function pad(s, n) {
  s = '' + s;
  let w = 0;
  for (const ch of s) w += ch.charCodeAt(0) > 255 ? 2 : 1;
  while (w < n) { s += ' '; w++; }
  return s;
}
function sumRet(r) { return r.per.reduce((a, p) => a + (p.ret || 0), 0); }
