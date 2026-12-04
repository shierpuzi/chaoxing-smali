#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把 exam_capture/ 里的所有 dump 汇总成一份可长期观察的报告。

为什么不只看节点最多的那一份：
  考试页是单题翻页的，不同题型的 DOM 完全不同（选择/填空/判断）。
  只看一份会以为「页面里没有选项」，其实只是那一刻停在填空题上。
  这里按「是否出现选项字母 / EditText / 题型标签」给每份 dump 分类，
  再把每一类最完整的样本摊开。

输出 work/exam_capture/REPORT.md
"""
import glob
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
CAP = os.path.join(ROOT, 'work', 'exam_capture')

sys.stdout.reconfigure(encoding='utf-8')


def attr(s, k):
    m = re.search(k + r'="([^"]*)"', s)
    return m.group(1) if m else ''


def nodes_of(xml):
    return re.findall(r'<node[^>]*/?>', xml)


def classify(xml):
    ns = nodes_of(xml)
    texts = [attr(s, 'text') for s in ns]
    joined = '\n'.join(texts)
    letters = [t.strip() for t in texts
               if re.match(r'^[A-H]\s*[.．、:：)）]?\s*(.*)$', t.strip()) and len(t.strip()) <= 60]
    bare = [t for t in texts if re.match(r'^[A-H]$', t.strip())]
    edits = sum(1 for s in ns if 'EditText' in attr(s, 'class'))
    kinds = []
    for k in ('单选题', '多选题', '判断题', '填空题', '简答题'):
        if k in joined:
            kinds.append(k)
    return dict(n=len(ns), letters=letters, bare=bare, edits=edits,
                kinds=kinds, texts=texts, ns=ns)


def dump_block(tag, xml, info):
    out = []
    out.append('\n### %s  (%d 节点, 题型=%s, EditText=%d, 裸字母=%d)'
               % (tag, info['n'], '|'.join(info['kinds']) or '?',
                  info['edits'], len(info['bare'])))
    out.append('')
    out.append('```')
    for s in info['ns']:
        cl = attr(s, 'class')
        tx = attr(s, 'text').strip()
        cd = attr(s, 'content-desc').strip()
        bd = attr(s, 'bounds')
        rid = attr(s, 'resource-id')
        clk = attr(s, 'clickable')
        label = tx or cd
        short = cl.replace('android.widget.', '').replace('android.view.', '')
        if label:
            out.append('%-16s %-26s click=%-5s %s' % (short, bd, clk, label[:80]))
        elif rid and not rid.startswith('android:'):
            out.append('%-16s %-26s click=%-5s id=%s' % (short, bd, clk, rid))
        else:
            out.append('%-16s %-26s click=%s' % (short, bd, clk))
    out.append('```')
    return '\n'.join(out)


def main():
    fs = sorted(glob.glob(os.path.join(CAP, 'dump_*.xml')))
    if not fs:
        print('没有 dump')
        return 1

    infos = []
    for f in fs:
        xml = open(f, encoding='utf-8').read()
        infos.append((os.path.basename(f), xml, classify(xml)))

    md = ['# 真实考试页抓取报告', '',
          '来源：`tools/capture_exam.py` 在真机 <真机序列号> 上对考试页连续 dump。',
          '抓取时间：见文件名（HHMMSS）。',
          '共 **%d** 份快照。' % len(fs), '',
          '## 为什么要留多份', '',
          '考试页是**单题翻页**的，不同题型的 DOM 结构差别很大。',
          '只看一份会误判成「页面里根本没有选项」，其实那只是当时停在填空/判断题上。',
          '所以这里按题型分类，每类取最完整的一份摊开。', '']

    # 总览
    md.append('## 快照总览\n')
    md.append('| 文件 | 节点 | 题型 | EditText | 裸字母 | 含选项文本 |')
    md.append('|---|---|---|---|---|---|')
    for name, xml, info in infos:
        md.append('| %s | %d | %s | %d | %d | %d |'
                  % (name, info['n'], '|'.join(info['kinds']) or '-',
                     info['edits'], len(info['bare']), len(info['letters'])))

    # 分类样本
    md.append('\n## 分类样本\n')
    buckets = {}
    for name, xml, info in infos:
        key = '|'.join(info['kinds']) or 'unknown'
        if info['edits'] >= 2:
            key += '+多输入框'
        elif info['edits'] == 1:
            key += '+单输入框'
        if len(info['bare']) >= 2:
            key += '+裸字母选项'
        if key not in buckets or info['n'] > buckets[key][2]['n']:
            buckets[key] = (name, xml, info)

    for key in sorted(buckets):
        name, xml, info = buckets[key]
        md.append(dump_block('%s  ← %s' % (key, name), xml, info))

    # 关键结论
    any_bare = [i for _, _, i in infos if i['bare']]
    any_orichoice = [x for _, x, _ in infos if 'orichoice' in x]
    md.append('\n## 关键结论\n')
    md.append('- 出现过「裸字母（文本恰好是 A/B/C/D）」的快照：**%d** 份' % len(any_bare))
    md.append('- 出现过 `orichoice` 属性的快照：**%d** 份' % len(any_orichoice))
    md.append('- 题型标签（单选/多选/判断/填空/简答）出现在：%s'
              % ('多个快照' if any(i['kinds'] for _, _, i in infos) else '无'))
    md.append('')
    md.append('> uiautomator **看不到 HTML 的 class 名**，只能看到渲染后的原生节点。')
    md.append('> 所以本报告能回答「结构关系」，不能回答「私有 class 叫什么」。')

    p = os.path.join(CAP, 'REPORT.md')
    open(p, 'w', encoding='utf-8').write('\n'.join(md))
    print('已写 %s（%d 份快照）' % (p, len(fs)))

    print('\n分类统计:')
    for key in sorted(buckets):
        name, xml, info = buckets[key]
        print('  %-28s %d 节点  ← %s' % (key, info['n'], name))
    return 0


if __name__ == '__main__':
    sys.exit(main())
