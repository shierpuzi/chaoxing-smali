#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""KsnTiku 端到端功能测试。

不是「能不能编译」，而是真的把 KsnTiku 的**匹配算法**（答案原文 → 选项字母）
原样实现一遍，喂真实题库响应，检查：
  1. 免费库命中 → 能不能拿到字母
  2. 付费库 ai_generated=false 的答案 → 能不能拿到字母
  3. ai_generated=true → 必须被拒收（返回 None，交模型兜底）
  4. 答案对不上任何选项 → 必须返回 None（宁可不选，绝不瞎选）
  5. paidBase 各种端点写法 → 拼出来的 URL 必须一致且正确

Java 侧 _norm / similarity / matchOptions 的语义在这里 1:1 复刻。
"""
import json
import os
import re
import sys
import unicodedata
import urllib.request

# 卡密只能从环境变量读，绝不写进仓库：
#   Windows:  $env:TIKUHAI_KEYS='卡1,卡2' ; python tests\test_tiku.py
#   Linux:    TIKUHAI_KEYS='卡1,卡2' python tests/test_tiku.py
# 没设就跳过所有需要付费库的用例（免费库与纯算法用例仍会跑）。
PAID_KEYS = [k.strip() for k in os.environ.get('TIKUHAI_KEYS', '').split(',') if k.strip()]
PAID_KEY = PAID_KEYS[0] if PAID_KEYS else ''
PAID_BASE = 'https://search.tikuhai.com/api/open/v1/'
FREE = 'https://cx.icodef.com/wyn-nb?v=4'

PASS, FAIL = [], []


def check(name, cond, detail=''):
    (PASS if cond else FAIL).append(name)
    print(('  PASS ' if cond else '  FAIL ') + name + (('  ' + detail) if detail else ''))


# ---------------- Java 侧算法复刻 ----------------

def norm(s):
    """对齐 KsnTiku/JAVA 的归一：去空白标点、去 A. 前缀、小写、img 只留 src。"""
    if not s:
        return ''
    t = str(s)
    import re
    t = re.sub(r'<img\s+src=["\']?([^"\'>\s]+).*?>', r'\1', t, flags=re.I)
    t = re.sub(r'<[^>]+>', '', t)
    t = re.sub(r'&[a-z]+;', '', t, flags=re.I)
    t = re.sub(r'^\s*[a-zA-Z]\s*[.．、:：\])]\s*', '', t)
    t = re.sub(r'[\s\u00a0]+', '', t)
    t = re.sub(r'[,.，。、：；？！"\'“”‘’「」【】《》（）()\[\]{}<>]', '', t)
    return t.lower()


def lev(a, b):
    if a == b:
        return 0
    prev = list(range(len(b) + 1))
    for i, ca in enumerate(a, 1):
        cur = [i]
        for j, cb in enumerate(b, 1):
            cur.append(min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (ca != cb)))
        prev = cur
    return prev[-1]


def similarity(l, r):
    if not l or not r:
        return 0
    if l == r:
        return 100
    return round((1 - lev(l, r) / max(len(l), len(r))) * 100)


JUDGE_TRUE = ('对', '正确', '是', '√', 't', 'true', 'right', 'a')
JUDGE_FALSE = ('错', '错误', '否', '×', 'x', 'f', 'false', 'wrong', 'b')


def match_options(values, opts, threshold=85):
    """values: 题库答案片段; opts: [{'L':'A','T':'选项文字'}] → 'A'/'AC'/None"""
    if not values or not opts:
        return None
    letters = set()
    for v in values:
        if v is None:
            continue
        if isinstance(v, bool):
            want = JUDGE_TRUE if v else JUDGE_FALSE
            for o in opts:
                n = norm(o['T'])
                if n in want:
                    letters.add(o['L'])
                    break
            continue
        v = str(v).strip()
        if not v:
            continue
        # 1) 直接是字母
        import re
        if re.fullmatch(r'[A-Ha-h]{1,8}', v):
            for ch in v.upper():
                if ch in [o['L'] for o in opts]:
                    letters.add(ch)
            continue
        nv = norm(v)
        # 2) 判断题真值
        if nv in JUDGE_TRUE:
            for o in opts:
                if norm(o['T']) in JUDGE_TRUE:
                    letters.add(o['L'])
                    break
            continue
        if nv in JUDGE_FALSE:
            for o in opts:
                if norm(o['T']) in JUDGE_FALSE:
                    letters.add(o['L'])
                    break
            continue
        # 3) 正文比对 + 相似度
        best, best_sc = None, -1
        for o in opts:
            no = norm(o['T'])
            if no == nv:
                best, best_sc = o, 100
                break
            sc = similarity(no, nv)
            if sc > best_sc:
                best, best_sc = o, sc
        if best is not None and best_sc >= threshold:
            letters.add(best['L'])
    return ''.join(sorted(letters)) if letters else None


# ---------------- HTTP ----------------

def free_call(stem):
    import urllib.parse
    data = urllib.parse.urlencode({'question': stem}).encode()
    req = urllib.request.Request(FREE, data=data, method='POST',
                                 headers={'Content-Type': 'application/x-www-form-urlencoded;charset=UTF-8'})
    env = json.loads(urllib.request.urlopen(req, timeout=25).read().decode('utf-8', 'ignore'))
    if env.get('code') != 1:
        return None
    return [x.strip() for x in str(env.get('data') or '').split('#') if x.strip()]


def paid_call(path, payload):
    if not PAID_KEY:
        raise RuntimeError('TIKUHAI_KEYS 未设置（付费库用例已跳过）')
    req = urllib.request.Request(PAID_BASE + path,
                                 data=json.dumps(payload, ensure_ascii=False).encode(),
                                 method='POST',
                                 headers={'Content-Type': 'application/json',
                                          'X-Consumer-Token': PAID_KEY})
    return json.loads(urllib.request.urlopen(req, timeout=25).read().decode('utf-8', 'ignore'))


def paid_solve(stem, opts, qtype, allow_ai=False):
    """复刻 KsnTiku.paidValues 的判定：ai_generated 拒收 → None"""
    r = paid_call('search/exact', {'stem': stem, 'options': opts, 'type': qtype})
    if not r.get('success'):
        return None, 'api_fail'
    d = r.get('data') or {}
    if not d.get('items'):
        return None, 'miss'
    if d.get('ai_generated') and not allow_ai:
        return None, 'rejected_ai'
    vals = (d['items'][0].get('answer') or {}).get('values')
    return vals, 'hit'


def main():
    print('\n=== 1) paidBase 端点拼接 ===')
    for given, want in [
        ('', 'https://search.tikuhai.com/api/open/v1/'),
        ('search.tikuhai.com', 'https://search.tikuhai.com/api/open/v1/'),
        ('https://search.tikuhai.com/api/open/v1', 'https://search.tikuhai.com/api/open/v1/'),
        ('https://search.tikuhai.com/api/open/v1/', 'https://search.tikuhai.com/api/open/v1/'),
        ('https://search.tikuhai.com', 'https://search.tikuhai.com/api/open/v1/'),
    ]:
        # 复刻修好之后的 paidBase
        b = (given or '').strip() or 'search.tikuhai.com'
        if not b.startswith('http://') and not b.startswith('https://'):
            b = 'https://' + b
        while b.endswith('/'):
            b = b[:-1]
        scheme = b.find('://')
        frm = 0 if scheme < 0 else scheme + 3
        if b.find('/', frm) < 0:
            b += '/api/open/v1'
        if not b.endswith('/'):
            b += '/'
        check('paidBase(%r)' % given, b == want, b)

    print('\n=== 2) 免费库 ===')
    stem = '中华人民共和国成立于哪一年'
    opts = [{'L': 'A', 'T': '1945年'}, {'L': 'B', 'T': '1949年'},
            {'L': 'C', 'T': '1978年'}, {'L': 'D', 'T': '2000年'}]
    vals = free_call(stem)
    check('免费库有响应', vals is not None, str(vals))
    if vals:
        letter = match_options(vals, opts)
        check('免费库答案映射到字母', letter == 'B', 'vals=%s → %s' % (vals, letter))

    print('\n=== 3) 付费库 authoritative 命中 ===')
    if not PAID_KEY:
        print('  跳过（未设置 TIKUHAI_KEYS）')
    else:
        r = paid_call('search/exact', {'stem': '中国现存最早的一部完整的农书是',
                                       'options': ['《齐民要术》', '《农政全书》', '《天工开物》', '《本草纲目》'],
                                       'type': 'single_choice'})
        d = r.get('data') or {}
        ai = d.get('ai_generated')
        check('题库收录题 ai_generated=False', ai is False, 'ai=%s' % ai)
        if d.get('items'):
            vals = d['items'][0]['answer']['values']
            opts2 = [{'L': 'A', 'T': '《齐民要术》'}, {'L': 'B', 'T': '《农政全书》'},
                     {'L': 'C', 'T': '《天工开物》'}, {'L': 'D', 'T': '《本草纲目》'}]
            letter = match_options(vals, opts2)
            check('题库原文 → 选项字母', letter == 'A', 'vals=%s → %s' % (vals, letter))

    print('\n=== 4) ai_generated=true 必须拒收 ===')
    if not PAID_KEY:
        print('  跳过（未设置 TIKUHAI_KEYS）')
    else:
        vals, why = paid_solve('1949年中华人民共和国成立', ['对', '错'], 'true_false')
        check('AI 答案被拒收', vals is None and why == 'rejected_ai', why)

    print('\n=== 5) 答案对不上选项 → 宁可不选 ===')
    # 题库说答案是「积分图」，但选项里没有类似内容 → 必须 None
    opts3 = [{'L': 'A', 'T': '完全不相干的甲'}, {'L': 'B', 'T': '完全不相干的乙'}]
    letter = match_options(['积分图'], opts3)
    check('低于阈值不瞎选', letter is None, str(letter))
    # 但相似度够高要能命中
    opts4 = [{'L': 'A', 'T': '积分图'}, {'L': 'B', 'T': '微分图'}]
    letter = match_options(['积分图'], opts4)
    check('完全一致能命中', letter == 'A', str(letter))

    print('\n=== 6) 判断题/多选题 ===')
    check('bool true → 对', match_options([True], [{'L': 'A', 'T': '对'}, {'L': 'B', 'T': '错'}]) == 'A')
    check('bool false → 错', match_options([False], [{'L': 'A', 'T': '对'}, {'L': 'B', 'T': '错'}]) == 'B')
    check('"正确" → 对', match_options(['正确'], [{'L': 'A', 'T': '对'}, {'L': 'B', 'T': '错'}]) == 'A')
    check('多选 AC', match_options(['A', 'C'], [{'L': 'A', 'T': 'x'}, {'L': 'B', 'T': 'y'}, {'L': 'C', 'T': 'z'}]) == 'AC')
    check('多选原文两段',
          match_options(['甲项', '丙项'], [{'L': 'A', 'T': '甲项'}, {'L': 'B', 'T': '乙项'}, {'L': 'C', 'T': '丙项'}]) == 'AC')

    print('\n=== 7) 未收录题 → 不返回假答案 ===')
    if not PAID_KEY:
        print('  跳过（未设置 TIKUHAI_KEYS）')
    else:
        vals, why = paid_solve('一定不存在的题目ZZZQQQ99999', ['A', 'B'], 'single_choice')
        check('未收录返回 miss', vals is None and why == 'miss', why)

    print('\n=== 8) 源码策略：ai_generated 一律弃用（防回退）===')
    # 这条不联网，直接读 KsnTiku.java 检查实现。
    # 用户明确要求：标记为 AI 的答案不用，交自己的模型重答。
    # 以前实现是"ai 也收，只校验题型"，被人改回去过，这里钉住。
    src_path = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
                            'KSNStudy', 'src', 'com', 'ka', 'ksn', 'KsnTiku.java')
    ksrc = open(src_path, encoding='utf-8').read()
    check('exact 里有 ai 弃用分支', 'ai_generated=true → 弃用' in ksrc,
          '找不到注释标记')
    check('ai 为真时 return null', re.search(
        r'if\s*\(\s*ai\s*\)\s*\{[^}]*return\s+null\s*;', ksrc) is not None,
        '没找到 if(ai){...return null;}')
    # 确认没有"ai 也收"的老注释残留
    check('不再有"不再仅因 ai_generated 拒收"的老逻辑',
          '不再仅因 ai_generated 拒收' not in ksrc)

    print('\n=== 9) 付费库不可用时不许跳过模型（防回退）===')
    # 用户明确要求：免费库即使全命中，只要付费库不可用（无卡密/熔断），
    # 模型也必须参与。以前是 hits==blocks.length 就直接 return，模型不跑。
    agnes_path = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
                              'KSNStudy', 'src', 'com', 'ka', 'ksn', 'KsnAgnes.java')
    asrc = open(agnes_path, encoding='utf-8').read()
    check('存在 paidAvailable 判定调用', 'KsnTiku.paidAvailable(x)' in asrc)
    check('合并分支覆盖 !paidOk', re.search(r'if\s*\(\s*hits\s*<\s*blocks\.length\s*\|\|\s*!\s*paidOk\s*\)', asrc) is not None)
    check('付费库不可用时模型优先',
          'paidOk ? tv : mv' in asrc)
    # 旧行为必须消失：全命中无条件跳过模型。
    # 注意：这里的日志措辞是「历史措辞」，KSNStudy 的界面空格清理（P1）之后
    # 源文件里的文案已不含汉字间空格；因此本守卫对空白宽容，只钉住语义
    # （「题库全命中 … 跳过模型」这条 Log.i 不能出现在合并分支的 return 之后）。
    old_wording = re.search(
        r'\}\s*\n\s*Log\.i\("KSN-AGNES",\s*"题\s*库\s*全\s*命\s*中\s*"'
        r'\s*\+\s*blocks\.length\s*\+\s*"\s*题,\s*跳\s*过\s*模\s*型\s*"\)', asrc)
    check('不再无条件"全命中跳过模型"', old_wording is None,
          (old_wording.group(0)[:60] if old_wording else ''))

    tiku_path = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
                             'KSNStudy', 'src', 'com', 'ka', 'ksn', 'KsnTiku.java')
    tsrc = open(tiku_path, encoding='utf-8').read()
    check('KsnTiku 提供 paidAvailable', 'public static boolean paidAvailable' in tsrc)
    check('paidAvailable 检查卡密非空', 'keyPool(cfg.tikuKeys).isEmpty()' in tsrc)

    print('\n=== 10) extract() 不能把模型答案打碎（防回退）===')
    # 旧实现手写扫引号：int k=resp.indexOf('"',j+1) —— content 里全是 \" 转义引号，
    # k 落在转义引号上，答案被截成 "{\\"。选择题纯字母碰巧能过，填空必碎。
    agnes2 = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
                          'KSNStudy', 'src', 'com', 'ka', 'ksn', 'KsnAgnes.java')
    a2 = open(agnes2, encoding='utf-8').read()
    check('extract 用 org.json 解析', 'new JSONObject(resp)' in a2)
    # 只查「代码行」里还有没有裸 indexOf 取收尾引号（注释里引用旧写法不算）
    bad_k = [ln for ln in a2.splitlines()
             if 'int k=resp.indexOf' in ln and not ln.strip().startswith('*')
             and not ln.strip().startswith('//')]
    check('extract 不再用裸 indexOf 取收尾引号', len(bad_k) == 0, str(bad_k[:1]))
    check('extract 兜底处理转义引号', '未转义的收尾引号' in a2)

    print('\n=== 11) 多空填空分隔符必须是换行 ===')
    tiku2 = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
                         'KSNStudy', 'src', 'com', 'ka', 'ksn', 'KsnTiku.java')
    t2 = open(tiku2, encoding='utf-8').read()
    check("shape 多值用换行拼", "sb.append('\\n')" in t2)
    # 只检查 shape() 里有没有用空格拼多空答案。
    # 注意 parseBlock 里拼「选项正文跨行」用的是空格（那是对的），不能一起算。
    shape_seg = ''
    _si = t2.find('static String shape(')
    if _si >= 0:
        _sj = t2.find('\n    static ', _si + 10)
        shape_seg = t2[_si: _sj if _sj > 0 else _si + 3000]
    bad_sp = [ln for ln in shape_seg.splitlines()
              if "sb.append(' ')" in ln and not ln.strip().startswith('//')]
    check('shape 不再用空格拼多值', len(bad_sp) == 0, str(bad_sp[:1]))

    print('\n=== 12) fuzzy 命中要挡垃圾，但不能误杀填空题答案 ===')
    # 最初用「答案与题干重合度」判相关，子智能体实测 20 例误杀 8 例，
    # 全是正确答案（advertise / TCP / 1949年 / 《齐民要术》…）：
    # 填空题答案是术语、题干是问句，字面本就不重合。
    # 现在只按答案形状判垃圾，详见 tests/test_fuzzy_junk.py（24 例全覆盖）。
    check('存在 fuzzyAnswerJunk', 'static boolean fuzzyAnswerJunk' in t2)
    check('已删除按题干重合的旧判据', 'fuzzyAnswerRelated' not in t2)
    check('fuzzy 循环里调用了 junk 判定', 'fuzzyAnswerJunk(vals)' in t2)
    check('fuzzy 请求带 type（从源头提高准确率）',
          'fb.put("type", paidType(q))' in t2)

    print('\n' + '=' * 50)
    print('通过 %d / %d' % (len(PASS), len(PASS) + len(FAIL)))
    if FAIL:
        print('失败:')
        for f in FAIL:
            print('  - ' + f)
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main())
