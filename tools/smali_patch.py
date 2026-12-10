#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""学习通 7.0.6 · smali 补丁器（可复现 / 幂等 / 自带校验）。

对 baksmali 出来的 smali 目录做「声明式」改写。四种动作：

  insert_after          某条指令之后插入几行（锚点必须唯一）
  insert_before_ret     方法内唯一的 return-void 之前插入几行
  insert_at_body_start  方法体开头插入几行（注解/参数块之后）
  replace_body          保留方法头（.method/.registers/.param/.annotation），方法体整体换掉
  replace_text          方法范围内的精确替换

去重标记统一是 `# KSN-PATCH`，二次运行自动跳过，可用 --revert 从 .orig 还原。

用法：
    python tools/smali_patch.py --root work/smali --check    # 只校验，不写盘
    python tools/smali_patch.py --root work/smali            # 打补丁
    python tools/smali_patch.py --root work/smali --revert   # 还原
    python tools/smali_patch.py --root work/smali --only B1-snapshot
"""
import argparse
import os
import re
import sys

MARK = '# KSN-PATCH'


# ---------------------------------------------------------------- 基础工具

def read(p):
    with open(p, 'r', encoding='utf-8', newline='') as f:
        return f.read()


def write(p, s):
    with open(p, 'w', encoding='utf-8', newline='') as f:
        f.write(s)


EOL = r'\r?\n'


def method_span(text, sig):
    """返回 (start, end)：`.method` 行首 ~ `.end method` 行尾。sig 必须全文唯一。

    注意：baksmali 输出是 CRLF，所以行尾锚点必须容忍 \\r。
    """
    hits = [m.start() for m in
            re.finditer('^' + re.escape(sig) + r'\r?$', text, re.M)]
    if len(hits) != 1:
        raise SystemExit('锚点命中 %d 次（要求 1）：%s' % (len(hits), sig))
    start = hits[0]
    m = re.compile(EOL + r'\.end method').search(text, start)
    if not m:
        raise SystemExit('.end method 未找到：%s' % sig)
    return start, m.end()


def split_head_body(method_text):
    """把方法文本拆成 (head, body, tail)。

    head  = .method 行 + .registers/.locals + 紧随其后的 .param/.annotation 块
    body  = 指令区
    tail  = '.end method'

    `.param` 里可以嵌 `.annotation`，两者都用 depth 计；`.end param` 与
    `.end annotation` 同样都减 1，所以嵌套是自洽的。
    """
    lines = method_text.split('\n')
    lines = [l[:-1] if l.endswith('\r') else l for l in lines]
    if not lines[0].lstrip().startswith('.method'):
        raise SystemExit('首行不是 .method：%r' % lines[0])
    i = 1
    while i < len(lines) and not re.match(r'\s*\.(registers|locals)\s', lines[i]):
        i += 1
    if i >= len(lines):
        raise SystemExit('.registers/.locals 未找到')
    i += 1
    depth = 0
    while i < len(lines):
        s = lines[i].strip()
        if depth == 0:
            if s == '':
                # 空行：继续往后找注解块。不能在这里 break —— 方法上可能有
                # 多段注解（MethodParameters 后面还跟着 @Subscribe），
                # 提前停会把后面那段留在 body 里、被 replace_body 一起丢掉。
                i += 1
                continue
            if s.startswith('.param') or s.startswith('.annotation'):
                depth += 1
                i += 1
                continue
            break
        if s.startswith('.end param') or s.startswith('.end annotation'):
            depth -= 1
        i += 1
    j = len(lines) - 1
    while j > i and lines[j].strip() != '.end method':
        j -= 1
    head_lines = lines[:i]
    while head_lines and not head_lines[-1].strip():
        head_lines.pop()
    return '\n'.join(head_lines), '\n'.join(lines[i:j]), '\n'.join(lines[j:])


def asm(ins, indent='    '):
    """把指令列表渲染成 smali 文本（空行不带缩进）。"""
    return '\n'.join((indent + x) if x else '' for x in ins)


def eol_of(text):
    """沿用文件原本的换行风格：CRLF 文件插 CRLF。"""
    return '\r\n' if '\r\n' in text else '\n'


def render(text, ins, header_lines=()):
    s = asm(ins)
    e = eol_of(text)
    if e != '\n':
        s = s.replace('\n', e)
    return s


# ---------------------------------------------------------------- 补丁表

KSN_ATTACH = 'Lcom/ka/ksn/KsnAttach;'
KSN_INJECT = 'Lcom/ka/ksn/KsnInject;'
KSN_APP = 'Lcom/ka/ksn/KsnApp;'
KSN_CONFIG = 'Lcom/ka/ksn/KsnConfig;'


def guard_ins(method_ret='V', tag=''):
    """生成「考试脱控受开关控制」的前置判断。

    用法：把原来 `mode='replace_body', ins=['return-void']` 的补丁
    改成 `mode='insert_at_body_start', ins=guard_ins()`，
    并在方法末尾保持原有逻辑不动。

    生成逻辑（无返回值方法）：
        invoke-static {}, Lcom/ka/ksn/KsnConfig;->examGuardOn()Z
        move-result v0            # 用一个临时寄存器
        if-eqz v0, :ksn_guard_skip
        return-void               # 开关开 → 提前返回（= 原来的脱控效果）
        :ksn_guard_skip
        # 开关关 → 落到原方法体，照常执行原生逻辑

    注意：这里用 v0，要求方法至少 `.registers` 容得下一个临时寄存器。
    B 组那几个 execute 方法实测都是 .registers 5（locals=4+params），够用。
    如果某个方法寄存器吃紧，用 highReg=True 改成借 p 寄存器。
    """
    #
    # ⚠ 标签名必须**按补丁唯一**：smali 的标签作用域是**整个文件**，不是方法。
    #   hy5$a.smali 里 B5a(K) 和 B5b(P) 是两个方法，若都用 `:ksn_guard_skip`，
    #   汇编直接报 "There is already a label with that name"（实测踩过）。
    #   所以用补丁 id 生成 `:ksn_guard_<id>`。
    lbl = ':ksn_guard_' + re.sub(r'[^A-Za-z0-9_]', '_', tag) if tag else ':ksn_guard_skip'
    if method_ret == 'V':
        return [
            'invoke-static {}, %s->examGuardOn()Z' % KSN_CONFIG,
            'move-result v0',
            'if-eqz v0, %s' % lbl,
            'return-void',
            lbl,
        ]
    return []


# 需要「开关控制」的 B 组补丁：把 replace_body 换成条件跳过。
# 其余 B 组（B2b/B5a/B5b 等无独立入口的）保持原样，它们随 examGuard 一起走
# —— 因为它们的触发路径本身已被上游 execute 的开关挡住。
GUARDABLE = {
    'B1-snapshot': 'V',
    'B2a-lifecycle-exec': 'V',
    'B3-topview': 'V',
    'B4-screen-monitor': 'V',
    'B6-ime-lockdown': 'V',
    'B7-face-collect': 'V',
}

PATCHES = [

    # ======== A · KSN 注入点（沿用原仓库思路：在 onCreate 里直接插 invoke-static） ========

    dict(id='A0-app-boot',
         group='A', file='classes8/com/chaoxing/mobile/AppApplication.smali',
         mode='insert_before_ret',
         sig='.method public onCreate()V',
         ins=['invoke-static {p0}, %s->boot(Landroid/app/Application;)V' % KSN_APP],
         why='进程级入口：早期上下文 + 配置播种 + 跳过引导 + 常驻服务'),

    dict(id='A1-main-tab',
         group='A', file='classes10/com/chaoxing/mobile/main/ui/MainTabActivity.smali',
         mode='insert_before_ret',
         sig='.method public onCreate(Landroid/os/Bundle;)V',
         ins=['invoke-static {p0}, %s->attach(Landroid/app/Activity;)V' % KSN_ATTACH],
         why='首页：液态玻璃底栏 + 拉起常驻服务'),

    dict(id='A2-app-setting',
         group='A', file='classes10/com/chaoxing/mobile/main/branch/AppSettingActivity.smali',
         mode='insert_before_ret',
         sig='.method public onCreate(Landroid/os/Bundle;)V',
         ins=['invoke-static {p0}, %s->hookSettings(Landroid/app/Activity;)V' % KSN_ATTACH],
         why='设置页（我→设置）：挂 KSN 入口'),

    dict(id='A3-general-settings',
         group='A', file='classes11/com/chaoxing/study/mine/GeneralSettingsActivity.smali',
         mode='insert_before_ret',
         sig='.method public onCreate(Landroid/os/Bundle;)V',
         ins=['invoke-static {p0}, %s->hookSettings(Landroid/app/Activity;)V' % KSN_ATTACH],
         why='设置页（第二个入口）'),

    dict(id='A4-settings-activity',
         group='A', file='classes10/com/chaoxing/mobile/settings/SettingsActivity.smali',
         mode='insert_before_ret',
         sig='.method public onCreate(Landroid/os/Bundle;)V',
         ins=['invoke-static {p0}, %s->hookSettings(Landroid/app/Activity;)V' % KSN_ATTACH],
         why='设置页（第三个入口）；locals=0，只用 p0'),

    dict(id='A5-about-fragment',
         group='A', file='classes11/com/chaoxing/mobile/settings/about/AboutFragment.smali',
         mode='insert_after',
         sig='.method public onViewCreated(Landroid/view/View;Landroid/os/Bundle;)V',
         anchor='invoke-super {p0, p1, p2}, Landroidx/fragment/app/Fragment;->onViewCreated(Landroid/view/View;Landroid/os/Bundle;)V',
         ins=['invoke-static {p1}, %s->hookAboutView(Landroid/view/View;)V' % KSN_ATTACH],
         why='关于页 KSN 更新面板。紧跟 invoke-super：此时 p1 还是 View'),

    dict(id='A6-webapp-activity',
         group='A', file='classes11/com/chaoxing/mobile/webapp/ui/WebAppViewerActivity.smali',
         mode='insert_before_ret',
         sig='.method public onCreate(Landroid/os/Bundle;)V',
         ins=['invoke-static {p0}, %s->start(Landroid/content/Context;)V' % KSN_INJECT],
         why='H5 容器（考试/作业/随堂）：注入答题引擎。子类 WebAppCommonViewer 一并覆盖'),

    # ======== B · 考试脱控（让 App 忽略监考指令） ========

    dict(id='B1-snapshot',
         group='B', file='classes11/xsg.smali',
         mode='insert_at_body_start',
         sig='.method public execute(Ljava/lang/String;)V',
         ins=guard_ins('V','B1-snapshot'),
         why='CLIENT_SNAPSHOT（小窗/快照/抓拍）→ 清空，不再上报'),

    dict(id='B2a-lifecycle-exec',
         group='B', file='classes11/rej.smali',
         mode='insert_at_body_start',
         sig='.method public execute(Ljava/lang/String;)V',
         ins=guard_ins('V','B2a-lifecycle-exec'),
         why='CLIENT_WEB_LIFECYCLE.execute → 不再写 enabled 开关'),

    dict(id='B2b-lifecycle-changed',
         group='B', file='classes11/rej.smali',
         mode='insert_at_body_start',
         sig='.method public onChanged(Laij;)V',
         ins=guard_ins('V','B2b-lifecycle-changed'),
         why='CLIENT_WEB_LIFECYCLE.onChanged → 切屏/息屏事件不再上报（此路不读 enabled）'),

    dict(id='B3-topview',
         group='B', file='classes11/bij.smali',
         mode='insert_at_body_start',
         sig='.method public execute(Ljava/lang/String;)V',
         ins=guard_ins('V','B3-topview'),
         why='CLIENT_MONITOR_TOP_VIEW（悬浮窗检测）→ 清空'),

    dict(id='B4-screen-monitor',
         group='B', file='classes11/mrf.smali',
         mode='insert_at_body_start',
         sig='.method public execute(Ljava/lang/String;)V',
         ins=guard_ins('V','B4-screen-monitor'),
         why='CLIENT_SCREEN_MONITOR（考试定时截屏取证）→ 清空，采样器不会启动'),

    dict(id='B5a-appswitch-fg',
         group='B', file='classes9/hy5$a.smali',
         mode='insert_at_body_start',
         sig='.method public K(Landroid/app/Activity;)V',
         ins=guard_ins('V','B5a-appswitch-fg'),
         why='回前台：不再写 onAppForeground 取证日志、不再重启采样计时器'),

    dict(id='B5b-appswitch-bg',
         group='B', file='classes9/hy5$a.smali',
         mode='insert_at_body_start',
         sig='.method public P(Landroid/app/Activity;)V',
         ins=guard_ins('V','B5b-appswitch-bg'),
         why='切后台：不再写 onAppBackground（切屏判定的核心证据）'),

    dict(id='B6-ime-lockdown',
         group='B', file='classes11/lr2.smali',
         mode='insert_at_body_start',
         sig='.method public execute(Ljava/lang/String;)V',
         ins=guard_ins('V','B6-ime-lockdown'),
         why='CLIENT_LIMIT_KEYBOARD.execute → 清空。k 只在本方法里被写，'
             '清空后 W()/T()/X() 全部不会被激活（receiver 空转）'),

    dict(id='B7-face-collect',
         group='B', file='classes11/ky5.smali',
         mode='insert_at_body_start',
         sig='.method public execute(Ljava/lang/String;)V',
         ins=guard_ins('V','B7-face-collect'),
         why='CLIENT_FACE_COLLECTION（考试人脸抓拍）→ 清空'),

    # ======== C · qcxs 7.0.6 指南里的参考修复，逐条在本 build 落地 ========

    dict(id='C1-update',
         group='C', file='classes11/opi.smali',
         mode='insert_after',
         sig='.method public static synthetic a(Lopi;Landroidx/fragment/app/FragmentActivity;Lcom/chaoxing/android/cxhttp/ResponseData;)V',
         anchor='invoke-virtual {p0, p2}, Lopi;->f(Lcom/chaoxing/mobile/settings/about/model/VersionInfo;)V',
         ins=['return-void'],
         why='更新响应：先跑证书更新 f()，之后直接返回，四种更新提示全不弹'),

    dict(id='C2-splash-ad',
         group='C', file='classes8/com/chaoxing/mobile/activity/SplashViewModel.smali',
         mode='replace_body',
         sig='.method public a(Landroid/app/Activity;)Lcom/chaoxing/mobile/activity/Ad;',
         ins=['# 返回 null → 启动页走 App 自带的「无广告」分支',
              'const/4 v0, 0x0', '',
              'return-object v0'],
         why='开屏广告：取不到 Ad 就不展示'),

    dict(id='C3-ignore-kickoff',
         group='C', file='classes9/ce2.smali',
         mode='replace_body',
         sig='.method public final N1(Ljava/lang/String;)V',
         ins=['return-void'],
         why='「账号在其它设备登录」→ 不再弹提示 / 自动切登录页'),

    dict(id='C4-default-courses',
         group='C', file='classes9/com/chaoxing/mobile/course/viewmodel/CourseListViewModel.smali',
         mode='replace_text',
         sig='.method public constructor <init>(Landroid/app/Application;)V',
         old='const/4 p1, 0x1',
         new='const/4 p1, 0x2',
         why='课程页默认分页 1(我教的课) → 2(我学的课)'),

    dict(id='C5a-can-speed',
         group='C', file='classes11/com/chaoxing/mobile/player/course/CourseVideoPlayer.smali',
         mode='replace_body',
         sig='.method public setCanSpeed(Z)V',
         ins=['# 倍速闸门恒开：服务端下发 false 也忽略',
              'const/4 p1, 0x1', '',
              'iput-boolean p1, p0, Lcom/chaoxing/mobile/player/course/CourseVideoPlayer;->l3:Z'],
         expect=['const/4 p1, 0x1'],
         why='倍速闸门 l3 恒 true'),

    dict(id='C5b-can-trace-after',
         group='C', file='classes11/com/chaoxing/mobile/player/course/CourseVideoPlayer.smali',
         mode='replace_body',
         sig='.method public setCanTraceAfter(Z)V',
         ins=['# 快进闸门恒开：服务端下发 false 也忽略',
              'const/4 p1, 0x1', '',
              'iput-boolean p1, p0, Lcom/chaoxing/mobile/player/course/CourseVideoPlayer;->i3:Z'],
         expect=['const/4 p1, 0x1'],
         why='快进闸门 i3 恒 true'),

    dict(id='C5c-rollback',
         group='C', file='classes11/com/chaoxing/mobile/player/course/model/CourseDotRes.smali',
         mode='replace_body',
         sig='.method public isRollbackStatus()Z',
         ins=['# 恒 false：服务端无法把已看的进度回滚',
              'const/4 p0, 0x0', '',
              'return p0'],
         expect=['return p0'],
         why='isRollbackStatus 恒 false'),

    dict(id='C6-device-flag',
         group='C', file='classes11/zu4.smali',
         mode='insert_at_body_start',
         sig='.method public final J(Ljava/lang/String;)V',
         ins=['# 设备标识随机化：每次签到都像新设备（一机多签）',
              'invoke-static {}, Ljava/util/UUID;->randomUUID()Ljava/util/UUID;', '',
              'move-result-object p1', '',
              'invoke-virtual {p1}, Ljava/util/UUID;->toString()Ljava/lang/String;', '',
              'move-result-object p1'],
         why='CLIENT_DEVICE_FLAG：真实设备号换成随机 UUID'),
]


# ---------------------------------------------------------------- 动作

def do_insert_after(text, p):
    start, end = method_span(text, p['sig'])
    method = text[start:end]
    hits = [m.start() for m in re.finditer(re.escape(p['anchor']), method)]
    if len(hits) != 1:
        raise SystemExit('anchor 命中 %d 次（要求 1）' % len(hits))
    pos = start + hits[0] + len(p['anchor'])
    e = eol_of(text)
    payload = (e + e + '    ' + MARK + ' · ' + p['id'] + e + render(text, p['ins']))
    return text[:pos] + payload + text[pos:]


def do_insert_before_ret(text, p):
    start, end = method_span(text, p['sig'])
    method = text[start:end]
    rets = [m.start() for m in
            re.finditer(r'\r?\n([ \t]*)return-void[ \t]*(?=\r?\n)', method)]
    if len(rets) != 1:
        raise SystemExit('return-void 命中 %d 次（要求 1）' % len(rets))
    pos = start + rets[0]
    while text[pos] in '\r\n':
        pos += 1
    e = eol_of(text)
    payload = ('    ' + MARK + ' · ' + p['id'] + e + render(text, p['ins']) + e + e)
    return text[:pos] + payload + text[pos:]


def do_insert_at_body_start(text, p):
    start, end = method_span(text, p['sig'])
    head, body, tail = split_head_body(text[start:end])
    e = eol_of(text)
    body = body.rstrip('\n')
    # 幂等标记必须带 id：主循环用 (MARK + ' · ' + id) 判断「是否已应用」，
    # 只写裸 MARK 会让 insert_at_body_start 的补丁**每次都被重复插入**
    # （实测 hy5$a 的 B5a/B5b 各被插两次 → 同名标签冲突 → 汇编失败）。
    new = (head + e + e + '    ' + MARK + ' · ' + p['id'] + e + render(text, p['ins']) + e
           + e + body + e + tail)
    return text[:start] + new + text[end:]


def do_replace_body(text, p):
    start, end = method_span(text, p['sig'])
    head, body, tail = split_head_body(text[start:end])
    e = eol_of(text)
    new = (head + e + e + '    ' + MARK + ' · ' + p['id'] + e
           + render(text, p['ins']) + e + e + tail)
    return text[:start] + new + text[end:]


def do_replace_text(text, p):
    start, end = method_span(text, p['sig'])
    method = text[start:end]
    if p['id'] == 'C4-default-courses':
        # 只能认「紧跟 iput ->a:I 的那条 const/4」，s(I)V 也写同一字段
        iput = 'iput p1, p0, Lcom/chaoxing/mobile/course/viewmodel/CourseListViewModel;->a:I'
        hits = [m.start() for m in re.finditer(re.escape(iput), method)]
        if not hits:
            raise SystemExit('构造器里没有 iput ->a:I')
        head = method[:hits[0]]
        consts = [m.start() for m in re.finditer(re.escape(p['old']), head)]
        if not consts:
            # 幂等：已经替换过（old 没了但 new 在 iput 前）→ 视为已应用，跳过。
            # 这条很关键：smali_build.py 会在 apply 之后再跑一次 patcher，
            # 没有这个分支时第二次必然 SystemExit「iput 之前没有 const/4 p1, 0x1」，
            # 表现成「补丁失败，未回编」——明明第一次已经成功了。
            news = [m.start() for m in re.finditer(re.escape(p['new']), head)]
            if news:
                return text
            raise SystemExit('iput 之前没有 %r' % p['old'])
        c = consts[-1]
        method = method[:c] + p['new'] + method[c + len(p['old']):]
        return text[:start] + method + text[end:]
    n = method.count(p['old'])
    if n != 1:
        # 幂等：old 不存在但 new 恰好出现 1 次 → 已经替换过，跳过
        if n == 0 and method.count(p['new']) == 1:
            return text
        raise SystemExit('%r 命中 %d 次（要求 1）' % (p['old'], n))
    return text[:start] + method.replace(p['old'], p['new']) + text[end:]


HANDLERS = {
    'insert_after': do_insert_after,
    'insert_before_ret': do_insert_before_ret,
    'insert_at_body_start': do_insert_at_body_start,
    'replace_body': do_replace_body,
    'replace_text': do_replace_text,
}


# ---------------------------------------------------------------- 校验

def verify_one(text, p):
    """补丁后自检：结构没坏、动作确实落在目标方法里、注解没被吃掉。"""
    bad = []
    try:
        start, end = method_span(text, p['sig'])
    except SystemExit as e:
        return ['目标方法找不到：%s' % e]
    method = text[start:end]

    if p['mode'] in ('replace_body', 'insert_at_body_start'):
        head, body, tail = split_head_body(method)
        if tail.strip() != '.end method':
            bad.append('方法尾部异常')
        if p['mode'] == 'replace_body':
            ops = [l.strip() for l in body.split('\n')
                   if l.strip() and not l.strip().startswith(('.line', '#'))]
            want = [x.strip() for x in p['ins']
                    if x.strip() and not x.strip().startswith('#')]
            if ops != want:
                bad.append('方法体残留 %r' % (ops[:6],))
            if '.catch' in body or ':try_start' in body:
                bad.append('残留 try/catch 标签')

    # 注解必须保住：rej.onChanged 丢了 @Subscribe，EventBus 就不再订阅它
    for ann in p.get('keep_ann', []):
        if ann not in method:
            bad.append('注解丢失：%s' % ann)

    if p['mode'] in ('insert_after', 'insert_before_ret', 'insert_at_body_start'):
        if MARK not in method:
            bad.append('标记行缺失')
        for x in p['ins']:
            if x.strip().startswith(('invoke-', 'const/', 'return', 'move-result',
                                     'iput')) and x not in method:
                bad.append('注入指令缺失：%s' % x.strip())
    for x in p.get('expect', []):
        if x not in method:
            bad.append('期望片段缺失：%s' % x)
    return bad


# B2b 必须保住 @Subscribe
for _p in PATCHES:
    if _p['id'] == 'B2b-lifecycle-changed':
        _p['keep_ann'] = ['Lorg/greenrobot/eventbus/Subscribe;']


# ---------------------------------------------------------------- 主流程

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--root', default='work/smali')
    ap.add_argument('--check', action='store_true', help='只校验，不写盘')
    ap.add_argument('--revert', action='store_true', help='从 .orig 还原')
    ap.add_argument('--only', default='', help='只跑指定 id（逗号分隔）')
    args = ap.parse_args()

    only = {x for x in args.only.split(',') if x}
    sel = [p for p in PATCHES if not only or p['id'] in only]
    if not sel:
        raise SystemExit('没有匹配的补丁 id')

    if args.revert:
        n = 0
        for dirpath, _, files in os.walk(args.root):
            for fn in files:
                if fn.endswith('.smali.orig'):
                    src = os.path.join(dirpath, fn)
                    write(src[:-5], read(src))
                    os.remove(src)
                    n += 1
        print('[revert] 还原 %d 个文件' % n)
        return 0

    byfile = {}
    for p in sel:
        byfile.setdefault(p['file'], []).append(p)

    applied, skipped, errors = [], [], []

    for rel, plist in byfile.items():
        path = os.path.join(args.root, rel)
        if not os.path.exists(path):
            errors.append('文件不存在：%s' % rel)
            continue
        text = read(path)
        orig = text

        if not args.check:
            todo = [p for p in plist if (MARK + ' · ' + p['id']) not in text]
            skipped += [p['id'] for p in plist if p not in todo]
            if todo:
                bak = path + '.orig'
                if not os.path.exists(bak):
                    write(bak, text)
                for p in todo:
                    try:
                        text = HANDLERS[p['mode']](text, p)
                        applied.append(p['id'])
                    except SystemExit as e:
                        errors.append('[%s] %s' % (p['id'], e))
                if text != orig:
                    write(path, text)

    if errors:
        print('=' * 70)
        for e in errors:
            print('  !! ' + e)
        return 1

    # 逐补丁校验（--check 走这里，打完补丁也走这里）
    fails = 0
    cur = None
    for p in sel:
        if p['file'] != cur:
            cur = p['file']
            print('\n── %s' % cur)
        bad = verify_one(read(os.path.join(args.root, p['file'])), p)
        tag = 'OK  ' if not bad else 'FAIL'
        print('  [%s] %-24s %s' % (tag, p['id'], p['why']))
        for b in bad:
            print('         └ %s' % b)
            fails += 1

    print('\n' + '=' * 70)
    if not args.check:
        print('已应用 %d · 已存在跳过 %d' % (len(applied), len(skipped)))
    if fails:
        print('校验失败 %d 处' % fails)
        return 1
    print('全部 %d 个补丁校验通过' % len(sel))
    return 0


if __name__ == '__main__':
    sys.exit(main())
