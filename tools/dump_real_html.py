#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把 realdom 抓到的真实考试页 HTML 落成独立文件，供 DOM 级测试使用。

只读：解析 work/exam_capture/live_ksn.log，不改设备。
"""
import json
import os
import re
import sys

sys.stdout.reconfigure(encoding='utf-8')

LOG = r'work\exam_capture\live_ksn.log'
OUTDIR = r'work\exam_capture\real'


def main():
    os.makedirs(OUTDIR, exist_ok=True)
    made = []
    for ln in open(LOG, encoding='utf-8', errors='replace').read().splitlines():
        i = ln.find('DUMP {')
        if i < 0:
            continue
        try:
            o = json.loads(ln[i + 5:])
        except Exception:
            continue
        if o.get('kind') != 'realdom' or o.get('data', {}).get('part') != 'sample':
            continue
        h = o['data']['detail']
        qid = re.search(r'name="questionId"[^>]*value="(\d+)"', h)
        typ = re.search(r'name="typeName\d+" value="([^"]+)"', h)
        if not qid:
            continue
        name = '%s_%s.html' % (qid.group(1), typ.group(1) if typ else 'unknown')
        p = os.path.join(OUTDIR, name)
        with open(p, 'w', encoding='utf-8') as f:
            f.write('<!DOCTYPE html><html><head><meta charset="utf-8"></head><body>\n')
            f.write(h)
            f.write('\n</body></html>\n')
        made.append((name, len(h), typ.group(1) if typ else '?'))
    print('落盘 %d 份真实考试页 HTML → %s' % (len(made), OUTDIR))
    for n, sz, t in made:
        print('  %-28s %5d  bytes  %s' % (n, sz, t))


if __name__ == '__main__':
    main()
