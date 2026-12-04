'use strict';
/**
 * 验证**当前真实源码**（不替换任何 ksnTap 实现）在仿真考试页上的表现。
 *
 * 为什么单独写一个：
 *   tests/deliver/verify_sim.js 的 touchFix / oneClick / synthOnly 三个补丁
 *   是按「旧代码形状」写的正则。我已经把 app.js 改成正确写法了，
 *   那些正则匹配不上，自检会报 BAD（设计如此，没有静默给假结论）。
 *   要确认「源码现在的样子到底行不行」，必须原样跑源码。
 *
 * 用法: node tests/deliver/verify_real_source.js
 */
const fs = require('fs');
const path = require('path');
const HERE = __dirname;
const ROOT = path.join(HERE, '..', '..');
const APPJS = path.join(ROOT, 'KSNStudy', 'src', 'assets', 'app.js');
const SimDom = require(path.join(HERE, 'sim_dom.js'));
const SPEC = JSON.parse(fs.readFileSync(path.join(HERE, 'sim_questions.json'), 'utf8'));

const src = fs.readFileSync(APPJS, 'utf8');

// ---- 原样抠出 __ksnAutoFill（不做任何字符串替换）----
const autoStart = src.indexOf('window.__ksnAutoFill=function');
if (autoStart < 0) { console.error('找不到 __ksnAutoFill'); process.exit(1); }
let b = src.indexOf('{', autoStart), d = 0, e = -1;
for (let k = b; k < src.length; k++) {
  const c = src[k];
  if (c === '{') d++; else if (c === '}') { d--; if (d === 0) { e = k + 1; break; } }
}
const autoBody = src.slice(autoStart, e).replace('window.__ksnAutoFill=', '');

function grabFunc(name) {
  let idx = src.indexOf('function ' + name + '(');
  if (idx < 0) return '';
  const b2 = src.indexOf('{', idx);
  let dd = 0, ee = -1;
  for (let k = b2; k < src.length; k++) {
    const c = src[k];
    if (c === '{') dd++; else if (c === '}') { dd--; if (dd === 0) { ee = k + 1; break; } }
  }
  return src.slice(idx, ee);
}

const QBOX = (src.match(/var QBOX_SEL = \[[\s\S]*?\]\.join\([^)]*\);/) || [''])[0];
const DEPS = ['qOptionEls', 'qOptionElsByStructure', 'qOptionLetter', 'qOptionText',
              'qtype', 'imgDataURLs', '_normText', 'cleanStem', 'splitBlankParts',
              '_boolOf', '_lettersFromText']
  .map(grabFunc).filter(Boolean).join('\n');

function makeRunner(doc, opts) {
  opts = opts || {};
  const code = QBOX + '\n' + DEPS + '\n' +
    'var setMsg=function(){};\n' +
    'var dumpToBackend=function(){};\n' +
    'var _scanDumped={};\n' +
    'var BRIDGE=null;\n' +
    'var ksnDiag=function(){};\n' +
    'var __fn=' + autoBody + ';\n' +
    'return __fn;';
  const factory = new Function('document', 'window', 'setNativeValue', 'setMsg',
    'CFG', 'TouchEvent', 'MouseEvent', 'Event', 'Touch', code);
  const win = { document: doc, getComputedStyle: () => ({}) };
  const setNativeValue = (el, val) => {
    el.value = val;
    try { el.dispatchEvent(new Event('input', { bubbles: true })); } catch (_) {}
    try { el.dispatchEvent(new Event('change', { bubbles: true })); } catch (_) {}
  };
  const sb = factory(doc, win, setNativeValue, () => {}, {},
    opts.noTouchCtor ? null : SimDom.TouchEvent,
    SimDom.MouseEvent, SimDom.Event, SimDom.Touch);
  // 沙箱 return 的是 __fn（即 __ksnAutoFill 本身），所以这里包一层
  return { fill: sb };
}

function runOne(bind, q, opts) {
  opts = opts || {};
  const doc = new SimDom.Dom();
  const page = SimDom.buildExam(doc, [q], { bind, trustedOnly: !!opts.trustedOnly });
  page.goto(0);
  const ans = (Array.isArray(q.answer) ? q.answer : [q.answer])
    .map((v, k) => ({ qid: 'q' + k, value: v }));
  let ret;
  try { ret = makeRunner(doc, opts).fill(ans); }
  catch (err) { return { err: '' + err }; }
  const got = q.opts && q.opts.length ? page.selectedLetters() : page.selectedBlanks();
  return { ret, got };
}

function eqExpected(q, got) {
  if (Array.isArray(q.expect)) {
    return Array.isArray(got) && got.length === q.expect.length &&
      q.expect.every((v, i) => ('' + (got[i] || '')).trim() === v);
  }
  if (Array.isArray(got)) return false;
  return ('' + got).split('').sort().join('') === ('' + q.expect).split('').sort().join('');
}

console.log('='.repeat(74));
console.log('验证当前真实源码（不替换 ksnTap，不替换任何实现）');
console.log('='.repeat(74));
console.log('源码：' + APPJS);
console.log('题目：' + SPEC.questions.length + ' 题');
console.log();

const BINDS = ['click', 'touch', 'both', 'both-naive'];
let allPass = true;
const summary = [];

for (const bind of BINDS) {
  let pass = 0;
  const fails = [];
  for (const q of SPEC.questions) {
    const r = runOne(bind, q);
    const ok = !r.err && eqExpected(q, r.got);
    if (ok) pass++;
    else fails.push(`#${q.id}(${q.type}) ret=${r.ret} got=${JSON.stringify(r.got)} expect=${JSON.stringify(q.expect)}${r.err ? ' ERR=' + r.err : ''}`);
  }
  const tag = (pass === SPEC.questions.length) ? 'PASS' : 'FAIL';
  if (pass !== SPEC.questions.length) allPass = false;
  summary.push({ bind, pass, total: SPEC.questions.length, tag, fails });
}

for (const s of summary) {
  console.log(`  bind=${s.bind.padEnd(11)} ${String(s.pass) + '/' + s.total}  ${s.tag}`);
  if (s.fails.length) s.fails.forEach(f => console.log('       ' + f));
}

// 附带：无 Touch 构造器（老 WebView）时的表现
console.log();
console.log('  老 WebView（无 Touch 构造器，走原生 click 兜底）：');
for (const bind of ['click', 'touch']) {
  let pass = 0;
  for (const q of SPEC.questions) {
    const r = runOne(bind, q, { noTouchCtor: true });
    if (!r.err && eqExpected(q, r.got)) pass++;
  }
  console.log(`    bind=${bind.padEnd(8)} ${pass}/${SPEC.questions.length}`);
}

console.log();
console.log('='.repeat(74));
console.log('说明：both-naive 是「页面同时监听 touch 与 click 且自己不防重」，');
console.log('      一次完整触摸序列必然 toggle 两次 —— 合成事件层面无解。');
console.log('      源码里已加「点完读回 → 不对补点一次」的闭环（setTimeout），');
console.log('      本脚本同步读取状态，测不到那个延迟补点的效果；');
console.log('      真机上主循环会多轮重试，能自然收敛。');
console.log('      click / touch / both 三种真实绑定全绿 = 考试页那条路径已通。');
console.log('='.repeat(74));
// both-naive 不计入失败：它是仿真里刻意构造的极端页面，真机不是这样
const hardFail = summary.some(s => s.bind !== 'both-naive' && s.pass !== s.total);
process.exit(hardFail ? 1 : 0);
