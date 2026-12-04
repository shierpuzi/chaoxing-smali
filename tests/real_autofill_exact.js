/**
 * 用**真实的** _lettersOf / _ansUsableForChoice / _pickAnswerFor 跑真实考试页 HTML。
 *
 * 为什么重做：之前的 real_click_probe.js 给 _lettersOf 写了简化桩，
 * 掩盖了真实实现里的行为。这里把 __ksnAutoFill 整个函数体抠出来，
 * 只替换它真正依赖的外部符号，内部私有函数全部用源码原件。
 *
 * 用法: node tests/real_autofill_exact.js
 */
'use strict';
const fs = require('fs');
const path = require('path');
const { execFileSync } = require('child_process');

const ROOT = path.resolve(__dirname, '..');
const REAL = path.join(ROOT, 'work', 'exam_capture', 'real');
const APPJS = path.join(ROOT, 'KSNStudy', 'src', 'assets', 'app.js');
const CHROME = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe';

function sliceRaw(src, startRe, openCh) {
  const m = new RegExp(startRe, 'g').exec(src);
  if (!m) throw new Error('not found: ' + startRe);
  // 按缩进找函数结尾：源码里顶层函数以两个空格缩进，
  // 结尾是「两个空格 + }」且其后不是逗号/else。
  // 比裸花括号计数可靠 —— 函数体里含正则/字符串里的 { }。
  const start = src.indexOf('{', m.index + m[0].length - 1);
  const head = src.slice(m.index, start);          // 含 "window.__ksnAutoFill=function(answers)"
  const lines = src.slice(start).split('\n');
  let buf = [];
  let depth = 0;
  for (const line of lines) {
    buf.push(line);
    // 粗略跳过字符串/正则里的括号：统计时先剥掉引号内容
    const bare = line.replace(/'(\\.|[^'\\])*'/g, "''")
                     .replace(/"(\\.|[^"\\])*"/g, '""')
                     .replace(/\/[^\/\n]*\//g, '//');
    for (const ch of bare) {
      if (ch === '{') depth++;
      else if (ch === '}') depth--;
    }
    if (depth <= 0) break;
  }
  return head + buf.join('\n');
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

function buildProbe(answerValue, qid) {
  const src = fs.readFileSync(APPJS, 'utf8');
  const body = sliceRaw(src, '\\n\\s*window\\.__ksnAutoFill\\s*=\\s*function\\s*\\(');
  // 只提供 __ksnAutoFill 用到的外部符号：QBOX_SEL / qtype / qOptionEls / qOptionLetter / qOptionText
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
  var document = window.document;
  var clicked=[];
  var proto = HTMLElement.prototype, orig = proto.click;
  proto.click = function(){ clicked.push((this.className||'')+' :: '+(this.textContent||'').replace(/\\s+/g,' ').trim().slice(0,24)); };
  // 只桩掉真正的外部依赖
  function setMsg(m){ window.__msgs=(window.__msgs||[]); window.__msgs.push(''+m); }
  function setNativeValue(el,v){ if(el){ el.value=v; } }
  var ksnLastAnswerValid=false;
  ${parts.join('\n')}
  var AF = ${body};
  var ret;
  try{ ret = AF([{ qid:${JSON.stringify(qid)}, value:${JSON.stringify(answerValue)} }]); }
  catch(e){ ret='THROW:'+e.message; }
  proto.click = orig;
  return JSON.stringify({ ret: (typeof ret==='number'?ret:String(ret)), clicked: clicked,
                          msgs: (window.__msgs||[]).slice(-4) });
})()
`;
}

function runOne(file, answer, qid) {
  const html = fs.readFileSync(file, 'utf8');
  const script = buildProbe(answer, qid);
  const tmp = path.join(ROOT, 'work', 'exam_capture', '_exact.html');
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
  const files = fs.readdirSync(REAL).filter(f => f.includes('多选')).sort();
  const cases = [['A', 'q0'], ['AC', 'q0'], ['BCD', 'q0']];
  for (const f of files) {
    for (const [ans, qid] of cases) {
      const r = runOne(path.join(REAL, f), ans, qid);
      console.log('=== ' + f + '  value="' + ans + '"  qid=' + qid + ' ===');
      if (r.err) { console.log('  ERROR ' + r.err); continue; }
      console.log('  返回=' + r.ret + '  点击=' + r.clicked.length);
      r.clicked.forEach(c => console.log('     ' + c));
      if (r.msgs && r.msgs.length) console.log('  msgs: ' + r.msgs.join(' | '));
    }
    console.log();
  }
}
main();
