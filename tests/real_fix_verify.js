/**
 * 验证修复：把选项的裸 .click() 换成「事件序列点击」后，
 * 页面只认 touchend 的情况下能否选中。
 *
 * 做法：不改源码文件，只在**内存里**把抠出来的 __ksnAutoFill 函数体的
 *   grp.spans[c].click()  →  ksnTap(grp.spans[c])
 *   grp.spans[bi].click() →  ksnTap(grp.spans[bi])
 * 做字符串替换，然后比较「修前 / 修后」在 touchend-only 页面上的结果。
 *
 * ksnTap = 源码 ksnRobustClick 的等价物，但**不点父级**
 * （选项的父级是整题容器，点它会误触；这点在报告里也提了）。
 *
 * 用法: node tests/real_fix_verify.js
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

// 修复补丁：只替换选项点击的三处
function patchBody(body) {
  let out = body;
  out = out.replace(/grp\.spans\[c\]\.click\(\)/g, 'ksnTap(grp.spans[c])');
  out = out.replace(/grp\.spans\[bi\]\.click\(\)/g, 'ksnTap(grp.spans[bi])');
  return out;
}

function buildProbe(value, bindMode, patched) {
  const src = fs.readFileSync(APPJS, 'utf8');
  let body = sliceRaw(src, '\\n\\s*window\\.__ksnAutoFill\\s*=\\s*function\\s*\\(');
  if (patched) body = patchBody(body);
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
  opts.forEach(function(o){ o.className='mulChoice answerList radioList'; });

  var MODE=${JSON.stringify(bindMode)};
  opts.forEach(function(o){
    if(MODE==='click'){ o.addEventListener('click', function(){ o.classList.add('SELECTED'); }); }
    else if(MODE==='touchend'){ o.addEventListener('touchend', function(){ o.classList.add('SELECTED'); }); }
  });

  // 修复用：事件序列点击，**不点父级**
  function ksnTap(el){
    if(!el) return;
    try{
      var rc=el.getBoundingClientRect();
      var cx=rc.left+rc.width/2, cy=rc.top+rc.height/2;
      var mo={bubbles:true,cancelable:true,view:window,button:0,
              clientX:cx,clientY:cy,screenX:cx,screenY:cy,pageX:cx,pageY:cy};
      try{
        el.dispatchEvent(new TouchEvent('touchstart', Object.assign({bubbles:true,cancelable:true,touches:[],targetTouches:[],changedTouches:[]},mo)));
        el.dispatchEvent(new TouchEvent('touchend',   Object.assign({bubbles:true,cancelable:true,changedTouches:[]},mo)));
      }catch(e){}
      el.dispatchEvent(new MouseEvent('mousedown',mo));
      el.dispatchEvent(new MouseEvent('mouseup',mo));
      el.dispatchEvent(new MouseEvent('click',mo));
    }catch(e){}
    try{ el.click(); }catch(e){}
  }

  function setMsg(m){ window.__msgs=(window.__msgs||[]); window.__msgs.push(''+m); }
  function setNativeValue(el,v){ if(el) el.value=v; }
  var ksnLastAnswerValid=false;
  ${parts.join('\n')}
  var AF = ${body};
  var ret;
  try{ ret=AF([{ qid:'q0', value:${JSON.stringify(value)} }]); }catch(e){ ret='THROW:'+e.message; }
  var selected=opts.filter(function(o){return o.classList.contains('SELECTED');})
                   .map(function(o){return o.getAttribute('name');});
  return JSON.stringify({ ret:(typeof ret==='number'?ret:String(ret)), selected:selected });
})()
`;
}

function runOne(file, value, mode, patched) {
  const html = fs.readFileSync(file, 'utf8');
  const script = buildProbe(value, mode, patched);
  const tmp = path.join(ROOT, 'work', 'exam_capture', '_fixverify.html');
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
  const files = fs.readdirSync(REAL).filter(x => x.includes('多选')).sort();
  console.log('对比：裸 .click()（现状） vs ksnTap（修复）\n');
  console.log('样本'.padEnd(26) + '绑定'.padEnd(10) + '修前选中'.padEnd(12) + '修后选中');
  console.log('-'.repeat(72));
  let bad = 0;
  for (const f of files) {
    for (const mode of ['click', 'touchend']) {
      const a = runOne(path.join(REAL, f), 'A', mode, false);
      const b = runOne(path.join(REAL, f), 'A', mode, true);
      const sa = a.selected && a.selected.length ? a.selected.join(',') : '(无)';
      const sb = b.selected && b.selected.length ? b.selected.join(',') : '(无)';
      const fixed = (b.selected && b.selected.length) ? '✔' : '★仍失败';
      if (mode === 'touchend' && !(b.selected && b.selected.length)) bad++;
      console.log(f.padEnd(26) + mode.padEnd(10) + sa.padEnd(12) + sb + ' ' + fixed);
    }
  }
  console.log();
  console.log(bad === 0
    ? '==> 修复有效：改成事件序列点击后，touchend-only 页面也能选中。'
    : '==> 修复无效，还有别的环节没解决。');
}
main();
