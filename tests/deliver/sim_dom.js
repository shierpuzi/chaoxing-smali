/**
 * sim_dom.js —— 手机 WebView 考试页的「DOM 桩 + 页面语义」
 *
 * 这是全项目唯一一份「考试页语义」实现：verify_sim.js（node 验证）用它造 DOM，
 * exam_webview_sim.py 的网页端按同一份 sim_questions.json 渲染。
 *
 * 与 tests/exam_fix_test.js 的桩相比，这里**多了三件关键能力**，缺了就测不出真机 bug：
 *
 *   1) 真正的**事件派发**：el.click() 只触发 click 监听器（跟浏览器一致），
 *      而不是像现有桩那样只把一个计数器 +1。否则「绑 touchend 的页面点不动」
 *      这个事实在测试里根本表达不出来。
 *   2) **touchstart/touchend** 监听与冒泡。
 *   3) 选项的可选绑定模式：click-only / touchend-only / both，
 *      对应 ?bind= 参数。真机是 touchend-only。
 *
 * 刻意**保持**的浏览器行为（都会影响结论，不是偷懒）：
 *   · querySelectorAll 不返回自身
 *   · textContent 把子树文本用空格拼起来（字母节点与正文节点分离 → "A src文件夹"）
 *   · identifier 可用的选择器子集：tag / .class / #id / [attr] / [attr=v] / [attr*=] /
 *     [attr^=] / [attr$=] / :not(...) / 后代组合（空格）
 *   · offsetWidth 为 0（display:none）的元素会被 app.js 的可见性过滤掉
 *
 * 用法（node）：
 *   const SimDom = require('./sim_dom.js');
 *   const doc = new SimDom.Dom();
 *   const page = SimDom.buildExam(doc, questions, { bind: 'touch' });
 *   page.goto(0);                      // 单题翻页：一屏一题
 *   page.selectedLetters(0);           // 卷面上真实选中的字母
 */
(function (root, factory) {
  if (typeof module === 'object' && module.exports) module.exports = factory();
  else root.SimDom = factory();
})(typeof globalThis !== 'undefined' ? globalThis : this, function () {
  'use strict';

  // ============================================================ 选择器引擎
  function parseCompound(t) {
    var c = { tag: '', cls: [], id: null, attrs: [], nots: [] };
    var m = /^([a-zA-Z*][\w-]*)/.exec(t);
    var i = 0;
    if (m) { c.tag = m[1].toLowerCase(); i = m[1].length; }
    while (i < t.length) {
      var ch = t[i];
      if (ch === '.' || ch === '#') {
        var mm = /^[\w-]+/.exec(t.slice(i + 1));
        if (!mm) { i++; continue; }
        if (ch === '.') c.cls.push(mm[0]); else c.id = mm[0];
        i += 1 + mm[0].length;
      } else if (ch === '[') {
        var j = t.indexOf(']', i);
        if (j < 0) break;
        c.attrs.push(parseAttr(t.slice(i + 1, j)));
        i = j + 1;
      } else if (t.slice(i, i + 5) === ':not(') {
        var depth = 0, k = i + 4, end = t.length;
        for (; k < t.length; k++) {
          if (t[k] === '(') depth++;
          else if (t[k] === ')') { depth--; if (depth === 0) { end = k; break; } }
        }
        c.nots.push(parseCompound(t.slice(i + 5, end)));
        i = end + 1;
      } else i++;
    }
    return c;
  }

  function parseAttr(body) {
    var m = /^\s*([\w-]+)\s*(\*=|\^=|\$=|=)?\s*("([^"]*)"|'([^']*)'|([^\]\s]*))?\s*$/.exec(body);
    if (!m) return { name: body.trim(), op: '', want: '' };
    return {
      name: m[1], op: m[2] || '',
      want: m[4] !== undefined ? m[4] : (m[5] !== undefined ? m[5] : (m[6] || ''))
    };
  }

  function parseComplex(s) {
    var toks = [], buf = '', depth = 0;
    for (var i = 0; i < s.length; i++) {
      var ch = s[i];
      if (ch === '[' || ch === '(') depth++;
      else if (ch === ']' || ch === ')') depth--;
      if (/\s/.test(ch) && depth === 0) { if (buf) { toks.push(buf); buf = ''; } }
      else buf += ch;
    }
    if (buf) toks.push(buf);
    return toks.map(parseCompound);
  }

  function parseSelectorList(sel) {
    return String(sel).split(',').map(function (x) { return x.trim(); })
      .filter(Boolean).map(parseComplex);
  }

  function ownClasses(n) {
    return ('' + (n.className || '')).split(/\s+/).filter(Boolean);
  }

  function matchesCompound(n, c) {
    if (c.tag && c.tag !== '*' && (n.tagName || '').toLowerCase() !== c.tag) return false;
    var own = ownClasses(n);
    for (var i = 0; i < c.cls.length; i++) if (own.indexOf(c.cls[i]) < 0) return false;
    if (c.id && n.attrs.id !== c.id) return false;
    for (var a = 0; a < c.attrs.length; a++) {
      var at = c.attrs[a];
      var has = n.attrs[at.name];
      if (has === undefined || has === null) return false;
      var got = '' + has;
      if (at.op === '=' && got !== at.want) return false;
      if (at.op === '*=' && got.indexOf(at.want) < 0) return false;
      if (at.op === '^=' && got.indexOf(at.want) !== 0) return false;
      if (at.op === '$=' && (at.want.length === 0 || got.slice(-at.want.length) !== at.want)) return false;
    }
    for (var z = 0; z < c.nots.length; z++) if (matchesCompound(n, c.nots[z])) return false;
    return true;
  }

  // 复合选择器（含后代组合）匹配；ancestorStop 是「向上找祖先时最远能到哪」
  function matchesComplex(n, compounds, ancestorStop) {
    function rec(node, idx) {
      if (!matchesCompound(node, compounds[idx])) return false;
      if (idx === 0) return true;
      var p = node.parentNode;
      while (p) {
        if (rec(p, idx - 1)) return true;
        if (p === ancestorStop) break;
        p = p.parentNode;
      }
      return false;
    }
    return rec(n, compounds.length - 1);
  }

  // ============================================================ 事件
  function makeEventClass() {
    function E(type, init) {
      init = init || {};
      this.type = type;
      this.bubbles = !!init.bubbles;
      this.cancelable = !!init.cancelable;
      this.defaultPrevented = false;
      this._stopped = false;
      for (var k in init) if (Object.prototype.hasOwnProperty.call(init, k) && k !== 'type') this[k] = init[k];
    }
    E.prototype.preventDefault = function () { this.defaultPrevented = true; };
    E.prototype.stopPropagation = function () { this._stopped = true; };
    E.prototype.stopImmediatePropagation = function () { this._stopped = true; };
    return E;
  }
  var TouchEvent = makeEventClass();
  var MouseEvent = makeEventClass();
  var Event = makeEventClass();

  // ============================================================ 元素
  function El(tag, attrs, text, cls) {
    this.tagName = ('' + tag).toUpperCase();
    this.attrs = attrs || {};
    this.text = text || '';
    this.className = cls || '';
    this.children = [];
    this.parentNode = null;
    this.style = {};
    this._ow = 10;
    this._oh = 10;
    this._listeners = {};
    this._clicked = 0;          // 兼容老桩：记录 click() 被调用次数
    this._events = [];          // 本元素上收到过的所有事件类型（调试用）
  }
  Object.defineProperty(El.prototype, 'offsetWidth', {
    get: function () { return (this.style && this.style.display === 'none') ? 0 : this._ow; }
  });
  Object.defineProperty(El.prototype, 'offsetHeight', {
    get: function () { return (this.style && this.style.display === 'none') ? 0 : this._oh; }
  });
  Object.defineProperty(El.prototype, 'classList', {
    get: function () {
      var self = this;
      return {
        contains: function (c) { return ownClasses(self).indexOf(c) >= 0; },
        add: function () {
          var own = ownClasses(self);
          for (var i = 0; i < arguments.length; i++) if (own.indexOf(arguments[i]) < 0) own.push(arguments[i]);
          self.className = own.join(' ');
        },
        remove: function () {
          var drop = Array.prototype.slice.call(arguments);
          self.className = ownClasses(self).filter(function (c) { return drop.indexOf(c) < 0; }).join(' ');
        },
        toggle: function (c, force) {
          var on = ownClasses(self).indexOf(c) >= 0;
          var want = (force === undefined) ? !on : !!force;
          if (want) this.add(c); else this.remove(c);
          return want;
        }
      };
    }
  });
  El.prototype.appendChild = function (c) { c.parentNode = this; this.children.push(c); return c; };
  El.prototype.getAttribute = function (k) { return this.attrs[k] === undefined ? null : this.attrs[k]; };
  El.prototype.setAttribute = function (k, v) { this.attrs[k] = v; };
  El.prototype.removeAttribute = function (k) { delete this.attrs[k]; };
  El.prototype.getBoundingClientRect = function () {
    return { left: 0, top: 0, width: this.offsetWidth, height: this.offsetHeight, right: this.offsetWidth, bottom: this.offsetHeight };
  };
  El.prototype.focus = function () {};
  El.prototype.addEventListener = function (type, fn) {
    (this._listeners[type] = this._listeners[type] || []).push(fn);
  };
  El.prototype.removeEventListener = function (type, fn) {
    var l = this._listeners[type] || [];
    var i = l.indexOf(fn); if (i >= 0) l.splice(i, 1);
  };
  El.prototype.dispatchEvent = function (ev) {
    if (!ev || !ev.type) return true;
    this._events.push(ev.type);
    // 冒泡：target → 祖先链
    var path = [], n = this;
    while (n) { path.push(n); n = n.parentNode; }
    for (var i = 0; i < path.length; i++) {
      var node = path[i];
      node._events && node._events.push('~' + ev.type);
      var ls = (node._listeners[ev.type] || []).slice();
      for (var j = 0; j < ls.length; j++) {
        try { ls[j].call(node, ev); } catch (e) { /* 页面监听器报错不影响派发 */ }
        if (ev._stopped) break;
      }
      if (ev._stopped || !ev.bubbles) break;
    }
    return !ev.defaultPrevented;
  };
  // 关键：跟浏览器一致 —— click() 只派发一个 click 事件，不派发 touch。
  El.prototype.click = function () {
    this._clicked++;
    this.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, button: 0 }));
  };
  Object.defineProperty(El.prototype, 'textContent', {
    get: function () {
      var parts = [];
      if (this.text) parts.push(this.text);
      for (var i = 0; i < this.children.length; i++) {
        var t = this.children[i].textContent;
        if (t) parts.push(t);
      }
      return parts.join(' ');
    },
    set: function (v) { this.text = '' + v; this.children = []; }
  });
  Object.defineProperty(El.prototype, 'innerText', {
    get: function () {
      // 块级子节点各占一行，模拟浏览器的 innerText
      var parts = [];
      if (this.text) parts.push(this.text);
      for (var i = 0; i < this.children.length; i++) {
        var t = this.children[i].innerText;
        if (t) parts.push(t);
      }
      return parts.join('\n');
    }
  });
  Object.defineProperty(El.prototype, 'value', {
    get: function () { return this._value === undefined ? (this.attrs.value || '') : this._value; },
    set: function (v) { this._value = '' + v; }
  });
  El.prototype.querySelectorAll = function (sel) {
    var list = parseSelectorList(sel);
    var out = [];
    var self = this;
    (function walk(n) {
      for (var i = 0; i < n.children.length; i++) {
        var c = n.children[i];
        for (var s = 0; s < list.length; s++) {
          if (matchesComplex(c, list[s], self)) { out.push(c); break; }
        }
        walk(c);
      }
    })(this);
    return out;
  };
  El.prototype.querySelector = function (sel) {
    var r = this.querySelectorAll(sel);
    return r.length ? r[0] : null;
  };
  El.prototype.cloneNode = function () {
    var c = new El(this.tagName, Object.assign({}, this.attrs), this.text, this.className);
    c.style = Object.assign({}, this.style);
    for (var i = 0; i < this.children.length; i++) c.appendChild(this.children[i].cloneNode());
    return c;
  };
  El.prototype.remove = function () {
    if (!this.parentNode) return;
    var i = this.parentNode.children.indexOf(this);
    if (i >= 0) this.parentNode.children.splice(i, 1);
    this.parentNode = null;
  };
  El.prototype.contains = function (n) {
    var c = n;
    while (c) { if (c === this) return true; c = c.parentNode; }
    return false;
  };

  // ============================================================ document
  function Dom() {
    this.body = new El('body');
    this.documentElement = this.body;
    this.scrollingElement = this.body;
  }
  Dom.prototype.createElement = function (t) { return new El(t); };
  Dom.prototype.querySelectorAll = function (sel) {
    var list = parseSelectorList(sel);
    var out = [];
    var self = this;
    (function walk(n) {
      for (var i = 0; i < n.children.length; i++) {
        var c = n.children[i];
        for (var s = 0; s < list.length; s++) {
          if (matchesComplex(c, list[s], self.body)) { out.push(c); break; }
        }
        walk(c);
      }
    })(this.body);
    return out;
  };
  Dom.prototype.querySelector = function (sel) {
    var r = this.querySelectorAll(sel);
    return r.length ? r[0] : null;
  };

  // ============================================================ 考试页语义
  // 结构严格照 work/REAL_DOM.md §10（真机 realdom dump）：
  //   <div class="answerMain questionWrap singleQuesId ans-cc-exam" data="<qid>">
  //     <input type="hidden" name="type<qid>" value="1">
  //     <input type="hidden" name="questionId" id="questionId" value="<qid>">
  //     <input type="hidden" name="typeName<qid>" value="多选题">
  //     <input type="text" name="hidetext" style="display:none">
  //     <input type="hidden" id="answers<qid>" name="answers<qid>" value="">
  //     <div class="answerCon "><div class="pad30">
  //       <div class="tit"><span class="asFlagBtn"><span class="lb">标记</span></span>
  //         <h3>多选题 （共4题，20.0分）</h3> 2.<span>（5.0分）</span><p>题干</p></div>
  //       <div class="mulChoice answerList radioList " name="A">
  //         <span class="No">A</span>
  //         <div class="answerInfo"><cc><p>正文</p></cc></div>
  //       </div> …
  //     </div></div>
  //   </div>
  //
  // 选项的「选中」只由**页面自己的事件监听**改变（跟真机一样）：
  //   bind=click  → 只听 click
  //   bind=touch  → 只听 touchstart+touchend（真机）
  //   bind=both   → touch + click 都听（移动端最常见）
  // 单选用互斥（clear others + add .check_answer）；
  // 多选用 toggle（.check_answer_dx），跟真机「再点一次取消」一致。

  // 多选判定：以 typeName / typeCode 为准（跟 app.js 读 input 的方式一致），
  // 也接受显式 q.multi，方便单独造场景。
  function isMultiOf(q) {
    if (q.multi !== undefined) return !!q.multi;
    return /多选/.test(q.typeName || '') || String(q.typeCode) === '1';
  }

  function text(doc, tag, s, cls) {    var e = doc.createElement(tag);
    if (cls) e.className = cls;
    e.text = s;
    return e;
  }

  function buildQuestion(doc, q, total, page) {
    var box = doc.createElement('div');
    box.className = 'answerMain questionWrap singleQuesId ans-cc-exam paddBot100';
    box.setAttribute('data', String(q.qid));

    function hidden(name, id, value) {
      var i = doc.createElement('input');
      i.setAttribute('type', 'hidden');
      i.setAttribute('name', name);
      if (id) i.setAttribute('id', id);
      i.setAttribute('value', value);
      return i;
    }
    box.appendChild(hidden('type' + q.qid, null, q.typeCode));
    box.appendChild(hidden('questionId', 'questionId', String(q.qid)));
    box.appendChild(hidden('typeName' + q.qid, null, q.typeName));
    var ht = doc.createElement('input');
    ht.setAttribute('type', 'text');
    ht.setAttribute('name', 'hidetext');
    ht.style.display = 'none';               // 真机上就有一行 display:none 的 hidetext
    box.appendChild(ht);
    box.appendChild(hidden('answers' + q.qid, 'answers' + q.qid, ''));

    var con = doc.createElement('div');
    con.className = 'answerCon ';
    box.appendChild(con);
    var pad = doc.createElement('div');
    pad.className = 'pad30';
    con.appendChild(pad);

    var tit = doc.createElement('div');
    tit.className = 'tit';
    pad.appendChild(tit);
    var flag = doc.createElement('span');
    flag.className = 'asFlagBtn';
    var lb = text(doc, 'span', '标记', 'lb');
    flag.appendChild(lb);
    tit.appendChild(flag);
    tit.appendChild(text(doc, 'h3', q.typeName + ' （共' + total + '题，' + (100 / total).toFixed(1) + '分）'));
    var numSpan = text(doc, 'span', q.num + '.');
    tit.appendChild(numSpan);
    var scoreSpan = text(doc, 'span', '（' + (100 / total).toFixed(1) + '分）');
    scoreSpan.style.color = '#999';
    tit.appendChild(scoreSpan);
    tit.appendChild(text(doc, 'p', q.stem));

    var rows = [];
    if (q.opts && q.opts.length) {
      var isMulti = isMultiOf(q);
      for (var i = 0; i < q.opts.length; i++) {
        var o = q.opts[i];
        var row = doc.createElement('div');
        row.className = (isMulti ? 'mulChoice ' : '') + 'answerList radioList ';
        row.setAttribute('name', o.L);
        row.appendChild(text(doc, 'span', o.L, 'No'));            // 裸字母，无点号
        var ai = doc.createElement('div');
        ai.className = 'answerInfo';
        var cc = doc.createElement('cc');
        cc.appendChild(text(doc, 'p', o.text));
        ai.appendChild(cc);
        row.appendChild(ai);
        pad.appendChild(row);
        rows.push(row);
      }
      for (var bi = 0; bi < rows.length; bi++) bindRow(rows[bi], rows, q, page);
    } else {
      for (var b = 0; b < (q.blanks || 1); b++) {
        var inp = doc.createElement('input');
        inp.setAttribute('type', 'text');
        inp.className = 'answer-input';
        pad.appendChild(inp);
      }
    }
    return { box: box, rows: rows };

    function bindRow(row, allRows, q, page) {
      // 每个选项各自绑定；页面**不监听 click**（bind=touch 时），
      // 所以 el.click() 派发的 click 事件没有任何监听器 → 选中态不变。
      // 这就是真机上「返回成功但没选中」的最小复刻。
      function fire() { page.toggle(row, allRows, q); }
      if (page.bind === 'click') {
        row.addEventListener('click', fire);
      } else if (page.bind === 'touch') {
        var touching = false;
        row.addEventListener('touchstart', function () { touching = true; });
        row.addEventListener('touchend', function () { if (touching) { touching = false; fire(); } });
      } else if (page.bind === 'both') {
        // touch + click 都认，且**页面自己防重**（真实 H5 的常规写法：
        // touchend 里 preventDefault，或用一个「刚刚处理过」的短标志挡掉合成 click）。
        // 这里用标志模拟；没有这个防重的页面见 both-naive。
        var guard = false;
        row.addEventListener('touchstart', function () {});
        row.addEventListener('touchend', function () {
          guard = true; fire();
          setTimeout(function () { guard = false; }, 0);
        });
        row.addEventListener('click', function () { if (!guard) fire(); });
      } else if (page.bind === 'both-naive') {
        // touch + click 都认、且**不防重**。一次完整的触摸序列
        // （touchstart/touchend + 合成 click）会 toggle 两次 → 等于没选中。
        // ksnTap 正是同时派发 touch 与 click，所以在这种页面上会自己把选中翻回去。
        row.addEventListener('touchstart', function () {});
        row.addEventListener('touchend', fire);
        row.addEventListener('click', fire);
      }
    }
  }

  function buildExam(doc, questions, opts) {
    opts = opts || {};
    var page = {
      doc: doc,
      questions: questions,
      bind: opts.bind || 'touch',
      current: 0,
      _cur: null,
      toggle: function (row, allRows, q) {
        var multi = isMultiOf(q);
        var selectedCls = multi ? 'check_answer_dx' : 'check_answer';
        if (multi) {
          row.classList.toggle(selectedCls);            // 多选：再点一次取消（真机行为）
        } else {
          for (var i = 0; i < allRows.length; i++) allRows[i].classList.remove('check_answer');
          row.classList.add(selectedCls);
        }
      },
      goto: function (i) {
        this.current = i;
        var body = doc.body;
        while (body.children.length) { body.children.pop(); }
        var built = buildQuestion(doc, questions[i], questions.length, this);
        body.appendChild(built.box);
        this._cur = built;
        return built.box;
      },
      box: function (i) {
        return this._cur ? this._cur.box : null;
      },
      rows: function () { return this._cur ? this._cur.rows : []; },
      // 卷面上**真实**选中的字母（只认 DOM 里的选中 class）
      selectedLetters: function () {
        var out = [];
        if (!this._cur) return '';
        for (var i = 0; i < this._cur.rows.length; i++) {
          var r = this._cur.rows[i];
          if (r.classList.contains('check_answer') || r.classList.contains('check_answer_dx')) {
            var no = r.querySelector('.No');
            out.push(no ? no.textContent.trim() : r.getAttribute('name'));
          }
        }
        return out.join('');
      },
      selectedBlanks: function () {
        if (!this._cur) return [];
        var ins = this._cur.box.querySelectorAll('input.answer-input');
        return ins.map(function (el) { return el.value || ''; });
      }
    };
    return page;
  }

  return {
    Dom: Dom, El: El, buildExam: buildExam,
    TouchEvent: TouchEvent, MouseEvent: MouseEvent, Event: Event,
    // 暴露给自检用
    _matchesCompound: matchesCompound
  };
});
