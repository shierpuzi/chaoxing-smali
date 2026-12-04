/**
 * 定位真实考试页上「选择题/多选题仍不自动选」的剩余嫌疑。
 *
 * 前提（已用真实 HTML + 源码原函数验证）：
 *   qOptionEls / qOptionLetter / _lettersOf / _ansUsableForChoice / _pickAnswerFor
 *   在真题 HTML 上全部正确，字母 A–F 都能点中。
 *   => 失败点不在「识别」，而在「识别之后的其它环节」。
 *
 * 本探针验证两个具体且可复现的隐患：
 *   H1 答案文本歧义：选项 A 的正文恰好是 "C"（真实数据 886116857 就是这样）。
 *      若后端返回的是**文字** "C" 而不是字母，_isChecked/_ansUsableForChoice
 *      会把它当成选项 A 的正文 → 点 A，而正确答案是 C 选项。
 *   H2 选项正文与字母混读：qOptionText 对 A 返回 "C"，
 *      会让「按文字匹配」的路径把字母答案误判。
 *
 * 用法: node tests/real_ambiguity_probe.js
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
  const start = src.indexOf('{', m.index + m[0].length - 1);
  const head = src.slice(m.index, start);
  const lines = src.slice(start).split('\n');
  const buf = [];
  let depth = 0;
  for (const line of lines) {
    buf.push(line);
    const bare = line.replace(/'(\\.|[^'\\])*'/g, "''")
                     .replace(/"(\\.|[^"\\])*"/g, '""')
                     .replace(/\/[^\/\n]*\//g, '//');
    for (const ch of bare) { if (ch === '{') depth++; else if (ch === '}') depth--; }
    if (depth <= 0) break;
  }
  return head + buf.join('\n');
}
function sliceVar(src, name) {
  const m = new RegExp('\\n\\s*var\\s+' + name + '\\s*=', 'g').exec(src);
  if (!m) throw new Error('no var ' + name);
  const i = src.indexOf('[', m.index);
  let depth = 0;
  for (let j = i; j < src.length; j++) {
    if (src[j] === '[') depth++;
    else if (src[j] === ']') { depth--; if (depth === 0) return src.slice(m.index, j + 1) + '.join(",");'; }
  }
  throw new Error('unbalanced var ' + name);
}

function buildProbe(value, qid) {
  const src = fs.readFileSync(APPJS, 'utf8');
  const body = sliceRaw(src, '\\n\\s*window\\.__ksnAutoFill\\s*=\\s*function\\s*\\(');
  const parts = [
    sliceVar(src, 'QBOX_SEL'),
    sliceRaw(src, '\\n\\s*function\\s+qtype\\s*\\('),
    sliceRaw(src, '\\n\\s*function\\s+qOptionElsByStructure\\s*\\('),
    sliceRaw(src, '\\n\\s*function\\s+qOptionEls\\s*\\('),
    sliceRaw(src, '\\n\\s*function\\s+qOptionLetter\\s*\\('),
    sliceRaw(src, '\\n\\s*function\\s+qOptionText\\s*\\('),
  ];
  return `
(function(){
  var document=window.document;
  var clicked=[];
  var proto=HTMLElement.prototype, orig=proto.click;
  proto.click=function(){ clicked.push((this.getAttribute&&this.getAttribute('name')||'?') + '=' + (this.textContent||'').replace(/\\s+/g,' ').trim().slice(0,20)); };
  function setMsg(m){ window.__msgs=(window.__msgs||[]); window.__msgs.push(''+m); }
  function setNativeValue(el,v){ if(el) el.value=v; }
  var ksnLastAnswerValid=false;
  ${parts.join('\n')}
  var AF = ${body};
  var out={};
  // 先看 qOptionText 对每个选项返回什么
  var am=document.querySelector('.answerMain');
  out.optionTexts = am ? qOptionEls(am).map(function(e){ return { letter:qOptionLetter(e), text:(qOptionText(e)||'') }; }) : [];
  var ret;
  try{ ret = AF([{ qid:${JSON.stringify(qid)}, value:${JSON.stringify(value)} }]); }
  catch(e){ ret='THROW:'+e.message; }
  proto.click=orig;
  out.ret=(typeof ret==='number'?ret:String(ret));
  out.clicked=clicked;
  out.msgs=(window.__msgs||[]).slice(-3);
  return JSON.stringify(out);
})()
`;
}

function runOne(file, value, qid) {
  const html = fs.readFileSync(file, 'utf8');
  const script = buildProbe(value, qid);
  const tmp = path.join(ROOT, 'work', 'exam_capture', '_amb.html');
  fs.writeFileSync(tmp, html.replace('</body>',
    '<script>try{document.title="PROBE::"+encodeURIComponent(eval(' + JSON.stringify(script) +
    '));}catch(e){document.title="PROBE::"+encodeURIComponent(JSON.stringify({err:String(e).slice(0,200)}));}</script></body>'), 'utf8');
  const out = execFileSync(CHROME, ['--headless=new', '--disable-gpu', '--no-sandbox',
    '--virtual-time-budget=3000', '--dump-dom', 'file:///' + tmp.replace(/\\/g, '/')],
    { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'], timeout: 60000 });
  const m = out.match(/PROBE::([^<]+)</);
  if (!m) return { err: 'no result' };
  try { return JSON.parse(decodeURIComponent(m[1].replace(/[\u0000-\u001f]/g, ''))); }
  catch (e) { return { err: e.message.slice(0, 90) }; }
}

function main() {
  const f = '886116857_多选题.html';   // 选项A正文恰好是 "C"，选项B是 "C++"
  console.log('样本: ' + f + '  （A="C", B="C++", C="java", D="python"）\n');
  for (const v of ['A', 'AC', 'C', 'BCD']) {
    const r = runOne(path.join(REAL, f), v, 'q0');
    console.log('答案 value = ' + JSON.stringify(v));
    if (r.err) { console.log('  ERROR ' + r.err); continue; }
    console.log('  qOptionText = ' + JSON.stringify(r.optionTexts));
    console.log('  返回=' + r.ret + '  点击=[' + r.clicked.join(', ') + ']');
    if (r.msgs && r.msgs.length) console.log('  msg=' + r.msgs.join(' | '));
    console.log();
  }
}
main();
