/**
 * 诊断：为什么真实考试页「源码已是新版、真机仍不自动选」。
 *
 * 已验证（tests/real_click_probe.js）：在**真实 HTML** 上，
 *   新版 qOptionEls/qOptionLetter 能正确拿到 .answerList 的 A–F，
 *   __ksnAutoFill 也确实对目标选项调用了 .click()。
 *
 * 所以失败点不在「识别」，而在「识别之后」。本探针逐项排查：
 *   1) _optionGroups() 到底分出了几组（分组数量错 → 答案对不上 → 静默跳过）
 *   2) _pickAnswerFor() 在「1 组 vs 1 答案」时会不会返回 null
 *   3) _qtypeOf() 判成什么（judge 分支会走另一套，可能整题丢掉）
 *   4) _ansUsableForChoice() 是否把合法字母判为不可用
 *   5) _isChecked() 是否误判「已选中」→ 一个都不点
 *   6) 点击目标是不是 .answerList 本身（该不该点内层）
 *
 * 用法: node tests/real_group_diag.js
 */
'use strict';
const fs = require('fs');
const path = require('path');
const { execFileSync } = require('child_process');

const ROOT = path.resolve(__dirname, '..');
const REAL = path.join(ROOT, 'work', 'exam_capture', 'real');
const APPJS = path.join(ROOT, 'KSNStudy', 'src', 'assets', 'app.js');
const CHROME = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe';

function sliceRaw(src, startRe) {
  const m = new RegExp(startRe, 'g').exec(src);
  if (!m) throw new Error('not found: ' + startRe);
  let i = src.indexOf('{', m.index + m[0].length - 1);
  let depth = 0;
  for (let j = i; j < src.length; j++) {
    if (src[j] === '{') depth++;
    else if (src[j] === '}') { depth--; if (depth === 0) return src.slice(m.index, j + 1); }
  }
  throw new Error('unbalanced: ' + startRe);
}
function sliceVar(src, name) {
  const m = new RegExp('\\n\\s*var\\s+' + name + '\\s*=', 'g').exec(src);
  if (!m) throw new Error('no var ' + name);
  let i = src.indexOf('[', m.index);
  let depth = 0;
  for (let j = i; j < src.length; j++) {
    if (src[j] === '[') depth++;
    else if (src[j] === ']') { depth--; if (depth === 0) return src.slice(m.index, j + 1) + '.join(",");'; }
  }
  throw new Error('unbalanced var ' + name);
}

function buildProbe(answerValue) {
  const src = fs.readFileSync(APPJS, 'utf8');
  const parts = [
    sliceVar(src, 'QBOX_SEL'),
    sliceRaw(src, '\\n\\s*function\\s+qtype\\s*\\('),
    sliceRaw(src, '\\n\\s*function\\s+qOptionElsByStructure\\s*\\('),
    sliceRaw(src, '\\n\\s*function\\s+qOptionEls\\s*\\('),
    sliceRaw(src, '\\n\\s*function\\s+qOptionLetter\\s*\\('),
    sliceRaw(src, '\\n\\s*function\\s+qOptionText\\s*\\('),
    sliceRaw(src, '\\n\\s*window\\.__ksnAutoFill\\s*=\\s*function\\s*\\('),
  ];
  const stub = `
    var ksnLastAnswerValid=false;
    function setMsg(){}
    function setNativeValue(el,v){ if(el){ el.value=v; } }
    function _lettersOf(a){ var v=''+(a&&a.value||''); var o=[]; v=v.toUpperCase();
      for(var i=0;i<v.length;i++){ if(v[i]>='A'&&v[i]<='H'&&o.indexOf(v[i])<0) o.push(v[i]); } return o; }
    function _boolOf(a){ var v=''+(a==null?'':a).trim();
      if(/^(对|正确|是|√|✓|true|t)$/i.test(v)) return true;
      if(/^(错|错误|否|×|✗|✘|false|f)$/i.test(v)) return false; return null; }
  `;
  return `
(function(){
  var document = window.document;
  var clicked=[];
  var proto = HTMLElement.prototype, orig = proto.click;
  proto.click = function(){ clicked.push((this.className||'')+' :: '+(this.textContent||'').replace(/\\s+/g,' ').trim().slice(0,25)); };
  ${stub}
  ${parts.join('\n')}
  // __ksnAutoFill 内部的 _optionGroups 等是闭包内的私有函数，
  // 这里用同样的 QBOX_SEL/qOptionEls 手工重建一份等价信息用于诊断。
  var am = document.querySelector('.answerMain');
  var boxes = Array.prototype.slice.call(document.querySelectorAll(QBOX_SEL));
  var diag = {
    hasAnswerMain: !!am,
    qboxSel_hits: boxes.length,
    qboxSel_first_cls: boxes.length ? boxes[0].className : null,
    qtype_of_container: am ? qtype(am.getAttribute && am.getAttribute('data-type'), am) : null,
    typeName_value: (function(){ var i=am&&am.querySelector('input[name^="typeName"]'); return i?i.value:null; })(),
    opts: [],
    inputs_visible: Array.prototype.slice.call(document.querySelectorAll('input[type=text],input:not([type]),textarea,[contenteditable="true"]')).filter(function(b){return b.offsetWidth>0||b.offsetHeight>0;}).length
  };
  if (am) {
    qOptionEls(am).forEach(function(e){
      diag.opts.push({ letter: qOptionLetter(e), text: (qOptionText(e)||'').slice(0,20),
                       cls: e.className, name: e.getAttribute && e.getAttribute('name') });
    });
  }
  var n = window.__ksnAutoFill([{ qid:'0', value: ${JSON.stringify(answerValue)} }]);
  proto.click = orig;
  diag.returned = (typeof n==='number'? n : String(n));
  diag.clicked = clicked;
  return JSON.stringify(diag);
})()
`;
}

function main() {
  const files = fs.readdirSync(REAL).filter(f => f.includes('多选')).sort();
  for (const f of files) {
    const html = fs.readFileSync(path.join(REAL, f), 'utf8');
    const script = buildProbe('A');
    const tmp = path.join(ROOT, 'work', 'exam_capture', '_diag2.html');
    fs.writeFileSync(tmp, html.replace('</body>',
      '<script>window.__R=' + JSON.stringify(script) +
      ';document.title="PROBE::"+encodeURIComponent(eval(window.__R));</script></body>'), 'utf8');
    const out = execFileSync(CHROME, ['--headless=new', '--disable-gpu', '--no-sandbox',
      '--virtual-time-budget=3000', '--dump-dom', 'file:///' + tmp.replace(/\\/g, '/')],
      { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'], timeout: 60000 });
    const m = out.match(/PROBE::([^<]+)</);
    console.log('=== ' + f + ' ===');
    if (!m) { console.log('  无结果'); continue; }
    try {
      const d = JSON.parse(decodeURIComponent(m[1].replace(/[\u0000-\u001f]/g, '')));
      console.log(JSON.stringify(d, null, 2));
    } catch (e) { console.log('  parse err: ' + e.message.slice(0, 80)); }
    console.log();
  }
}
main();
