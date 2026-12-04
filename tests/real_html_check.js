'use strict';
// 用「真实 HTML 文本」喂给一个最小解析器，验证选择器逻辑，
// 避开测试桩 textContent 拼接带来的偏差。
const fs = require('fs');
const path = require('path');
const src = fs.readFileSync(path.join(__dirname, '..', 'KSNStudy', 'src', 'assets', 'app.js'), 'utf8');

function grabFunc(name) {
  let idx = src.indexOf('function ' + name + '(');
  if (idx < 0) return '';
  const b = src.indexOf('{', idx);
  let d = 0, e = -1;
  for (let k = b; k < src.length; k++) {
    const c = src[k];
    if (c === '{') d++; else if (c === '}') { d--; if (d === 0) { e = k + 1; break; } }
  }
  return src.slice(idx, e);
}

// ---- 极简元素：textContent 只含自身直接文本 + 子元素文本，与浏览器一致 ----
function E(tag, cls, text, attrs) {
  this.tagName = tag; this.className = cls || ''; this.ownText = text || '';
  this.attrs = attrs || {}; this.children = []; this.parentNode = null;
  this._clicked = 0; this.offsetWidth = 10; this.offsetHeight = 10;
}
E.prototype.appendChild = function (c) { c.parentNode = this; this.children.push(c); return c; };
E.prototype.getAttribute = function (k) { return this.attrs[k] === undefined ? null : this.attrs[k]; };
E.prototype.click = function () { this._clicked++; };
Object.defineProperty(E.prototype, 'textContent', {
  get() {
    let s = this.ownText;
    for (const c of this.children) s += c.textContent;
    return s;
  }
});
E.prototype.querySelectorAll = function (sel) {
  const sels = sel.split(',').map(x => x.trim()).filter(Boolean);
  const out = [];
  const walk = n => {
    if (n !== this && sels.some(one => m(n, one))) out.push(n);
    for (const c of n.children) walk(c);
  };
  walk(this);
  return out;
};
E.prototype.querySelector = function (sel) { const r = this.querySelectorAll(sel); return r.length ? r[0] : null; };
function m(n, sel) {
  sel = sel.trim(); if (!sel) return false;
  const mm = sel.match(/^([a-zA-Z*]*)/); const tag = (mm && mm[1]) || '';
  if (tag && tag !== '*' && (n.tagName || '').toLowerCase() !== tag.toLowerCase()) return false;
  for (const c of (sel.match(/\.([\w-]+)/g) || []).map(x => x.slice(1))) {
    if (!('' + n.className).split(/\s+/).includes(c)) return false;
  }
  const re = /\[\s*([\w-]+)\s*(\*=|\^=|\$=|=)?\s*("([^"]*)"|'([^']*)'|([^\]\s]*))?\s*\]/g;
  let am;
  while ((am = re.exec(sel)) !== null) {
    const name = am[1], op = am[2] || '';
    const want = am[4] !== undefined ? am[4] : (am[5] !== undefined ? am[5] : (am[6] || ''));
    const has = n.attrs[name];
    if (has === undefined || has === null) return false;
    const got = '' + has;
    if (op === '=' && got !== want) return false;
    if (op === '*=' && !got.includes(want)) return false;
    if (op === '^=' && !got.startsWith(want)) return false;
    if (op === '$=' && !got.endsWith(want)) return false;
  }
  return true;
}

// ---- 按真实考试页 HTML 建树（选中态在 D 上带 on）----
const body = new E('body');
const box = new E('div', 'answerMain questionWrap singleQuesId ans-cc-exam', '', { data: '886116850' });
body.appendChild(box);
box.appendChild(new E('input', '', '', { name: 'type886116850', value: '0' }));
box.appendChild(new E('input', '', '', { name: 'typeName886116850', value: '单选题' }));
box.appendChild(new E('input', '', '', { name: 'answer886116850', value: 'D' }));

const rows = [];
for (const [L, T] of [['A', 'pwd'], ['B', 'mkdir'], ['C', 'ls'], ['D', 'gedit']]) {
  // 关键：选中态是 class 里的 on
  const d = new E('div', 'singleChoice answerList radioList singleoption' + (L === 'D' ? '  on ' : ' '), '', { name: L });
  d.appendChild(new E('span', 'No', L));
  const ai = new E('div', 'answerInfo');
  const cc = new E('cc');
  cc.appendChild(new E('p', '', T));
  ai.appendChild(cc);
  d.appendChild(ai);
  box.appendChild(d);
  rows.push(d);
}

const doc = { body, querySelectorAll: s => body.querySelectorAll(s), querySelector: s => body.querySelector(s) };

// ---- 抠出需要的函数并跑 ----
const deps = ['qOptionEls', 'qOptionElsByStructure', 'qOptionLetter', 'qOptionText', 'qtype'].map(grabFunc).join('\n');
const qbox = (src.match(/var QBOX_SEL = \[[\s\S]*?\]\.join\([^)]*\);/) || [''])[0];
const api = new Function('document', 'return (function(){' + qbox + '\n' + deps + '\nreturn {QBOX_SEL,qOptionEls,qOptionLetter,qOptionText,qtype};})()')(doc);

console.log('QBOX 命中容器数 =', doc.querySelectorAll(api.QBOX_SEL).length);
const opts = api.qOptionEls(box);
console.log('选项数 =', opts.length);
opts.forEach((o, i) => console.log(`  [${i}] letter=${JSON.stringify(api.qOptionLetter(o))} text=${JSON.stringify(api.qOptionText(o))} class="${o.className.trim()}"`));
console.log('qtype =', api.qtype('', box));

// 选中态判定（复刻 _isChecked 的 on 逻辑）
const isOn = el => ('' + el.className).split(/\s+/).includes('on');
console.log('D 是否判为已选中 =', isOn(opts[3]));
