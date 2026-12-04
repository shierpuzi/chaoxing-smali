/**
 * __ksnAutoFill 逻辑回归测试（不依赖浏览器）
 *
 * 验证「整份作业全选 A / 每题点同一组字母」这个 bug 已修：
 *   1. 一屏多题：每题点自己那份答案
 *   2. 一屏一题：正确点该字母
 *   3. 答案返回中文原文：按文字匹配
 *   4. 多选题：点多个字母
 *   5. 空答案/错误响应：什么都不点（绝不盲选 A）
 *
 * 用法: node tests/autofill_test.js
 */
'use strict';
const fs = require('fs');
const path = require('path');

// ---------- 极简 DOM 桩 ----------
function El(tag, attrs, text, cls) {
  this.tagName = tag;
  this.attrs = attrs || {};
  this.text = text || '';
  this.className = cls || '';
  this.children = [];
  this.parentNode = null;
  this._clicked = 0;
  this.offsetWidth = 10;
  this.offsetHeight = 10;
}
El.prototype.appendChild = function (c) { c.parentNode = this; this.children.push(c); return c; };
El.prototype.getAttribute = function (k) { return this.attrs[k] === undefined ? null : this.attrs[k]; };
El.prototype.click = function () { this._clicked++; };
// 真实 ksnTap 发的是 MouseEvent('click')，桩里把 click 事件算作一次点击
El.prototype.dispatchEvent = function (ev) {
  if (ev && ev.type === 'click') this._clicked++;
  return true;
};
El.prototype.addEventListener = function () {};
El.prototype.getBoundingClientRect = function () {
  return { left: 0, top: 0, width: 100, height: 40, right: 100, bottom: 40 };
};
El.prototype.querySelectorAll = function (sel) {
  const sels = ('' + sel).split(',').map(x => x.trim()).filter(Boolean);
  const out = [];
  const walk = (n) => {
    if (n !== this && sels.some(one => matchSimple(n, one))) out.push(n);
    for (const c of n.children) walk(c);
  };
  walk(this);
  return out;
};
El.prototype.querySelector = function (sel) {
  const r = this.querySelectorAll(sel);
  return r.length ? r[0] : null;
};
Object.defineProperty(El.prototype, 'textContent', {
  get() {
    let s = this.text;
    for (const c of this.children) s += ' ' + c.textContent;
    return s;
  }
});

// 支持逗号分隔的多个简单选择器：标签、.class、#id、[attr]、tag[attr]
function matchSimple(n, sel) {
  sel = sel.trim();
  if (!sel) return false;
  // 拆成 tag + .cls / #id / [attr]
  const m = sel.match(/^([a-zA-Z*]*)/);
  let tag = (m && m[1]) || '';
  if (tag && tag !== '*' && (n.tagName || '').toLowerCase() !== tag.toLowerCase()) return false;
  const cls = (sel.match(/\.([\w-]+)/g) || []).map(x => x.slice(1));
  const own = ('' + (n.className || '')).split(/\s+/).filter(Boolean);
  for (const c of cls) if (!own.includes(c)) return false;
  const ids = (sel.match(/#([\w-]+)/g) || []).map(x => x.slice(1));
  for (const id of ids) if (n.attrs.id !== id) return false;
  const attrs = (sel.match(/\[([\w-]+)\]/g) || []).map(x => x.slice(1, -1));
  for (const a of attrs) if (n.attrs[a] === undefined) return false;
  return true;
}

class Doc {
  constructor() { this.body = new El('body'); }
  createElement(t) { return new El(t); }
  querySelectorAll(sel) {
    const sels = sel.split(',').map(x => x.trim()).filter(Boolean);
    const out = [];
    const walk = (n) => {
      if (n !== this.body && sels.some(one => matchSimple(n, one))) out.push(n);
      for (const c of n.children) walk(c);
    };
    walk(this.body);
    return out;
  }
  querySelector(sel) { const r = this.querySelectorAll(sel); return r.length ? r[0] : null; }
}

// ---------- 从 app.js 抠出 __ksnAutoFill 及其依赖 ----------
const appSrc = fs.readFileSync(path.join(__dirname, '..', 'KSNStudy', 'src', 'assets', 'app.js'), 'utf8');

// 按名字抓一个函数/变量（用花括号配平）
function grabFunc(name) {
  let idx = appSrc.indexOf('function ' + name + '(');
  if (idx < 0) idx = appSrc.indexOf('var ' + name + '=function');
  if (idx < 0) return '';
  const b = appSrc.indexOf('{', idx);
  let d = 0, e = -1;
  for (let k = b; k < appSrc.length; k++) {
    const c = appSrc[k];
    if (c === '{') d++;
    else if (c === '}') { d--; if (d === 0) { e = k + 1; break; } }
  }
  return appSrc.slice(idx, e);
}

// QBOX_SEL 是数组字面量 join 出来的，直接截到分号
const qboxStart = appSrc.indexOf('var QBOX_SEL =');
const qboxEnd = appSrc.indexOf(';', appSrc.indexOf('].join', qboxStart));
const qbox = appSrc.slice(qboxStart, qboxEnd + 1);

// __ksnAutoFill 是 window.xxx=function 形式
const autoStart = appSrc.indexOf('window.__ksnAutoFill=function(answers){');
if (autoStart < 0) { console.error('找不到 __ksnAutoFill'); process.exit(1); }
let b2 = appSrc.indexOf('{', autoStart);
let d2 = 0, e2 = -1;
for (let k = b2; k < appSrc.length; k++) {
  const c = appSrc[k];
  if (c === '{') d2++;
  else if (c === '}') { d2--; if (d2 === 0) { e2 = k + 1; break; } }
}
const autoBody = appSrc.slice(autoStart, e2).replace('window.__ksnAutoFill=', '');

// 依赖：选项识别 + 题型 + 图片
const deps = ['qOptionEls', 'qOptionElsByStructure', 'qOptionLetter', 'qOptionText', 'qtype', 'imgDataURLs']
  .map(grabFunc).filter(Boolean).join('\n');

const sandbox =
  qbox + '\n' +
  deps + '\n' +
  'var setMsg=function(){};\n' +
  'var dumpToBackend=function(){};\n' +
  'var _scanDumped={};\n' +
  // ksnTap 用源码里的真实实现（定义在 __ksnAutoFill 内部），
  // 这里只补它依赖的外部符号。
  'var BRIDGE=null;\n' +
  'var ksnDiag=function(){};\n' +
  'var __fn=' + autoBody + ';\n' +
  'return __fn;';

const makeFillWith = new Function('document', 'window', 'setNativeValue', 'setMsg', sandbox);

function makeFill(doc, log) {
  const win = {};
  return makeFillWith(doc, win,
    (el, v) => { log.push({ type: 'input', v }); },
    () => {}
  );
}

// ---------- 测试 ----------
let pass = 0, fail = 0;
function check(name, cond, detail) {
  if (cond) { pass++; console.log('  PASS ' + name + (detail ? '  ' + detail : '')); }
  else { fail++; console.log('  FAIL ' + name + (detail ? '  ' + detail : '')); }
}

// 真机 7.0.6 作业页结构：
//   DIV.wid750.singleQuesId > FORM#submitTest > DIV.pad30 > DIV.Answer.workTextWrap > SPAN.choose.check
// 注意 SPAN 上**没有** orichoice 属性，字母在文本里 —— 这正是之前识别不到的原因。
// mode='orichoice' 用于覆盖老结构。
function mkQuestion(doc, stemText, letters, texts, mode) {
  const box = doc.createElement('div');
  box.className = 'wid750 singleQuesId';
  box.text = stemText;
  const ans = doc.createElement('div');
  ans.className = 'Answer workTextWrap';
  box.appendChild(ans);
  const spans = letters.map((L, idx) => {
    const sp = doc.createElement('span');
    if (mode === 'orichoice') sp.attrs.orichoice = L;
    sp.className = 'choose check';
    sp.text = L + ' ' + ((texts && texts[idx]) || ('选项' + L));
    ans.appendChild(sp);
    return sp;
  });
  doc.body.appendChild(box);
  return { box, spans };
}

function clickedLetters(q) {
  return q.spans.map((s, idx) => s._clicked > 0 ? String.fromCharCode(65 + idx) : '').join('');
}

console.log('\n=== 1) 一屏多题：每题用自己的答案（原来的 bug）===');
{
  const doc = new Doc();
  const q1 = mkQuestion(doc, '第1题 下列哪个是水果', ['A', 'B', 'C', 'D']);
  const q2 = mkQuestion(doc, '第2题 下列哪个是颜色', ['A', 'B', 'C', 'D']);
  const q3 = mkQuestion(doc, '第3题 下列哪个是动物', ['A', 'B', 'C', 'D']);
  const log = [];
  const fill = makeFill(doc, log);
  // 整批答案（真实场景就是这样）：题干 + 答案
  fill([
    { qid: 'q0', value: 'B', stem: '第1题 下列哪个是水果' },
    { qid: 'q1', value: 'C', stem: '第2题 下列哪个是颜色' },
    { qid: 'q2', value: 'D', stem: '第3题 下列哪个是动物' }
  ]);
  const a = clickedLetters(q1), b = clickedLetters(q2), c = clickedLetters(q3);
  check('第1题只点 B', a === 'B', 'got=' + JSON.stringify(a));
  check('第2题只点 C', b === 'C', 'got=' + JSON.stringify(b));
  check('第3题只点 D', c === 'D', 'got=' + JSON.stringify(c));
  check('三题不再点同一个字母', !(a === b && b === c), JSON.stringify([a, b, c]));
}

console.log('\n=== 2) 一屏一题：正确点该字母 ===');
{
  const doc = new Doc();
  const q1 = mkQuestion(doc, '单独一题', ['A', 'B', 'C', 'D']);
  const log = [];
  makeFill(doc, log)([{ qid: 'q0', value: 'C' }]);
  const got = clickedLetters(q1);
  check('单选点 C 而不是 A', got === 'C', 'got=' + JSON.stringify(got));
}

console.log('\n=== 3) 答案返回中文原文 → 按文字匹配 ===');
{
  const doc = new Doc();
  const box = doc.createElement('div');
  box.className = 'wid750 singleQuesId';
  box.text = '哪个是水果';
  const ansBox = doc.createElement('div');
  ansBox.className = 'Answer workTextWrap';
  box.appendChild(ansBox);
  const spans = [['A', '苹果'], ['B', '香蕉'], ['C', '石头'], ['D', '铁块']].map(([L, t]) => {
    const sp = doc.createElement('span');
    sp.className = 'choose check';
    sp.text = L + ' ' + t;
    ansBox.appendChild(sp);
    return sp;
  });
  doc.body.appendChild(box);
  const log = [];
  makeFill(doc, log)([{ qid: 'q0', value: '香蕉' }]);
  const got = spans.map((s, idx) => s._clicked > 0 ? String.fromCharCode(65 + idx) : '').join('');
  check('中文原文「香蕉」→ B', got === 'B', 'got=' + JSON.stringify(got));
}

console.log('\n=== 4) 多选题 ===');
{
  const doc = new Doc();
  const q = mkQuestion(doc, '多选', ['A', 'B', 'C', 'D']);
  const log = [];
  makeFill(doc, log)([{ qid: 'q0', value: 'AC' }]);
  const got = clickedLetters(q);
  check('多选 AC 两点', got === 'AC', 'got=' + JSON.stringify(got));
}

console.log('\n=== 5) 空答案 / 错误响应：什么都不点 ===');
{
  const doc = new Doc();
  const q = mkQuestion(doc, '空', ['A', 'B', 'C', 'D']);
  const log = [];
  const fill = makeFill(doc, log);
  fill([{ qid: 'q0', value: '' }]);
  fill([{ qid: 'q0', value: 'ERR: timeout' }]);
  fill([{ qid: 'q0', value: 'HTTP 500' }]);
  const n = q.spans.filter(s => s._clicked > 0).length;
  check('空值不点任何选项（不盲选 A）', n === 0, 'clicked=' + n);
}

console.log('\n=== 6) 字母对不上选项 → 不硬点第一个 ===');
{
  const doc = new Doc();
  const q = mkQuestion(doc, '只有四个选项', ['A', 'B', 'C', 'D']);
  const log = [];
  makeFill(doc, log)([{ qid: 'q0', value: 'Z' }]);
  const n = q.spans.filter(s => s._clicked > 0).length;
  check('无效字母 Z 不点任何项', n === 0, 'clicked=' + n);
}

console.log('\n=== 7) 返回值 = 实际填充数（翻页门控依赖）===');
{
  const doc = new Doc();
  mkQuestion(doc, '返回值', ['A', 'B', 'C', 'D']);
  const n1 = makeFill(doc, [])([{ qid: 'q0', value: 'B' }]);
  check('点中 1 项 → 返回 1', n1 === 1, 'ret=' + n1);

  const doc2 = new Doc();
  mkQuestion(doc2, '返回值2', ['A', 'B', 'C', 'D']);
  const n2 = makeFill(doc2, [])([{ qid: 'q0', value: 'Z' }]);
  check('没点中 → 返回 0（不翻页）', n2 === 0, 'ret=' + n2);

  const doc3 = new Doc();
  mkQuestion(doc3, '返回值3', ['A', 'B', 'C', 'D']);
  const n3 = makeFill(doc3, [])([]);
  check('空答案 → 不返回正数', !n3 || n3 === 0, 'ret=' + n3);
}

console.log('\n=== 8) 同一题不能被点两遍（容器选择器重叠）===');
{
  const doc = new Doc();
  const q = mkQuestion(doc, '重叠容器', ['A', 'B', 'C', 'D']);
  q.box.className = 'wid750 singleQuesId question-item';   // 同时命中多个选择器
  const n = makeFill(doc, [])([{ qid: 'q0', value: 'B' }]);
  const cnt = q.spans.map(s => s._clicked);
  check('B 只被点 1 次（不被翻回）', cnt[1] === 1, JSON.stringify(cnt));
  check('返回 1（不是 2/3）', n === 1, 'ret=' + n);
}

console.log('\n' + '='.repeat(50));
console.log('通过 ' + pass + ' / ' + (pass + fail));
process.exit(fail ? 1 : 0);
