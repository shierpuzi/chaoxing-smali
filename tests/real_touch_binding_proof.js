/**
 * 结论性验证：当前源码的选项点击，在「页面只认 touch」时是否点得动。
 *
 * 背景：源码里
 *   - L1640 ksnRobustClick() 注释自己写「单一 .click() 点不动」，会派发
 *     touchstart/touchend/mousedown/mouseup/click + 父级兜底；
 *   - 但选项点击仍是裸 .click()：
 *       L1028 grp.spans[c].click()
 *       L1049 grp.spans[bi].click()
 *       L1165 opts[k].click()
 *
 * 本测试**直接抠出源码里的 __ksnAutoFill**（含真实 _isChecked / _lettersOf /
 * _ansUsableForChoice / _pickAnswerFor），在真实考试页 DOM 上跑，
 * 只把页面的选项绑定改成移动端常见的「只认 touchend」，
 * 看看到底能不能选中。
 *
 * 用法: node tests/real_touch_binding_proof.js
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

function buildProbe(value, bindMode) {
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
  var opts=Array.prototype.slice.call(document.querySelectorAll('.answerList'));
  // 清掉测试文件里可能预置的 class
  opts.forEach(function(o){ o.className='mulChoice answerList radioList'; });

  // 模拟页面的选中逻辑：只有收到指定事件才加 SELECTED
  var MODE = ${JSON.stringify(bindMode)};
  opts.forEach(function(o){
    if(MODE==='click'){ o.addEventListener('click', function(){ o.classList.add('SELECTED'); }); }
    else if(MODE==='touchend'){ o.addEventListener('touchend', function(){ o.classList.add('SELECTED'); }); }
  });

  function setMsg(m){ window.__msgs=(window.__msgs||[]); window.__msgs.push(''+m); }
  function setNativeValue(el,v){ if(el) el.value=v; }
  var ksnLastAnswerValid=false;
  ${parts.join('\n')}
  var AF = ${body};
  var ret;
  try{ ret = AF([{ qid:'q0', value:${JSON.stringify(value)} }]); }catch(e){ ret='THROW:'+e.message; }

  var selected = opts.filter(function(o){ return o.classList.contains('SELECTED'); })
                     .map(function(o){ return o.getAttribute('name'); });
  return JSON.stringify({
    mode: MODE,
    ret: (typeof ret==='number'?ret:String(ret)),
    selected: selected,
    msg: (window.__msgs||[]).slice(-2)
  });
})()
`;
}

function runOne(file, value, mode) {
  const html = fs.readFileSync(file, 'utf8');
  const script = buildProbe(value, mode);
  const tmp = path.join(ROOT, 'work', 'exam_capture', '_touchproof.html');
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
  const f = fs.readdirSync(REAL).filter(x => x.includes('多选')).sort()[1];
  console.log('样本: ' + f + '   答案 value="A"\n');
  console.log('页面绑定      __ksnAutoFill返回   实际选中   结论');
  console.log('-'.repeat(62));
  let touchBroken = false;
  for (const mode of ['click', 'touchend']) {
    const r = runOne(path.join(REAL, f), 'A', mode);
    if (r.err) { console.log(mode + ' ERROR ' + r.err); continue; }
    const ok = r.selected.length > 0;
    if (mode === 'touchend' && !ok) touchBroken = true;
    console.log(mode.padEnd(14) +
      String(r.ret).padEnd(20) +
      (r.selected.length ? r.selected.join(',') : '(无)').padEnd(11) +
      (ok ? '选中成功' : '★ 没选中'));
  }
  console.log();
  if (touchBroken) {
    console.log('==> 复现：页面只认 touchend 时，当前源码的裸 .click() 点不动选项。');
    console.log('    返回>0 但一个都没选中 —— 与真机「日志说填了、卷面没选」一致。');
  } else {
    console.log('==> 两种绑定下都选中了（touch 不是原因）');
  }
}
main();
