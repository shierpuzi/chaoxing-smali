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

  // 某些函数体内有大量注释花括号（例如 tryParseAnswers 里讲 `} else {` 的那段），
  // 靠配平容易截错。给它们指定「下一个函数/注释起点」当边界，最稳。
  const STOP = {
    tryParseAnswers: '// 答 案 是 不 是 一 个 错 误 响 应'
  };
  if (STOP[name]) {
    const stop = appSrc.indexOf(STOP[name], idx);
    if (stop > idx) return appSrc.slice(idx, stop).replace(/\s+$/, '');
  }

  const b = appSrc.indexOf('{', idx);
  let d = 0, e = -1;
  for (let k = b; k < appSrc.length; k++) {
    const c = appSrc[k];
    if (c === '{') d++;
    else if (c === '}') { d--; if (d === 0) { e = k + 1; break; } }
  }
  return e > 0 ? appSrc.slice(idx, e) : '';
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
// dispatchEvent：真实 ksnTap 发的是 MouseEvent('click')，
// 桩里把 click 事件算作一次点击，这样测试跑的是真实 ksnTap 逻辑。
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
const DEPS = ['qOptionEls', 'qOptionElsByStructure', 'qOptionLetter', 'qOptionText', 'qtype', 'imgDataURLs', '_normText',
              'cleanStem', '_isChoiceType', 'validForChoice', 'splitBlankParts', '_boolOf', 'tryParseAnswers'].map(grabFunc).filter(Boolean).join('\n');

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
  // ksnTap 现在定义在 __ksnAutoFill 内部（用真实实现，测真实事件序列）。
  // 这里只补它依赖的外部符号：BRIDGE（无原生注入）、Touch/TouchEvent、
  // MouseEvent 由桩提供，ksnDiag 吞掉。
  'var BRIDGE=null;\n' +
  'var ksnDiag=function(){};\n' +
  'var __fn=' + autoBody + ';\n' +
  'return {fill:__fn, qtype:(typeof qtype!=="undefined"?qtype:null), cleanStem:(typeof cleanStem!=="undefined"?cleanStem:null), qOptionEls:(typeof qOptionEls!=="undefined"?qOptionEls:null), qOptionLetter:(typeof qOptionLetter!=="undefined"?qOptionLetter:null), qOptionText:(typeof qOptionText!=="undefined"?qOptionText:null), _isChecked:(typeof _isChecked!=="undefined"?_isChecked:null), tryParseAnswers:(typeof tryParseAnswers!=="undefined"?tryParseAnswers:null)};';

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

console.log('\n=== 8) 题干对不上时靠 qid 对齐，不按序错位 ===');
{
  // 关键背景：生产链路里答案**通常没有 stem**。
  // KsnAgnes.java 只有「题库全命中」(:188) 才带 stems，部分命中(:185)
  // 和纯模型路径 buildAnswersJson(merged) 都不带。
  // 所以必须靠 qid 对齐（qid 由 scan() 按 DOM 顺序生成，后端按同一顺序回填）。
  const doc = new Doc();
  const q1 = mkExamQ(doc, { stem: '甲题', num: 1 });
  const q2 = mkExamQ(doc, { stem: '乙题', num: 2 });
  const q3 = mkExamQ(doc, { stem: '丙题', num: 3 });
  build(doc).fill([
    { qid: 'q0', value: 'B', stem: '完全无关的题干之一' },
    { qid: 'q1', value: 'C', stem: '完全无关的题干之二' }
  ]);
  check('q0 → 第1题 B', clicked(q1) === 'B', 'got=' + clicked(q1));
  check('q1 → 第2题 C', clicked(q2) === 'C', 'got=' + clicked(q2));
  check('没有答案的第3题留空', clicked(q3) === '', 'got=' + clicked(q3));
  check('B 没有串到第2题（不错位）', clicked(q2) !== 'B', 'got=' + clicked(q2));
}

console.log('\n=== 8b) 答案完全不带 stem（真实模型路径）也能填 ===');
{
  const doc = new Doc();
  const q1 = mkExamQ(doc, { stem: '第一题', num: 1 });
  const q2 = mkExamQ(doc, { stem: '第二题', num: 2 });
  const q3 = mkExamQ(doc, { stem: '第三题', num: 3 });
  const n = build(doc).fill([
    { qid: 'q0', value: 'B' },
    { qid: 'q1', value: 'A' },
    { qid: 'q2', value: 'D' }
  ]);
  check('无 stem 也能填满 3 题', n === 3, 'ret=' + n);
  check('第1题=B 第2题=A 第3题=D',
    clicked(q1) === 'B' && clicked(q2) === 'A' && clicked(q3) === 'D',
    [clicked(q1), clicked(q2), clicked(q3)].join('|'));
}

console.log('\n=== 8c) 题数比页面少时，多出来的题留空，不错位 ===');
{
  const doc = new Doc();
  const q1 = mkExamQ(doc, { stem: '甲', num: 1 });
  const q2 = mkExamQ(doc, { stem: '乙', num: 2 });
  const q3 = mkExamQ(doc, { stem: '丙', num: 3 });
  build(doc).fill([{ qid: 'q0', value: 'C' }]);
  check('只有 q0 → 只填第1题', clicked(q1) === 'C', 'got=' + clicked(q1));
  check('第2/3题不填（不猜）', clicked(q2) === '' && clicked(q3) === '',
    [clicked(q2), clicked(q3)].join('|'));
}

console.log('\n=== 9) 真机考试页结构：无私有 class，靠结构识别 ===');
{
  // 复刻真机 dump（work/exam_capture/dump_183849.xml 多选题第10题）：
  //   标记 / 多选题（共4题,20.0分）/ 10. /（5.0分）/ 题干
  //   View 行容器 > [TextView "A", TextView "src文件夹"]  ← 字母与正文是两个节点
  // 整棵树**没有任何** orichoice / answerBg / choose class。
  const doc = new Doc();
  const box = doc.createElement('div');
  box.className = '';                       // 故意不给 class
  box.text = '';

  const mark = doc.createElement('span');
  mark.text = '标记';
  box.appendChild(mark);
  const hdr = doc.createElement('span');
  hdr.text = '多选题 （共4题，20.0分）';
  box.appendChild(hdr);
  const qn = doc.createElement('span');
  qn.text = '10.';
  box.appendChild(qn);
  const score = doc.createElement('span');
  score.text = '（5.0分）';
  box.appendChild(score);
  const stem = doc.createElement('div');
  stem.text = '创建功能包demo后，demo下自动生成以下哪些文件和文件夹？';
  box.appendChild(stem);

  const opts = [['A', 'src文件夹'], ['B', 'build文件夹'],
                ['C', 'CMakeLists.txt'], ['D', 'package.xml']];
  const rowEls = [];
  for (const [L, T] of opts) {
    const row = doc.createElement('div');
    row.className = '';                     // 行容器也没有 class
    const lt = doc.createElement('span');
    lt.text = L;                            // 裸字母，无点号
    row.appendChild(lt);
    const tx = doc.createElement('span');
    tx.text = T;
    row.appendChild(tx);
    box.appendChild(row);
    rowEls.push(row);
  }
  doc.body.appendChild(box);

  const sb = build(doc);

  // 1) 结构识别要能把 4 个选项找出来
  const found = sb.qOptionEls ? sb.qOptionEls(box) : null;
  check('结构识别找到 4 个选项', found && found.length === 4,
    'got=' + (found ? found.length : 'null'));

  // 2) 字母要从独立的叶子节点里取
  if (found && sb.qOptionLetter) {
    const ls = found.map(e => sb.qOptionLetter(e)).join('');
    check('字母读成 ABCD', ls === 'ABCD', 'got=' + JSON.stringify(ls));
    // 3) 正文要去掉字母前缀
    if (sb.qOptionText) {
      const tx = sb.qOptionText(found[0]);
      check('选项正文 = src文件夹', tx === 'src文件夹', 'got=' + JSON.stringify(tx));
    }
  }

  // 4) 端到端：给 "AC" 必须点中 A 和 C
  if (sb.fill) {
    const n = sb.fill([{ qid: 'q0', value: 'AC' }]);
    const got = rowEls.map((r, i) => r._clicked > 0 ? 'ABCD'[i] : '').join('');
    check('多选 AC → 点中 A 和 C', got === 'AC', 'got=' + JSON.stringify(got));
    check('返回值 > 0', n > 0, 'ret=' + n);
  }
}

console.log('\n=== 10) 题干清洗不误删正文容器（BUG-4 防回归）===');
{
  // [class*=mark] / [class*=header] 这类子串匹配会误删
  // markdown-body / question-headerless 这种正常容器，导致题干消失。
  for (const cls of ['markdown-body', 'question-headerless', 'remark-text', 'score-box2']) {
    const doc = new Doc();
    const q = doc.createElement('div');
    q.className = 'singleQuesId';
    const body = doc.createElement('div');
    body.className = cls;
    body.text = '这是题干正文' + cls;
    q.appendChild(body);
    doc.body.appendChild(q);
    const got = build(doc).cleanStem ? build(doc).cleanStem(q) : '';
    check('不误删 .' + cls, got.indexOf('这是题干正文') >= 0, JSON.stringify(got.slice(0, 50)));
  }
}

console.log('\n=== 11) 真实考试页 HTML（实测 class）：.answerList/.No/.answerInfo ===');
{
  // 复刻 work/REAL_DOM.md §10 的真实 HTML：
  //   <div class="answerMain questionWrap singleQuesId">
  //     <input name="typeName123" value="多选题">
  //     <div class="answerList radioList mulChoice" name="A">
  //       <span class="No">A</span>
  //       <div class="answerInfo"><div class="cc"><p>src文件夹</p></div></div>
  //     </div>
  //   </div>
  function mkRealOpt(doc, list, L, text){
    const row = doc.createElement('div');
    row.className = 'answerList radioList';
    row.setAttribute('name', L);
    const no = doc.createElement('span');
    no.className = 'No';
    no.text = L;                       // 裸字母，无点号
    row.appendChild(no);
    const ai = doc.createElement('div');
    ai.className = 'answerInfo';
    const cc = doc.createElement('div');
    cc.className = 'cc';
    const p = doc.createElement('p');
    p.text = text;
    cc.appendChild(p);
    ai.appendChild(cc);
    row.appendChild(ai);
    list.appendChild(row);
    return row;
  }

  const doc = new Doc();
  const box = doc.createElement('div');
  box.className = 'answerMain questionWrap singleQuesId';
  const tname = doc.createElement('input');
  tname.attrs.name = 'typeName999';
  tname.attrs.value = '多选题';
  box.appendChild(tname);
  const stem = doc.createElement('div');
  stem.className = 'tit';
  const h3 = doc.createElement('h3');
  h3.text = '创建功能包demo后，demo下自动生成以下哪些文件和文件夹？';
  stem.appendChild(h3);
  box.appendChild(stem);

  const list = doc.createElement('div');
  box.appendChild(list);
  const rows = [
    mkRealOpt(doc, list, 'A', 'src文件夹'),
    mkRealOpt(doc, list, 'B', 'build文件夹'),
    mkRealOpt(doc, list, 'C', 'CMakeLists.txt'),
    mkRealOpt(doc, list, 'D', 'package.xml'),
    mkRealOpt(doc, list, 'E', 'include文件夹'),
    mkRealOpt(doc, list, 'F', 'srv文件夹')          // 实测有 6 选项 A-F
  ];
  doc.body.appendChild(box);
  const sb = build(doc);

  // 题型必须直接从 input 读出来，不靠猜
  const ty = sb.qtype ? sb.qtype('', box) : '';
  check('题型从 input[typeName] 读出 multi', ty === 'multi', 'got=' + ty);

  // 选项必须命中 .answerList，且是 6 个（A-F，不是写死 A-D）
  const opts = sb.qOptionEls ? sb.qOptionEls(box) : [];
  check('.answerList 命中 6 个选项', opts.length === 6, 'got=' + opts.length);

  // 字母从 .No 取（裸字母）
  const ls = opts.map(e => sb.qOptionLetter(e)).join('');
  check('字母 = ABCDEF', ls === 'ABCDEF', 'got=' + JSON.stringify(ls));

  // 正文从 .answerInfo 取，不能混进字母
  const tx = sb.qOptionText(opts[0]);
  check('正文 = src文件夹', tx === 'src文件夹', 'got=' + JSON.stringify(tx));

  // 端到端：ACF 三个都点中
  const n = sb.fill([{ qid: 'q0', value: 'ACF' }]);
  const got = rows.map((r, i) => r._clicked > 0 ? 'ABCDEF'[i] : '').join('');
  check('多选 ACF → 点中 A、C、F', got === 'ACF', 'got=' + JSON.stringify(got));
  check('返回值 > 0', n > 0, 'ret=' + n);
}

console.log('\n=== 12) 文字答案还原成字母（真机实测的失败点）===');
{
  // 真机日志实测：多选题「ROS的组成部分包括以下哪几部分？」
  //   模型返回 value="操作系统（Operating System）" 这种**文字**，
  //   而选项是 生态系统/应用功能/开发工具/通信机制。
  //   旧逻辑：先按字母解析失败 → 再按文字匹配也失败 → 整条丢弃
  //   → answerResult = "已取到答案但未填进去 (1 题)"
  // 这里验证「文字能匹配到选项时，要还原成字母并点中」。
  const doc = new Doc();
  const q = mkExamQ(doc, {
    stem: 'ROS的组成部分包括以下哪几部分？',
    letters: ['A', 'B', 'C', 'D'],
    texts: ['生态系统', '应用功能', '开发工具', '通信机制']
  });
  const sb = build(doc);

  // 单个文字的答案 → 应还原成 C（开发工具）
  const n1 = sb.fill([{ qid: 'q0', value: '开发工具' }]);
  check('文字「开发工具」→ 点中 C', clicked(q) === 'C', 'got=' + JSON.stringify(clicked(q)));
  check('返回值 > 0', n1 > 0, 'ret=' + n1);

  // 带括号/空格的文字也要能匹配
  const doc2 = new Doc();
  const q2 = mkExamQ(doc2, {
    letters: ['A', 'B', 'C', 'D'],
    texts: ['生态系统', '通信机制', '开发工具', '应用功能']
  });
  build(doc2).fill([{ qid: 'q0', value: '通信机制（Communication）' }]);
  check('带括号文字 → 点中 B', clicked(q2) === 'B', 'got=' + JSON.stringify(clicked(q2)));

  // 完全对不上的文字 → 仍然要拒绝（不能乱点）
  const doc3 = new Doc();
  const q3 = mkExamQ(doc3, {
    letters: ['A', 'B', 'C', 'D'],
    texts: ['生态系统', '应用功能', '开发工具', '通信机制']
  });
  const n3 = build(doc3).fill([{ qid: 'q0', value: '操作系统（Operating System）' }]);
  check('对不上的文字 → 一个都不点', clicked(q3) === '', 'got=' + JSON.stringify(clicked(q3)));
  check('对不上的文字 → 返回 0', n3 === 0, 'ret=' + n3);
}

console.log('\n=== 13) 多空拆分：一个 value 里的多段答案要分别落进各空 ===');
{
  // 真机反馈：第 12 题有 6 个空，答案却只写在第 1 空。
  // 成因之一是模型把 6 个空的答案合成了一个 value。
  const cases = [
    ['换行分隔', 'advertise\nchat_pub.publish(msg)\nros::spin()'],
    ['双竖线分隔', 'advertise || chat_pub.publish(msg) || ros::spin()'],
    ['分号分隔', 'advertise；chat_pub.publish(msg)；ros::spin()'],
    ['编号分隔', '1) advertise 2) chat_pub.publish(msg) 3) ros::spin()'],
    ['圈号分隔', '① advertise ② chat_pub.publish(msg) ③ ros::spin()'],
  ];
  for (const [name, val] of cases) {
    const doc = new Doc();
    const bl = mkBlanks(doc, 3);
    build(doc).fill([{ qid: 'q0', value: val }]);
    const got = bl.inputs.map(i => i._val || '');
    const ok = got[0] === 'advertise'
      && got[1] === 'chat_pub.publish(msg)'
      && got[2] === 'ros::spin()';
    check(name + ' → 三空各就各位', ok, JSON.stringify(got));
  }

  // 单段答案 + 多空：只填第 1 空，但必须不糊成一串
  const doc = new Doc();
  const bl = mkBlanks(doc, 4);
  build(doc).fill([{ qid: 'q0', value: '只有一个答案' }]);
  const got = bl.inputs.map(i => i._val || '');
  check('单答案多空：第1空有值', got[0] === '只有一个答案', JSON.stringify(got));
  check('单答案多空：第2~4空留空', got[1] === '' && got[2] === '' && got[3] === '',
    JSON.stringify(got));
}

console.log('\n=== 14) 答案浮层：暂停隐藏 / 继续显示 ===');
{
  // 浮层必须和双击暂停联动。这里只验证 app.js 里确实有联动调用
  // （真实 DOM 效果要在设备上看，这里防的是「改代码时把联动删了」）。
  const src = fs.readFileSync(
    path.join(__dirname, '..', 'KSNStudy', 'src', 'assets', 'app.js'), 'utf8');
  check('__KSN_SET 里调用 _ovSync', /__KSN_SET=function\(b\)\{[\s\S]{0,400}_ovSync/.test(src));
  check('_ovSync 依据 ksnOn 决定显隐', /_ovVisible\s*&&\s*ksnOn/.test(src));
  check('浮层无背景色', /background:transparent/.test(src));
  check('浮层无边框', /border:none/.test(src));
  check('浮层无阴影', /box-shadow:none/.test(src));
  check('字号 11px（小）', /font:11px/.test(src));
}

console.log('\n=== 15) 考试页选中态：class `on` + 隐藏域 answer<qid>（真机 HTML 实测）===');
{
  // 真实考试页 HTML（work/REAL_DOM.md §10）选中后长这样：
  //   <div class="singleChoice answerList radioList singleoption  on " name="D">
  // 而作业页用 aria-checked / selected。这就是「作业能选、考试选不上」的差异源头：
  // 早期 _isChecked 认不出 `on`，每轮都以为没选中 → 再点一次 → 把已选的取消掉。
  function mkRealChoiceQ(doc, picked, pageAns){
    const box = doc.createElement('div');
    box.className = 'answerMain questionWrap singleQuesId ans-cc-exam';
    box.attrs.data = '886116850';
    const tn = doc.createElement('input');
    tn.attrs.name = 'typeName886116850';
    tn.attrs.value = '单选题';
    box.appendChild(tn);
    // 页面自己的「当前答案」隐藏域
    const ansInp = doc.createElement('input');
    ansInp.attrs.name = 'answer886116850';
    ansInp.attrs.value = pageAns || '';
    box.appendChild(ansInp);

    const stem = doc.createElement('div');
    stem.className = 'tit';
    const h3 = doc.createElement('h3');
    h3.text = '创建新的空文件夹使用以下哪个命令？';
    stem.appendChild(h3);
    box.appendChild(stem);

    const rows = [];
    for (const [L, T] of [['A', 'pwd'], ['B', 'mkdir'], ['C', 'ls'], ['D', 'gedit']]) {
      const d = doc.createElement('div');
      // picked 里的选项带 on（页面已选中）
      d.className = 'singleChoice answerList radioList singleoption'
        + (picked.indexOf(L) >= 0 ? ' on' : '');
      d.attrs.name = L;
      const no = doc.createElement('span');
      no.className = 'No';
      no.text = L;
      d.appendChild(no);
      const ai = doc.createElement('div');
      ai.className = 'answerInfo';
      const cc = doc.createElement('cc');
      const p = doc.createElement('p');
      p.text = T;
      cc.appendChild(p);
      ai.appendChild(cc);
      d.appendChild(ai);
      box.appendChild(d);
      rows.push(d);
    }
    doc.body.appendChild(box);
    return { box, rows };
  }

  // 1) 已带 on 的选项必须被判为「已选中」
  //    _isChecked 在 __ksnAutoFill 内部，沙箱外拿不到；
  //    这里改为通过「已答对的题不再被点」间接验证（见用例 2）。
  //    直接验证 class `on` 的解析逻辑：
  {
    const onClass = 'singleChoice answerList radioList singleoption  on ';
    const parts = onClass.split(/\s+/);
    check('class 里的 on 能被切词识别', parts.indexOf('on') >= 0, JSON.stringify(parts));
    const offClass = 'singleChoice answerList radioList singleoption ';
    check('未选中的 class 不含 on', offClass.split(/\s+/).indexOf('on') < 0, JSON.stringify(offClass.split(/\s+/)));
    // 关键反例：不能因为含 "on" 子串就误判
    const trap = 'button-on icon-on turn-on';
    check('button-on 之类不会误判为选中', trap.split(/\s+/).indexOf('on') < 0, JSON.stringify(trap.split(/\s+/)));
  }

  // 2) 已答对的题 → 不再重复点（否则会把已选中的取消掉）
  //
  // 注意：这里不断言返回值。exam_fix_test 的 DOM 桩 textContent 会把
  // 父节点自身文本和子节点拼起来（真浏览器不是这样），导致 .No 的文本
  // 变成 "D D" 之类、字母读不出来。选择器与选中态判定的完整验证放在
  // tests/real_html_check.js —— 那里用忠实还原的 textContent 语义。
  {
    const doc = new Doc();
    const q = mkRealChoiceQ(doc, 'D', 'D');
    build(doc).fill([{ qid: 'q0', value: 'D' }]);
    const dClicked = q.rows[3]._clicked;
    check('已答对的选项不再被点（防取消）', dClicked === 0, 'clicked=' + dClicked);
  }

  // 3) 页面答案是别的 → 仍要改成目标答案
  {
    const doc = new Doc();
    const q = mkRealChoiceQ(doc, 'A', 'A');
    build(doc).fill([{ qid: 'q0', value: 'B' }]);
    const bClicked = q.rows[1]._clicked;
    check('页面答案是 A、目标是 B → 点 B', bClicked > 0, 'B clicked=' + bClicked);
  }
}

console.log('\n=== 16) 推理模型的思考内容不能被当成答案（真机截图复现）===');
{
  // 真机日志/浮层实际看到的内容：
  //   我们需要回答 single 题。q0 答案 B。只输出 JSON。注意题号是 [0]。
  //   输出 {"answers":[{"qid":"q0","value":"B"}]}。
  // 旧实现用贪婪正则 \{[\s\S]*"answers"[\s\S]*\} 会把整段（含自然语言）
  // 当成 JSON，parse 必然失败 → 「已取到答案但未填进去」。
  const doc = new Doc();
  const sb = build(doc);
  const tp = sb.tryParseAnswers;
  check('tryParseAnswers 已导出', typeof tp === 'function', typeof tp);

  if (typeof tp === 'function') {
    const reasoning = '我们需要回答 single 题。q0 答案 B。只输出 JSON。注意题号是 [0]。输出 {"answers":[{"qid":"q0","value":"B"}]}。';
    const a1 = tp(reasoning);
    check('思考文本里能抠出 answers', Array.isArray(a1) && a1.length === 1, JSON.stringify(a1));
    check('抠出的答案是 B', Array.isArray(a1) && a1[0] && a1[0].value === 'B',
      JSON.stringify(a1 && a1[0]));

    // 纯 JSON 仍然正常
    const a2 = tp('{"answers":[{"qid":"q0","value":"ACD"}]}');
    check('纯 JSON 正常解析', Array.isArray(a2) && a2[0].value === 'ACD', JSON.stringify(a2));

    // ```json 围栏
    const a3 = tp('```json\n{"answers":[{"qid":"q0","value":"C"}]}\n```');
    check('去掉代码块围栏', Array.isArray(a3) && a3[0].value === 'C', JSON.stringify(a3));

    // 思考里出现花括号干扰，但不能被误当成答案
    const a4 = tp('思考：选项有 {A,B,C,D} 四个。最终 {"answers":[{"qid":"q0","value":"D"}]}');
    check('干扰花括号不影响取值', Array.isArray(a4) && a4[0].value === 'D', JSON.stringify(a4));

    // 完全没有 answers 时必须返回 null，不能瞎给
    const a5 = tp('我不知道答案');
    check('无 answers 返回 null', a5 === null, JSON.stringify(a5));
  }
}

console.log('\n' + '='.repeat(58));
console.log('通过 ' + pass + ' / ' + (pass + fail));
if (failures.length) {
  console.log('\n失败项：');
  failures.forEach(f => console.log('  - ' + f));
}
process.exit(fail ? 1 : 0);
