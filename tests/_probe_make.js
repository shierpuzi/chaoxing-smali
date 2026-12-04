'use strict';
const fs = require('fs');
const t = fs.readFileSync(__dirname + '/exam_fix_test.js', 'utf8');
const cut = t.indexOf('// ================================================================ 开始');
const head = t.slice(0, cut);
const probe = head + `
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
`;
fs.writeFileSync(__dirname + '/_probe_run.js', probe, 'utf8');
