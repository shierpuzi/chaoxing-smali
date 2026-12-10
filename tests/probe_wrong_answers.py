#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""用真实错的题探测题库服务端到底返回了什么。

背景：真机实测（diagnostic-20261210-145903）三题填错：
  143. DNS 的主要功能是将____转换为 IP 地址   → 填「MAC」
  144. 应用层的 B/S 模式中，"B"代表____      → 填「陈述教学目标」
  146. FTP 协议使用的控制端口号是____        → 填「21 80」

这个脚本把同样的题干发给 search/exact 与 search/fuzzy，
看服务端返回的 values / ai_generated / answer_status，
判断是「题库给了错答案」还是「我们的校验没拦住」。

用法：
    TIKUHAI_KEYS=卡密 python tests/probe_wrong_answers.py
"""
import json
import os
import urllib.request
import urllib.parse

BASE = 'https://search.tikuhai.com/api/open/v1'
TIMEOUT = 30

CASES = [
    ('143 DNS', 'DNS 的主要功能是将____转换为IP地址。', 'fill'),
    ('144 B/S', '应用层的B/S模式中，“B”代表____。', 'fill'),
    ('146 FTP', 'FTP协议使用的控制端口号是____。', 'fill'),
]


def call(path, body, keys, idx=0):
    url = BASE + '/' + path
    data = json.dumps(body, ensure_ascii=False).encode('utf-8')
    req = urllib.request.Request(url, data=data, method='POST')
    req.add_header('Content-Type', 'application/json')
    req.add_header('X-Consumer-Token', keys[idx])
    try:
        with urllib.request.urlopen(req, timeout=TIMEOUT) as r:
            return r.status, json.loads(r.read().decode('utf-8', 'replace'))
    except urllib.error.HTTPError as e:
        return e.code, {'_http_error': e.read().decode('utf-8', 'replace')[:300]}
    except Exception as e:
        return -1, {'_error': str(e)}


def show(tag, path, body, keys):
    code, resp = call(path, body, keys)
    print('--- %s  [%s] HTTP %s' % (tag, path, code))
    if not isinstance(resp, dict):
        print('    resp:', str(resp)[:200]); return
    if '_error' in resp or '_http_error' in resp:
        print('    ', resp); return
    success = resp.get('success')
    print('    success=%s' % success)
    data = resp.get('data')
    if isinstance(data, dict):
        print('    data.ai_generated=%s  billing=%s'
              % (data.get('ai_generated'), data.get('billing')))
        items = data.get('items') or []
        if items:
            for it in items[:3]:
                ans = it.get('answer') or {}
                print('    item: ai_gen=%s status=%s values=%s'
                      % (it.get('ai_generated'), it.get('answer_status'),
                         ans.get('values')))
        else:
            print('    items 为空（未收录）')
    elif isinstance(data, list):
        print('    data 是列表，共 %d 条' % len(data))
        for it in data[:3]:
            if not isinstance(it, dict):
                continue
            ans = it.get('answer') or {}
            print('    item: ai_gen=%s status=%s values=%s'
                  % (it.get('ai_generated'), it.get('answer_status'),
                     ans.get('values')))
    else:
        print('    data=%r' % (data,))


def main():
    raw = os.environ.get('TIKUHAI_KEYS', '').strip()
    keys = [k.strip() for k in raw.replace('\n', ',').split(',') if k.strip()]
    if not keys:
        print('未设置 TIKUHAI_KEYS，退出（不发送任何请求）')
        print('用法: TIKUHAI_KEYS=你的卡密 python tests/probe_wrong_answers.py')
        return 2

    print('使用卡密: %s...%s（共 %d 张）' % (keys[0][:8], keys[0][-4:], len(keys)))
    for tag, stem, typ in CASES:
        print('\n' + '=' * 70)
        print('%s  题干: %s' % (tag, stem))
        show(tag, 'search/exact', {'stem': stem, 'options': [], 'type': typ}, keys)
        # fuzzy 用题干前 30 字，和 KsnTiku.paidValues 一致
        kw = stem.replace('\n', ' ').strip()[:30].strip()
        print('    fuzzy keyword = %r' % kw)
        show(tag, 'search/fuzzy', {'keyword': kw, 'type': typ}, keys)
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
