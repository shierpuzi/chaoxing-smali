/**
 * 考试页「选择题不自动作答」回归测试
 *
 * 对应 tests/deliver/ 里那份诊断报告的 5 条根因 + 6 处修复点。
 * 修之前这 6 组应该全 FAIL；修完应该全 PASS。
 *
 * 做法与 autofill_test.js 一致：**把 app.js 里的真函数抠出来跑**，
 * 不模拟逻辑，也不依赖浏览器。
 *
 * 用法: node tests/exam_fix_test.js
 */
'use strict';
const fs = require('fs');
const path = require('path');

const APP = path.join(__dirname, '..', 'KSNStudy', 'src', 'assets', 'app.js');
const appSrc = fs.readFileSync(APP, 'utf8');

// ---------------------------------------------------------------- 抠函数
function grabFunc(name) {
  let idx = appSrc.indexOf('function ' + name + '(');
  if (idx < 0) idx = appSrc.indexOf('var ' + name + ' = function');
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

function grabVar(name) {
  const i = appSrc.indexOf('var ' + name);
  if (i < 0) return '';
  const j = appSrc.indexOf(';', i);
  return appSrc.slice(i, j + 1);
}

// ---------------------------------------------------------------- DOM 桩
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
  this.style = {};
}
El.prototype.appendChild = function (c) { c.parentNode = this; this.children.push(c); return c; };
El.prototype.getAttribute = function (k) { return this.attrs[k] === undefined ? null : this.attrs[k]; };
El.prototype.setAttribute = function (k, v) { this.attrs[k] = v; };
El.prototype.click = function () { this._clicked++; };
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
Object.defineProperty(El.prototype, 'innerText', {
  get() {
    // 模拟浏览器：块级子节点各占一行
    const parts = [];
    if (this.text) parts.push(this.text);
    for (const c of this.children) {
      const t = c.innerText;
      if (t) parts.push(t);
    }
    return parts.join('\n');
  }
});
El.prototype.cloneNode = function () {
  const c = new El(this.tagName, Object.assign({}, this.attrs), this.text, this.className);
  // 必须走 appendChild 才能把 parentNode 接上；
  // 直接 push 会让 remove() 顺着错误的 parentNode 把整棵树删空（踩过）。
  for (const ch of this.children) c.appendChild(ch.cloneNode());
  return c;
};
El.prototype.remove = function () {
  if (!this.parentNode) return;
  const i = this.parentNode.children.indexOf(this);
  if (i >= 0) this.parentNode.children.splice(i, 1);
  this.parentNode = null;
};
El.prototype.contains = function (n) {
  let c = n;
  while (c) { if (c === this) return true; c = c.parentNode; }
  return false;
};

function matchSimple(n, sel) {
  sel = sel.trim();
  if (!sel) return false;
  const m = sel.match(/^([a-zA-Z*]*)/);
  const tag = (m && m[1]) || '';
  if (tag && tag !== '*' && (n.tagName || '').toLowerCase() !== tag.toLowerCase()) return false;
  const cls = (sel.match(/\.([\w-]+)/g) || []).map(x => x.slice(1));
  const own = ('' + (n.className || '')).split(/\s+/).filter(Boolean);
  for (const c of cls) if (!own.includes(c)) return false;
  const ids = (sel.match(/#([\w-]+)/g) || []).map(x => x.slice(1));
  for (const id of ids) if (n.attrs.id !== id) return false;

  // 属性选择器：[attr]、[attr=val]、[attr*=val]、[attr^=val]、[attr$=val]
  // 注意 *= / ^= / $= 必须先于裸 [attr] 处理，否则会漏匹配或全匹配。
  const attrRe = /\[\s*([\w-]+)\s*(\*=|\^=|\$=|=)?\s*("([^"]*)"|'([^']*)'|([^\]\s]*))?\s*\]/g;
  let am;
  while ((am = attrRe.exec(sel)) !== null) {
    const name = am[1], op = am[2] || '';
    const want = am[4] !== undefined ? am[4] : (am[5] !== undefined ? am[5] : (am[6] || ''));
    const has = n.attrs[name];
    if (has === undefined || has === null) return false;
    const got = '' + has;
    if (op === '=' && got !== want) return false;
    if (op === '*=' && got.indexOf(want) < 0) return false;
    if (op === '^=' && got.indexOf(want) !== 0) return false;
    if (op === '$=' && (want.length === 0 || got.slice(-want.length) !== want)) return false;
  }
  return true;
}

class Doc {
  constructor() {
    this.body = new El('body');
    this.documentElement = this.body;
    this.scrollingElement = this.body;
  }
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

// ---------------------------------------------------------------- 沙箱
const DEPS = ['qOptionEls', 'qOptionLetter', 'qOptionText', 'qtype', 'imgDataURLs', '_normText',
              'cleanStem', '_isChoiceType', 'validForChoice'].map(grabFunc).filter(Boolean).join('\n');

const autoStart = appSrc.indexOf('window.__ksnAutoFill=function(answers){');
if (autoStart < 0) { console.error('找不到 __ksnAutoFill'); process.exit(1); }
let b2 = appSrc.indexOf('{', autoStart), d2 = 0, e2 = -1;
for (let k = b2; k < appSrc.length; k++) {
  const c = appSrc[k];
  if (c === '{') d2++; else if (c === '}') { d2--; if (d2 === 0) { e2 = k + 1; break; } }
}
const autoBody = appSrc.slice(autoStart, e2).replace('window.__ksnAutoFill=', '');

const qbox = grabVar('QBOX_SEL');
// 题干清洗用的正则变量（名字变了要同步这里）
const metaRes = (appSrc.match(/var (STEM_[A-Z0-9]+)\s*=[^;]+;/g) || []).join('\n');

const sandbox =
  qbox + '\n' + metaRes + '\n' + DEPS + '\n' +
  'var setMsg=function(){};\n' +
  'var dumpToBackend=function(){};\n' +
  'var _scanDumped={};\n' +
  'var __fn=' + autoBody + ';\n' +
  'return {fill:__fn, qtype:(typeof qtype!=="undefined"?qtype:null), cleanStem:(typeof cleanStem!=="undefined"?cleanStem:null)};';

const makeSandbox = new Function('document', 'window', 'setNativeValue', 'setMsg', 'CFG', sandbox);

function build(doc) {
  const win = {};
  return makeSandbox(doc, win, (el, v) => { el._val = v; }, () => {}, {});
}

// ---------------------------------------------------------------- 造题
// 复刻真机考试页：题型文字/标记/分数都在**容器内**（题干污染源）
function mkExamQ(doc, opt) {
  opt = opt || {};
  const box = doc.createElement('div');
  box.className = opt.cls || 'singleQuesId question-item';

  const head = doc.createElement('div');
  head.className = 'header-row';
  const tl = doc.createElement('span');
  tl.className = 'type-label';
  tl.text = (opt.typeText || '单选题') + ' （共10题，100.0分）';
  head.appendChild(tl);
  const mark = doc.createElement('span');
  mark.className = 'mark-btn';
  mark.text = '标记';
  head.appendChild(mark);
  box.appendChild(head);

  const score = doc.createElement('div');
  score.className = 'score-row';
  score.text = opt.score || '（5.0分）';
  box.appendChild(score);

  const stem = doc.createElement('div');
  stem.className = 'stem';
  const qn = doc.createElement('span');
  qn.className = 'qnum';
  qn.text = (opt.num || 1) + '.';
  stem.appendChild(qn);
  const st = doc.createElement('span');
  st.className = 'stem-text';
  st.text = opt.stem || '题目正文';
  stem.appendChild(st);
  box.appendChild(stem);

  const ans = doc.createElement('div');
  ans.className = 'Answer';
  box.appendChild(ans);
  const spans = (opt.letters || ['A', 'B', 'C', 'D']).map((L, i) => {
    const sp = doc.createElement('span');
    sp.className = 'choose check';
    if (opt.orichoice !== false) sp.setAttribute('orichoice', L);
    sp.text = L + ' ' + ((opt.texts && opt.texts[i]) || ('选项内容' + L));
    ans.appendChild(sp);
    return sp;
  });

  doc.body.appendChild(box);
  return { box, spans };
}

function mkBlanks(doc, n) {
  const box = doc.createElement('div');
  box.className = 'singleQuesId question-item';
  const stem = doc.createElement('div');
  stem.className = 'stem';
  stem.text = '填空题正文';
  box.appendChild(stem);
  const inputs = [];
  for (let i = 0; i < n; i++) {
    const inp = doc.createElement('input');
    inp.attrs.type = 'text';
    inp.className = 'answer-input';
    box.appendChild(inp);
    inputs.push(inp);
  }
  doc.body.appendChild(box);
  return { box, inputs };
}

function clicked(q) {
  return q.spans.map((s, i) => s._clicked > 0 ? String.fromCharCode(65 + i) : '').join('');
}

// ---------------------------------------------------------------- 断言
let pass = 0, fail = 0;
const failures = [];
function check(name, cond, detail) {
  if (cond) { pass++; console.log('  PASS  ' + name + (detail ? '  ' + detail : '')); }
  else { fail++; failures.push(name + (detail ? '  ' + detail : '')); console.log('  FAIL  ' + name + (detail ? '  ' + detail : '')); }
}

// ================================================================ 开始
console.log('\n=== 1) 题干清洗：剥掉 标记 / 题型表头 / 分数 ===');
{
  const doc = new Doc();
  const q = mkExamQ(doc, { stem: '在运行所有ROS程序前要运行哪个指令？', num: 3 });
  const sb = build(doc);
  const cleaned = sb.cleanStem ? sb.cleanStem(q.box) : null;
  check('cleanStem 已实现', typeof cleaned === 'string', 'typeof=' + typeof cleaned);
  if (typeof cleaned === 'string') {
    check('不含「标记」', cleaned.indexOf('标记') < 0, JSON.stringify(cleaned.slice(0, 60)));
    check('不含「共10题」', !/共\s*10\s*题/.test(cleaned), JSON.stringify(cleaned.slice(0, 60)));
    check('不含「（5.0分）」', !/[（(]\s*5\.0\s*分/.test(cleaned), JSON.stringify(cleaned.slice(0, 60)));
    check('保留了题目正文', cleaned.indexOf('在运行所有ROS程序前要运行哪个指令') >= 0, JSON.stringify(cleaned.slice(0, 80)));
  }
}

console.log('\n=== 2) 题干清洗不能误杀正常题干 ===');
{
  const cases = [
    '在()条件下黄曲霉容易生长。',
    '公共危机具有()的特点。',
    '简述（5.0分）的含义',
  ];
  const doc = new Doc();
  const sb = build(doc);
  for (const c of cases) {
    const q = mkExamQ(doc, { stem: c, num: 1 });
    const got = sb.cleanStem ? sb.cleanStem(q.box) : '';
    check('保留正常题干: ' + c, got.indexOf(c) >= 0, JSON.stringify(got));
  }
}

console.log('\n=== 3) 题型判定：容器 class 无中文时靠文本推断 ===');
{
  const doc = new Doc();
  const sb = build(doc);
  const qSingle = mkExamQ(doc, { typeText: '单选题', cls: 'singleQuesId' });
  const qMulti = mkExamQ(doc, { typeText: '多选题', cls: 'singleQuesId' });
  const qJudge = mkExamQ(doc, { typeText: '判断题', cls: 'singleQuesId' });
  const t1 = sb.qtype ? sb.qtype('singleQuesId', qSingle.box) : 'unknown';
  const t2 = sb.qtype ? sb.qtype('singleQuesId', qMulti.box) : 'unknown';
  const t3 = sb.qtype ? sb.qtype('singleQuesId', qJudge.box) : 'unknown';
  check('单选题 → single', t1 === 'single', 'got=' + t1);
  check('多选题 → multi', t2 === 'multi', 'got=' + t2);
  check('判断题 → judge', t3 === 'judge', 'got=' + t3);

  // 拿不到题型但有 >=2 选项 → 必须兜底成选择题，不能 unknown
  const bare = doc.createElement('div');
  bare.className = 'singleQuesId';
  const ab = doc.createElement('div');
  bare.appendChild(ab);
  ['A', 'B', 'C', 'D'].forEach(L => {
    const sp = doc.createElement('span');
    sp.className = 'choose';
    sp.text = L + ' x';
    ab.appendChild(sp);
  });
  doc.body.appendChild(bare);
  const t4 = sb.qtype ? sb.qtype('', bare) : 'unknown';
  check('无题型文字但有4选项 → 兜底 single', t4 === 'single', 'got=' + t4);

  // 无选项、无题型文字、但有输入框 → essay
  const bare2 = doc.createElement('div');
  bare2.className = 'singleQuesId';
  const inp2 = doc.createElement('input');
  inp2.attrs.type = 'text';
  bare2.appendChild(inp2);
  doc.body.appendChild(bare2);
  const t5 = sb.qtype ? sb.qtype('', bare2) : 'unknown';
  check('无选项有输入框 → essay', t5 === 'essay', 'got=' + t5);
}

console.log('\n=== 4) <title> 这类垃圾答案：一个字母都不能产生 ===');
{
  const doc = new Doc();
  const q = mkExamQ(doc, { stem: '在运行所有ROS程序前要运行哪个指令？',
    texts: ['rosrun', 'rosmsg', 'roscore', 'rosservice'] });
  const sb = build(doc);
  const n = sb.fill([{ qid: 'q0', value: '<title>' }]);
  const got = clicked(q);
  check('不点任何选项', got === '', 'clicked=' + JSON.stringify(got));
  check('返回 0（不翻页）', n === 0, 'ret=' + n);

  // 关键：<title> 里含字母 E，收紧前会被当成选项字母 E
  const doc2 = new Doc();
  const q2 = mkExamQ(doc2, { letters: ['A', 'B', 'C', 'D', 'E'] });
  const sb2 = build(doc2);
  sb2.fill([{ qid: 'q0', value: '<title>' }]);
  const got2 = clicked(q2);
  check('<title> 不会误点 E 选项', got2 === '', 'clicked=' + JSON.stringify(got2));
}

console.log('\n=== 5) 合法答案仍然正常点中（不能被收紧误伤）===');
{
  const doc = new Doc();
  const q = mkExamQ(doc);
  build(doc).fill([{ qid: 'q0', value: 'B' }]);
  check('纯字母 B 正常点中', clicked(q) === 'B', 'got=' + JSON.stringify(clicked(q)));

  const doc2 = new Doc();
  const q2 = mkExamQ(doc2);
  build(doc2).fill([{ qid: 'q0', value: 'AC' }]);
  check('多选 AC 正常点中', clicked(q2) === 'AC', 'got=' + JSON.stringify(clicked(q2)));

  // 中文原文
  const doc3 = new Doc();
  const q3 = mkExamQ(doc3, { texts: ['苹果', '香蕉', '石头', '铁块'] });
  build(doc3).fill([{ qid: 'q0', value: '香蕉' }]);
  check('中文原文「香蕉」→ B', clicked(q3) === 'B', 'got=' + JSON.stringify(clicked(q3)));

  // 小写字母
  const doc4 = new Doc();
  const q4 = mkExamQ(doc4);
  build(doc4).fill([{ qid: 'q0', value: 'c' }]);
  check('小写 c 正常点中 C', clicked(q4) === 'C', 'got=' + JSON.stringify(clicked(q4)));
}

console.log('\n=== 6) 多空填空：每个空各就各位 ===');
{
  const doc = new Doc();
  const bl = mkBlanks(doc, 3);
  build(doc).fill([
    { qid: 'q0', value: 'srv' },
    { qid: 'q1', value: 'ros::spin()' },
    { qid: 'q2', value: 'advertise' }
  ]);
  const got = bl.inputs.map(i => i._val || '');
  check('第1空 = srv', got[0] === 'srv', JSON.stringify(got));
  check('第2空 = ros::spin()', got[1] === 'ros::spin()', JSON.stringify(got));
  check('第3空 = advertise', got[2] === 'advertise', JSON.stringify(got));
  check('不再把三空拼成一串', got[0].indexOf('ros::spin') < 0, JSON.stringify(got[0]));
}

console.log('\n=== 7) 空数与答案数不符 → 拒绝乱填 ===');
{
  const doc = new Doc();
  const bl = mkBlanks(doc, 5);
  const n = build(doc).fill([
    { qid: 'q0', value: 'a' },
    { qid: 'q1', value: 'b' }
  ]);
  const filled = bl.inputs.filter(i => i._val).length;
  check('5 空 vs 2 答案 → 不填（不糊一串）', filled === 0, 'filled=' + filled);
  check('返回 0', n === 0, 'ret=' + n);
}

console.log('\n=== 8) 题数与答案数不符时不能按序错位 ===');
{
  const doc = new Doc();
  // 3 题同屏，但只给 2 个答案且题干都对不上
  const q1 = mkExamQ(doc, { stem: '甲题', num: 1 });
  const q2 = mkExamQ(doc, { stem: '乙题', num: 2 });
  const q3 = mkExamQ(doc, { stem: '丙题', num: 3 });
  build(doc).fill([
    { qid: 'q0', value: 'B', stem: '完全无关的题干之一' },
    { qid: 'q1', value: 'C', stem: '完全无关的题干之二' }
  ]);
  const got = [clicked(q1), clicked(q2), clicked(q3)].join('|');
  check('题干对不上 → 一题都不点（不错位）', got === '||', 'got=' + got);
}

console.log('\n' + '='.repeat(58));
console.log('通过 ' + pass + ' / ' + (pass + fail));
if (failures.length) {
  console.log('\n失败项：');
  failures.forEach(f => console.log('  - ' + f));
}
process.exit(fail ? 1 : 0);
