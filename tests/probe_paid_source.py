#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""付费题库真实响应探针。

用途：核对 `search.tikuhai.com` 的实际返回结构，验证下面几条判断是否成立：

  1. `items[0].options[].is_correct` 是否可靠（比 answer.values 更结构化）
  2. `ai_generated=true` 是否等于「答案错」——实测结论是**不等于**，
     这个卡密对选择题很难给出 false，但答案往往是准的
  3. 未收录题是否返回空 data（而不是硬编一个答案）

卡密只从环境变量读：

    Windows:  $env:TIKUHAI_KEYS='卡1,卡2'; python tests\\probe_paid_source.py
    Linux:    TIKUHAI_KEYS='卡1,卡2' python tests/probe_paid_source.py

没有卡密会直接退出，不会发出任何请求。
"""
import json
import os
import sys
import urllib.error
import urllib.request

BASE = 'https://search.tikuhai.com/api/open/v1/'

# 覆盖：题库收录题 / AI 现编题 / 未收录题
CASES = [
    ('题库收录（预期 ai_generated=false）',
     '中国现存最早的一部完整的农书是',
     ['《齐民要术》', '《农政全书》', '《天工开物》', '《本草纲目》'],
     'single_choice'),
    ('AI 现编（预期答案仍正确，用来验证不能一刀切拒收）',
     'PPT中将关联分为三类，下列不属于该分类的是',
     ['简单关联', '时序关联', '因果关联', '随机关联'],
     'single_choice'),
    ('常识题（预期 ai_generated=true）',
     '1+1=',
     ['1', '2', '3', '4'],
     'single_choice'),
    ('未收录（预期 data 为空对象，不应硬编答案）',
     '一定不存在的题目ZZZQQQ99999',
     ['A', 'B'],
     'single_choice'),
]


def call(stem, options, qtype, key, timeout=25):
    body = json.dumps({'stem': stem, 'options': options, 'type': qtype},
                      ensure_ascii=False).encode('utf-8')
    req = urllib.request.Request(
        BASE + 'search/exact', data=body, method='POST',
        headers={'Content-Type': 'application/json', 'X-Consumer-Token': key})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.loads(r.read().decode('utf-8', 'ignore'))


def show(title, stem, options, qtype, key):
    print('=' * 72)
    print(title)
    print('题干:', stem)
    try:
        r = call(stem, options, qtype, key)
    except urllib.error.HTTPError as e:
        print('  HTTP %s: %s' % (e.code, e.read().decode('utf-8', 'ignore')[:200]))
        return
    except Exception as e:
        print('  请求失败:', e)
        return

    if not r.get('success'):
        print('  success=false:', r)
        return

    d = r.get('data') or {}
    meta = r.get('meta') or {}
    print('  ai_generated =', d.get('ai_generated'))
    print('  billing =', meta.get('billing_result'), '| 剩余额度 =', meta.get('credit_remaining'))

    items = d.get('items') or []
    if not items:
        print('  items 为空 → 未收录（正确：没有硬编答案）')
        return

    it = items[0]
    ans = it.get('answer') or {}
    print('  answer.values =', ans.get('values'))

    marked = [(o.get('text'), o.get('is_correct')) for o in (it.get('options') or [])]
    correct = [t for t, c in marked if c]
    print('  options[].is_correct 标出的正确项 =', correct)
    print('  全部选项 =', marked)

    # 一致性检查：answer.values 与 is_correct 标出的项是否指向同一个选项
    vals = ans.get('values') or []
    if vals and correct:
        agree = any(v in correct or any(str(v) in str(c) or str(c) in str(v) for c in correct)
                    for v in vals)
        print('  两种来源是否一致:', '一致' if agree else '不一致（以 is_correct 为准）')


def main():
    keys = [k.strip() for k in os.environ.get('TIKUHAI_KEYS', '').split(',') if k.strip()]
    if not keys:
        print('未设置 TIKUHAI_KEYS，退出（不发送任何请求）。')
        print('用法: TIKUHAI_KEYS=你的卡密 python tests/probe_paid_source.py')
        return 2
    key = keys[0]
    print('使用卡密: %s...%s（共 %d 张）' % (key[:8], key[-4:], len(keys)))
    for title, stem, opts, qtype in CASES:
        show(title, stem, opts, qtype, key)
        print()
    return 0


if __name__ == '__main__':
    sys.exit(main())
