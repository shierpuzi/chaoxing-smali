#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""fuzzyAnswerJunk 判据回归测试。

背景：最初用「答案与题干重合度」判断 fuzzy 结果是否相关，
子智能体实测 20 例里误杀 8 例，全是正确答案：
  advertise / serviceClient / 1949年 / TCP / 《齐民要术》 /
  先来先服务 / SYN,SYN-ACK,ACK / 两个或以上进程…
原因：填空题答案是**术语**、题干是**问句**，字面几乎不重合。

现在改成只看答案形状。这个脚本用同一批数据钉住行为，
防止以后又退回到「按重合度判」。
"""
import re
import sys

PASS = []
FAIL = []


def check(name, cond, detail=''):
    if cond:
        PASS.append(name)
        print('  PASS  ' + name + (('  ' + detail) if detail else ''))
    else:
        FAIL.append(name + (('  ' + detail) if detail else ''))
        print('  FAIL  ' + name + (('  ' + detail) if detail else ''))


def fuzzy_answer_junk(vals):
    """复刻 KsnTiku.fuzzyAnswerJunk"""
    if not vals:
        return False
    ans = ' '.join((v or '').strip() for v in vals).strip()
    if not ans:
        return True
    # 含中文 → 放行
    if any('\u4e00' <= c <= '\u9fff' for c in ans):
        return False
    # 单个词但是「连字符拼接的多个英文段」→ 假词（integral-graph-junk）
    # 只看 -，不看 _：std_msgs/String、/chat_data 是标识符，不是拼接短语
    if ' ' not in ans and ans.count('-') >= 2 and len(ans) >= 8:
        return True
    # 多词但每个词只有 1 个字符 → 无意义（要在短答案放行之前）
    if ' ' in ans:
        tw = ans.split()
        if len(tw) >= 4 and all(len(w) <= 1 for w in tw):
            return True
    # 短答案 → 放行
    if len(ans) <= 20:
        return False
    words = ans.split()
    if len(words) > 6:
        return True
    return False


print('=== A) 必须放行的正确答案（子智能体实测被误杀的那 8 例）===')
must_pass = [
    (['advertise'], '填空题术语'),
    (['serviceClient'], '填空题术语'),
    (['1949年'], '年份（含中文）'),
    (['TCP'], '缩写'),
    (['《齐民要术》'], '书名'),
    (['先来先服务'], '中文术语'),
    (['SYN', 'SYN-ACK', 'ACK'], '三段缩写（拼起来带 -）'),
    (['两个或以上进程同一时刻都在使用共享资源'], '中文长句'),
    (['ros::spin()'], '代码片段'),
    (['/chat_data'], '话题名'),
    (['std_msgs/String'], '消息类型'),
    (['10'], '数字'),
    (['A'], '单字母'),
]
for vals, why in must_pass:
    check('放行 %-22s (%s)' % (str(vals), why), not fuzzy_answer_junk(vals),
          'junk=' + str(fuzzy_answer_junk(vals)))

print('\n=== B) 必须拦掉的垃圾串 ===')
must_block = [
    (['integral-graph-junk'], '拼出来的假英文词'),
    (['this-is-a-fake-answer-string'], '假英文串'),
    (['select student studentNo studentName subjectName from student inner join result'],
     '整串 SQL'),
    (['a b c d e f g h'], '无意义多词'),
]
for vals, why in must_block:
    check('拦截 %-30s (%s)' % (str(vals)[:30], why), fuzzy_answer_junk(vals),
          'junk=' + str(fuzzy_answer_junk(vals)))

print('\n=== C) 边界：长英文正常答案不能误杀 ===')
edge_pass = [
    (['Ros::init(argc, argv, "chat_listener")'], '正常代码行'),
    (['The quick brown fox jumps'], '5 个词'),
    (['subscribe'], '单个英文词'),
]
for vals, why in edge_pass:
    check('放行 %-40s (%s)' % (str(vals)[:40], why), not fuzzy_answer_junk(vals),
          'junk=' + str(fuzzy_answer_junk(vals)))

print('\n=== D) 判据里不能出现「与题干重合」 ===')
src = open('D:/text/chaoxing-smali/KSNStudy/src/com/ka/ksn/KsnTiku.java', encoding='utf-8').read()
check('存在 fuzzyAnswerJunk', 'static boolean fuzzyAnswerJunk' in src)
check('已删除 fuzzyAnswerRelated', 'fuzzyAnswerRelated' not in src)
seg_i = src.find('static boolean fuzzyAnswerJunk')
seg_j = src.find('\n    static ', seg_i + 10)
seg = src[seg_i: seg_j if seg_j > 0 else seg_i + 4000]
check('判据不看题干（无 stem 参与）',
      'q.stem' not in seg and 'norm(q.stem' not in seg)
check('fuzzy 请求已带 type', 'fb.put("type", paidType(q))' in src)

print('\n' + '=' * 50)
print('通过 %d / %d' % (len(PASS), len(PASS) + len(FAIL)))
if FAIL:
    print('失败:')
    for f in FAIL:
        print('  - ' + f)
    sys.exit(1)
sys.exit(0)
