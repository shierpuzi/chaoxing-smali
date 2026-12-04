#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""用报告 §7.1 的选择器去验证 realdom 抓到的真实考试页 HTML。

只读：读 logcat 文本，不碰设备。
"""
import json
import re
import sys

sys.stdout.reconfigure(encoding='utf-8')

LOG = r'work\exam_capture\live_ksn.log'


def load_samples(path):
    out = []
    for ln in open(path, encoding='utf-8', errors='replace').read().splitlines():
        i = ln.find('DUMP {')
        if i < 0:
            continue
        try:
            o = json.loads(ln[i + 5:])
        except Exception:
            continue
        if o.get('kind') == 'realdom' and o.get('data', {}).get('part') == 'sample':
            out.append(o['data']['detail'])
    return out


# ---- 报告 §7.1 的选择器（这里用正则模拟 querySelector）----
RE_BOX = re.compile(r'class="([^"]*answerMain[^"]*)"')          # .answerMain
RE_OPT = re.compile(r'<div class="([A-Za-z]+) answerList[^"]*" name="([A-Ha-h])"')  # .answerList
RE_TYPE = re.compile(r'name="typeName\d+" value="([^"]+)"')     # input[name^=typeName]
RE_QID = re.compile(r'name="questionId"[^>]*value="(\d+)"')


def main():
    htmls = load_samples(LOG)
    print('realdom sample 份数: %d\n' % len(htmls))
    bad = 0
    for h in htmls:
        qid = RE_QID.search(h)
        typ = RE_TYPE.search(h)
        box = RE_BOX.search(h)
        opts = RE_OPT.findall(h)
        ok_box = bool(box)
        ok_type = bool(typ)
        ok_flag = 'asFlagBtn' in h
        # 选择题必须能拿到 >=2 个选项；填空题允许 0
        is_choice = bool(typ) and typ.group(1) in ('单选题', '多选题', '判断题')
        ok_opts = (len(opts) >= 2) if is_choice else True
        if not (ok_box and ok_type and ok_flag and ok_opts):
            bad += 1
        print('qid=%s  题型=%-5s' % (qid.group(1) if qid else '?', typ.group(1) if typ else '?'))
        print('   .answerMain 容器      : %-5s %s'
              % (ok_box, box.group(1) if box else ''))
        print('   input[name^=typeName] : %-5s' % ok_type)
        print('   .asFlagBtn(标记)       : %-5s' % ok_flag)
        print('   .answerList 选项      : %-5s n=%d %s'
              % (ok_opts, len(opts), [l for _, l in opts]))
        print()

    print('=' * 55)
    print('全部 %d 份样本：%s' % (len(htmls), '全部通过' if bad == 0 else '有 %d 份不通过' % bad))
    return 1 if bad else 0


if __name__ == '__main__':
    sys.exit(main())
