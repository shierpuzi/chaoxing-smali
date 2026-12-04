/**
 * 内部状态探针：为什么 __ksnAutoFill 在真实考试页上「返回>0 却没点选项」。
 *
 * 用法: node tests/real_click_diag.js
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

function main() {
  const f = fs.readdirSync(REAL).filter(x => x.includes('多选')).sort()[0];
  const src = fs.readFileSync(APPJS, 'utf8');
  const parts = [
    sliceVar(src, 'QBOX_SEL'),
    sliceRaw(src, '\\n\\s*function\\s+qtype\\s*\\('),
    sliceRaw(src, '\\n\\s*function\\s+qOptionElsByStructure\\s*\\('),
    sliceRaw(src, '\\n\\s*function\\s+qOptionEls\\s*\\('),
    sliceRaw(src, '\\n\\s*function\\s+qOptionLetter\\s*\\('),
    sliceRaw(src, '\\n\\s*function\\s+qOptionText\\s*\\('),
  ];
  const probe = `
(function(){
  var document=window.document;
  ${parts.join('\n')}
  var out={};
  out.QBOX_SEL_type = Array.isArray(QBOX_SEL) ? 'array' : typeof QBOX_SEL;
  var boxes=document.querySelectorAll(QBOX_SEL);
  out.boxes = boxes.length;
  out.boxIsAnswerMain = boxes.length? (boxes[0].className||'') : null;
  if(boxes.length){
    out.opts_on_box = qOptionEls(boxes[0]).length;
  }
  var am=document.querySelector('.answerMain');
  out.opts_on_answerMain = am? qOptionEls(am).length : -1;
  out.structural = am? qOptionElsByStructure(am).length : -1;
  // 输入框数量（决定会不会走填空分支）
  var BOX_SEL='input[type=text],input:not([type]),textarea,[contenteditable="true"],'+
              '.edui-textarea,.edui-body-container,[class*=answer-input],[class*=fill],[class*=blank],[class*=kong]';
  out.textboxes_all = document.querySelectorAll(BOX_SEL).length;
  out.textboxes_visible = Array.prototype.slice.call(document.querySelectorAll(BOX_SEL))
      .filter(function(b){return (b.offsetWidth>0||b.offsetHeight>0);}).length;
  return JSON.stringify(out);
})()
`;
  const html = fs.readFileSync(path.join(REAL, f), 'utf8');
  const tmp = path.join(ROOT, 'work', 'exam_capture', '_diag.html');
  fs.writeFileSync(tmp, html.replace('</body>',
    '<script>window.__R=' + JSON.stringify(probe) +
    ';document.title="PROBE::"+encodeURIComponent(eval(window.__R));</script></body>'), 'utf8');
  const out = execFileSync(CHROME, ['--headless=new', '--disable-gpu', '--no-sandbox',
    '--virtual-time-budget=3000', '--dump-dom', 'file:///' + tmp.replace(/\\/g, '/')],
    { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'], timeout: 60000 });
  const m = out.match(/PROBE::([^<]+)</);
  console.log('文件: ' + f);
  console.log(JSON.stringify(JSON.parse(decodeURIComponent(m[1].replace(/[\u0000-\u001f]/g, ''))), null, 2));
}
main();
