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
  // 「修前」：今天加 ksnTap 之前的样子 —— 选项点裸 .click()
  before: (body) => body.replace(/ksnTap\((grp\.spans\[[a-z0-9]+\])\)/g, '__oldClick($1)'),
  // 「现状」：app.js 现在的写法，一字不改
  now: (body) => body,
  // 「现状 + 去重」：只删掉 ksnTap 末尾那次多余的 el.click()。
  // ksnTap 前面已经 dispatchEvent 过 MouseEvent('click') 了，末尾再 el.click()
  // 会让 click 监听器一次触摸里跑两次 → 多选 toggle 两次 = 取消选中。
  tap1: (body) => body.replace(
    /try\{ el\.dispatchEvent\(new MouseEvent\("click",mo\)\); \}catch\(_\)\{\}/,
    'try{ el.dispatchEvent(new MouseEvent("click",mo)); }catch(_){} /* no el.click() */'
  ).replace(/\n\s*try\{ el\.click\(\); \}catch\(_\)\{\}/, '\n        /* tap1: el.click() removed */'),
  // 「现状 + 去重 + 判断题下放」：两处独立 bug 都修掉，看能否全绿
  tap1judge: (body) => TAPS.judge(TAPS.tap1(body)),
  // 「诊断」：把判断题分支短路，让它落到选择题逻辑（验证判断题不动的原因）
  judge: (body) => body.replace(/if\(gtype==="judge"\)\{/, 'if(gtype==="judge"&&false){')
};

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
    'TouchEvent', 'MouseEvent', 'Event', code);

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
      SimDom.MouseEvent, SimDom.Event);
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
function runOne(makeRunner, bind, q) {
  const doc = new SimDom.Dom();
  const page = SimDom.buildExam(doc, [q], { bind });
  page.goto(0);
  // _pickAnswerFor：1 题 1 答案 + 1 组 → 直接给这一题，所以答案里只放它自己
  const ans = flatAnswers(q).map((v, k) => ({ qid: 'q' + k, value: v }));
  let ret;
  try { ret = makeRunner(doc, page).fill(ans); } catch (e) { return { err: '' + e }; }
  const got = q.opts && q.opts.length ? page.selectedLetters() : page.selectedBlanks();
  return { ret: ret, got: got };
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
  { key: 'now', label: '现状源码（ksnTap 事件序列）' },
  { key: 'tap1', label: '现状 + 去掉多余的 el.click()' },
  { key: 'judge', label: '现状 + 判断题落到选择题' },
  { key: 'tap1judge', label: '现状 + 两处都修' }
];

function runMatrix(noTouchCtor) {
  const rows = [];
  for (const tap of TAP_LIST) {
    for (const bind of BINDS) {
      const makeRunner = makeRun(tap.key, { noTouchCtor });
      const per = [];
      for (const q of SPEC.questions) {
        const r = runOne(makeRunner, bind, q);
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
  if (Array.isArray(v)) return v.map(x => x || '∅').join(' | ');
  return v === '' ? '（空）' : v;
}
function fmtExpect(q) {
  return Array.isArray(q) ? q.join(' | ') : q;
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
console.log('-'.repeat(74));
console.log(pad('点击实现', 30) + pad('绑定', 12) + pad('逐题一致', 10) + '未选中');
for (const r of rows) {
  const ok = r.pass === r.total;
  const bad = r.per.filter(p => !p.ok).map(p => '#' + p.num).join(',');
  console.log(pad(r.tapLabel, 30) + pad(r.bind, 12) + pad(r.pass + '/' + r.total, 10) +
    (ok ? '—' : bad));
}
console.log('');
console.log('  bind=click      选项只绑 click（老式桌面页 / 之前所有复现器）');
console.log('  bind=touch      选项只绑 touchstart+touchend  ← 真机，也直接复刻了 app.js 注释里的说法');
console.log('  bind=both       两者都绑且页面自己防重（真实 H5 的常规写法）');
console.log('  bind=both-naive 两者都绑且不防重（一次触摸 = toggle 两次）');
console.log('  期望：bind=touch 下「修前」大面积失败、「现状」只剩判断题失败');
console.log('');

// ---- 逐题明细
function detail(sel) {
  console.log('【逐题明细】' + sel.tapLabel + ' × bind=' + sel.bind);
  console.log('-'.repeat(74));
  console.log(pad('题', 5) + pad('题型', 9) + pad('期望', 10) + pad('实际选中', 16) + pad('返回', 6) + '结论');
  for (const p of sel.per) {
    console.log(pad('#' + p.num, 5) + pad(p.typeName, 9) + pad(fmtExpect(p.expect), 10) +
      pad(fmtLetter(p.got), 16) + pad('' + p.ret, 6) + (p.ok ? 'PASS' : 'FAIL') +
      (p.err ? '  ERR ' + p.err : ''));
  }
  console.log('');
}
detail(rows.find(r => r.tap === 'before' && r.bind === 'touch'));
detail(rows.find(r => r.tap === 'now' && r.bind === 'touch'));
detail(rows.find(r => r.tap === 'tap1judge' && r.bind === 'touch'));

// ============================================================ 结论区
const R = (tap, bind) => rows.find(r => r.tap === tap && r.bind === bind);
const beforeTouch = R('before', 'touch');
const nowTouch = R('now', 'touch');
const beforeClick = R('before', 'click');
const nowClick = R('now', 'click');
const fixedTouch = R('tap1judge', 'touch');
const fixedClick = R('tap1judge', 'click');
const fixedNaive = R('tap1judge', 'both');
const fixedNaive2 = R('tap1judge', 'both-naive');
const tap1Naive = R('tap1', 'both-naive');

console.log(B);
console.log('结论（每条都由上面的矩阵直接支撑，不是推演）');
console.log(B);

// 1) 复现 touch 绑定点不动
const b0 = beforeTouch.per.filter(p => !p.ok && p.ret > 0);
console.log('① 复现「选项没选中」——键鼠式 .click() 打不动 touch 绑定页');
console.log('   bind=touch + 修前：卷面 ' + beforeTouch.pass + '/' + beforeTouch.total +
  '，而 __ksnAutoFill 仍返回 ' + sumRet(beforeTouch) + '（>0）');
if (b0.length) {
  for (const p of b0) {
    console.log('     #' + p.num + ' ' + pad(p.typeName, 9) + '返回=' + p.ret +
      '  期望=' + fmtExpect(p.expect) + '  卷面=' + fmtLetter(p.got));
  }
}
console.log('   → 这正是真机日志「filled 1/1 但卷面一个没选」的形状：返回值与实际状态脱钩。');

// 2) 对照：同一份代码在 click 页面上正常
console.log('   对照 bind=click + 修前：卷面 ' + beforeClick.pass + '/' + beforeClick.total +
  '（失败的只有判断题）→ 这个 bug 只在「绑定方式 = touch」时才出现，');
console.log('   所以所有桌面 HTML 复现器（包括 tests/deliver/exam_fixture_server.py）都测不出来。');
console.log('');

// 3) ksnTap 修复
console.log('② ksnTap 是否修好了？——修好了 touch 绑定，但也引入/暴露了两处新问题');
console.log('   bind=touch：修前 ' + beforeTouch.pass + '/' + beforeTouch.total +
  ' → 现状（ksnTap）' + nowTouch.pass + '/' + nowTouch.total + '，未选中项从 ' +
  (beforeTouch.total - beforeTouch.pass) + ' 道降到 ' + (nowTouch.total - nowTouch.pass) + ' 道');
const healed = nowTouch.per.filter((p, i) => p.ok && !beforeTouch.per[i].ok);
console.log('   被 ksnTap 救回来的题：' + (healed.length
  ? healed.map(p => '#' + p.num + '(' + p.typeName + ')').join(' ') : '无'));
console.log('');

// 4) 隐患 A：ksnTap 自己把 click 派发两次
console.log('③ 隐患 A：ksnTap 对一次触摸派发了 **两次 click**');
console.log('   源码 L857 dispatchEvent(new MouseEvent("click")) + L859 el.click()');
console.log('   在 bind=click 的页面上，这等于一次点击 toggle 两次 → 多选被翻回去：');
console.log('     bind=click 修前 ' + beforeClick.pass + '/' + beforeClick.total +
  ' → 现状 ' + nowClick.pass + '/' + nowClick.total +
  '（新增失败：#' + nowClick.per.filter((p, i) => !p.ok && beforeClick.per[i].ok).map(p => p.num).join(',#') + '）');
console.log('   删掉末尾那次 el.click() 之后：bind=click ' + R('tap1', 'click').pass + '/' + R('tap1', 'click').total +
  '，bind=both-naive ' + tap1Naive.pass + '/' + tap1Naive.total);
console.log('   → 建议：ksnTap 里 MouseEvent("click") 与 el.click() 只保留一个。');
console.log('     另外 bind=both-naive 页面上 ksnTap 会 toggle 两次，这属于真机可能踩到的风险。');
console.log('');

// 5) 隐患 B：判断题
const judgeNow = nowTouch.per.filter(p => p.typeName === '判断题');
const judgeFixed = R('tap1judge', 'touch').per.filter(p => p.typeName === '判断题');
const judgeOnlyShortCircuit = R('judge', 'touch').per.filter(p => p.typeName === '判断题');
console.log('④ 隐患 B：判断题在**任何绑定下都不填** —— 与 touch/click 完全无关的独立 bug');
for (const p of judgeNow) {
  console.log('     #' + p.num + ' 判断题 期望=' + fmtExpect(p.expect) + ' 卷面=' + fmtLetter(p.got) + ' 返回=' + p.ret);
}
console.log('   原因：gtype==="judge" 时进判断题分支，用 /^(对|正确|√)/ 去匹配**选项全文**；');
console.log('         而真实选项全文是 "A对"（.No 的 A + .answerInfo 的 对），_normText 后 "a对" 两条正则都不中。');
console.log('         源码 L1095 的注释写着「落不下去就往下走选择题逻辑」，但那个分支是 } else {，');
console.log('         done=false 之后**并没有任何代码落下去** → 整题被丢弃，返回 0。');
console.log('   验证：把 if(gtype==="judge") 短路后判断题 ' +
  judgeOnlyShortCircuit.filter(p => p.ok).length + '/' + judgeOnlyShortCircuit.length + ' 通过' +
  '（+ 去重后 ' + judgeFixed.filter(p => p.ok).length + '/' + judgeFixed.length + '）');
console.log('   → 建议：判断题里 /^(对|正确|√)/ 改成「去掉字母前缀后再比」，或直接下放到选择题逻辑。');
console.log('');

// 6) TouchEvent 构造器缺失
console.log('⑤ 风险：WebView 没有 TouchEvent 构造器时，ksnTap 静默降级成裸 click');for (const r of rowsNoTouch.filter(r => r.tap === 'now')) {
  const base = rows.find(x => x.tap === 'now' && x.bind === r.bind);
  console.log('   bind=' + pad(r.bind, 12) + r.pass + '/' + r.total +
    '（正常时 ' + base.pass + '/' + base.total + '）');
}
console.log('   ksnTap 把 touch 那两行包在 try{}catch(_){} 里 → 构造器不存在时整段跳过，');
console.log('   而且**没有任何日志**，返回值和选中状态照旧不一致。真机上如果 touch 不生效，');
console.log('   日志无法区分「没走 touch」和「走了 touch 但页面不认」。');
console.log('');

// 6) TouchEvent
console.log('⑥ 已知风险（未修）：bind=both-naive 页面上 ksnTap 无解');
console.log('   页面同时听 touch 与 click、且自己不防重 → 一次完整触摸序列 toggle 两次。');
console.log('   两处都修后仍是 ' + fixedNaive2.pass + '/' + fixedNaive2.total +
  '（失败：#' + fixedNaive2.per.filter(p => !p.ok).map(p => p.num).join(',#') + '）');
console.log('   ksnTap 无法在不了解页面绑定方式的前提下同时满足 both / both-naive，');
console.log('   只能靠「点完读回选中态，不一致就再补一次」这类闭环来兜。');
console.log('');

// 7) 全绿条件
console.log('⑦ 两处都修之后（页面自己防重的三种绑定）：');
for (const bind of ['click', 'touch', 'both', 'both-naive']) {
  const r = R('tap1judge', bind);
  console.log('   bind=' + pad(bind, 12) + r.pass + '/' + r.total +
    (r.pass === r.total ? '  PASS' : '  FAIL ← 见 ⑥'));
}
console.log('');

// ============================================================ 断言
const wrong = [];
function need(cond, msg) { if (!cond) wrong.push(msg); }

// A. 复现：touch 绑定 + 裸 click → 必须大面积失败，且返回值仍 > 0
need(beforeTouch.pass < beforeTouch.total / 2,
  'A. bind=touch + 裸 .click() 应大面积失败，实际 ' + beforeTouch.pass + '/' + beforeTouch.total);
need(b0.length >= 4,
  'A. 应复刻「返回值>0 但卷面空」，实际 ' + b0.length + ' 例');
// B. 对照：click 绑定下裸 click 应基本可用（只有判断题失败）
need(beforeClick.pass === beforeClick.total - 2,
  'B. bind=click + 裸 .click() 应只有 2 道判断题失败，实际 ' + beforeClick.pass + '/' + beforeClick.total);
// C. ksnTap 修复 touch 绑定：多选/单选全部恢复
const nonJudge = (r) => r.per.filter(p => p.typeName !== '判断题');
need(nonJudge(nowTouch).every(p => p.ok), 'C. bind=touch + ksnTap 应让非判断题全部选中');
need(healed.length >= 3, 'C. ksnTap 至少应救回 3 道题，实际 ' + healed.length);
// D. 复现 ksnTap 的二次 click 缺陷（click 绑定下多选被翻回去）
need(nowClick.pass < beforeClick.pass,
  'D. ksnTap 的双重 click 应在 bind=click 上造成新的多选失败');
need(R('tap1', 'click').pass > nowClick.pass, 'D. 去掉多余 el.click() 后 bind=click 应恢复');
// E. 判断题独立失败
need(judgeNow.every(p => !p.ok), 'E. 判断题应在任何绑定下都失败');
need(judgeFixed.every(p => p.ok), 'E. 判断题下放到选择题逻辑后应通过');
// F. 两处都修 → 三种「页面自己防重」的绑定全绿
need(fixedTouch.pass === fixedTouch.total, 'F. 两处都修后 bind=touch 应全绿');
need(fixedClick.pass === fixedClick.total, 'F. 两处都修后 bind=click 应全绿');
need(fixedNaive.pass === fixedNaive.total, 'F. 两处都修后 bind=both(防重) 应全绿');
// G. both-naive 是 ksnTap 自身策略解决不了的（touch+click 双派发 = 双 toggle），
//    必须如实记录成已知风险，而不是断言它 PASS。
need(fixedNaive2.pass === fixedNaive2.total - 2,
  'G. bind=both-naive 两处都修后仍应有 2 道多选失败（touch+click 各 toggle 一次），实际 ' +
  fixedNaive2.pass + '/' + fixedNaive2.total);

console.log(B);
if (wrong.length) {
  console.log('断言失败 ' + wrong.length + ' 条：');
  wrong.forEach(w => console.log('  - ' + w));
  console.log(B);
  process.exit(1);
}
console.log('断言全部通过（7 组）：');
console.log('  ✔ 复现  touch 绑定下裸 .click() 打不动（返回>0、卷面空）');
console.log('  ✔ 对照  click 绑定下同一份代码正常 → 桌面复现器永远测不出这个 bug');
console.log('  ✔ 修复  ksnTap 让 touch 绑定页面的单选/多选全部选中');
console.log('  ✔ 新发现 ksnTap 一次触摸派发两次 click（click 绑定页面上多选被翻回去）');
console.log('  ✔ 新发现 判断题在两种绑定下都不填 —— 与 touch 无关的独立 bug');
console.log('  ✔ 新发现 没有 TouchEvent 构造器时 ksnTap 静默降级，且无任何日志');
console.log('  已知未解：bind=both-naive（页面自己也不防重）ksnTap 无解，只能靠读回闭环兜');
console.log(B + '\n');

function pad(s, n) {
  s = '' + s;
  let w = 0;
  for (const ch of s) w += ch.charCodeAt(0) > 255 ? 2 : 1;
  while (w < n) { s += ' '; w++; }
  return s;
}
function sumRet(r) { return r.per.reduce((a, p) => a + (p.ret || 0), 0); }
function sumSel(r) { return r.per.filter(p => p.ok).length + '/' + r.total; }
function diffNum(b, a) { return a.per.filter((p, i) => p.ok && !b.per[i].ok).length; }
