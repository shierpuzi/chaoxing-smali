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
const metaRes = (appSrc.match(/var (STEM_META|STEM_HEADER|STEM_HEADER2)\s*=[^;]+;/g) || []).join('\n');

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


const doc=new Doc();
const bare=doc.createElement('div');
bare.className='singleQuesId';
const ab=doc.createElement('div');
bare.appendChild(ab);
['A','B','C','D'].forEach(L=>{ const sp=doc.createElement('span'); sp.className='choose'; sp.text=L+' x'; ab.appendChild(sp); });
doc.body.appendChild(bare);
const sb=build(doc);
console.log('innerText:', JSON.stringify(bare.innerText));
console.log('textContent:', JSON.stringify(bare.textContent));
console.log('qtype result:', sb.qtype ? sb.qtype('', bare) : 'NO qtype');
