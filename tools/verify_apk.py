#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""成品 APK 校验：dex 层面的补丁是否真的落进包里。

不信任构建中间产物 —— 直接从 dist/*.apk 里把 dex 抽出来反编译，
再检查每个补丁点的最终形态。这是「装真机之前」最后一道闸。

用法：python tools/verify_apk.py [apk路径]
退出码 0 = 全通过。
"""
import os
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SMALI_TOOLS = os.path.join(ROOT, 'work', 'tools', 'smali')
DEFAULT_APK = os.path.join(ROOT, 'dist', '学习通-KSN-7.0.6.apk')

JARS = ['baksmali-2.5.2.jar', 'smali-2.5.2.jar', 'dexlib2-2.5.2.jar',
        'util-2.5.2.jar', 'guava-27.1-android.jar', 'jcommander-1.64.jar',
        'antlr-runtime-3.5.2.jar', 'stringtemplate-3.2.1.jar', 'jsr305-3.0.2.jar']


def classpath():
    return ';'.join(os.path.join(SMALI_TOOLS, j) for j in JARS)


# 检查项：(描述, dex, smali 相对路径, 必须包含, 必须不包含, 作用范围)
#   作用范围 = scope 里的 smali 方法签名；None 表示整份文件
#   一个类里通常同时有「被清空的方法」和「别处仍在用的字符串」，
#   所以必须按方法判，不能按文件判。
# 检查项 7 元组：
#   (描述, dex名, smali相对路径, 方法内必须包含, 方法内必须不含, 类上必须包含, 方法签名)
# 说明：一个类里常常同时有「被清空的方法」和「别处仍在用的字符串」，
# 所以断言必须按方法判，不能按文件判。类级注解（如 @Protocol）在方法外面，
# 由第 6 项单独检查。
CHECKS = [
    # ---- A · KSN 注入点：目标方法里必须有注入指令 ----
    ('A0 AppApplication → KsnApp.boot', 'classes8.dex',
     'com/chaoxing/mobile/AppApplication.smali',
     ['Lcom/ka/ksn/KsnApp;->boot(Landroid/app/Application;)V'], [], [],
     '.method public onCreate()V'),
    ('A1 MainTabActivity → KsnAttach.attach', 'classes10.dex',
     'com/chaoxing/mobile/main/ui/MainTabActivity.smali',
     ['Lcom/ka/ksn/KsnAttach;->attach(Landroid/app/Activity;)V'], [], [],
     '.method public onCreate(Landroid/os/Bundle;)V'),
    ('A2 AppSettingActivity → hookSettings', 'classes10.dex',
     'com/chaoxing/mobile/main/branch/AppSettingActivity.smali',
     ['Lcom/ka/ksn/KsnAttach;->hookSettings(Landroid/app/Activity;)V'], [], [],
     '.method public onCreate(Landroid/os/Bundle;)V'),
    ('A3 GeneralSettingsActivity → hookSettings', 'classes11.dex',
     'com/chaoxing/study/mine/GeneralSettingsActivity.smali',
     ['Lcom/ka/ksn/KsnAttach;->hookSettings(Landroid/app/Activity;)V'], [], [],
     '.method public onCreate(Landroid/os/Bundle;)V'),
    ('A4 SettingsActivity → hookSettings', 'classes10.dex',
     'com/chaoxing/mobile/settings/SettingsActivity.smali',
     ['Lcom/ka/ksn/KsnAttach;->hookSettings(Landroid/app/Activity;)V'], [], [],
     '.method public onCreate(Landroid/os/Bundle;)V'),
    ('A5 AboutFragment → hookAboutView', 'classes11.dex',
     'com/chaoxing/mobile/settings/about/AboutFragment.smali',
     ['Lcom/ka/ksn/KsnAttach;->hookAboutView(Landroid/view/View;)V'], [], [],
     '.method public onViewCreated(Landroid/view/View;Landroid/os/Bundle;)V'),
    ('A6 WebAppViewerActivity → KsnInject.start', 'classes11.dex',
     'com/chaoxing/mobile/webapp/ui/WebAppViewerActivity.smali',
     ['Lcom/ka/ksn/KsnInject;->start(Landroid/content/Context;)V'], [], [],
     '.method public onCreate(Landroid/os/Bundle;)V'),

    # ---- B · 考试脱控：目标方法体里不能再有实质逻辑 ----
    # 末列是「类级注解」，@Protocol 在方法外面，所以单独判
    # B 组从「编译期清空方法体」改成「方法开头插 examGuardOn 判断」，
    # 开关开 → 提前 return（脱控）；开关关 → 执行原生逻辑（不脱控）。
    # 所以断言也改了：**要证明可以开关**，而不是证明被删掉。
    # 判据三件同时成立：① 有 examGuardOn 调用 ② 有 if-eqz（条件）③ 原生逻辑还在
    ('B1 CLIENT_SNAPSHOT.execute 可开关', 'classes11.dex', 'xsg.smali',
     ['Lcom/ka/ksn/KsnConfig;->examGuardOn()Z', 'if-eqz', 'CLIENT_SNAPSHOT'],
     [], ['Lcom/chaoxing/mobile/webapp/Protocol;'],
     '.method public execute(Ljava/lang/String;)V'),
    ('B2a CLIENT_WEB_LIFECYCLE.execute 可开关', 'classes11.dex', 'rej.smali',
     ['Lcom/ka/ksn/KsnConfig;->examGuardOn()Z', 'if-eqz', 'enabled'],
     [], ['Lcom/chaoxing/mobile/webapp/Protocol;'],
     '.method public execute(Ljava/lang/String;)V'),
    ('B2b onChanged 可开关，@Subscribe 仍在', 'classes11.dex', 'rej.smali',
     ['Lorg/greenrobot/eventbus/Subscribe;',
      'Lcom/ka/ksn/KsnConfig;->examGuardOn()Z', 'if-eqz'], [], [],
     '.method public onChanged(Laij;)V'),
    ('B3 CLIENT_MONITOR_TOP_VIEW.execute 可开关', 'classes11.dex', 'bij.smali',
     ['Lcom/ka/ksn/KsnConfig;->examGuardOn()Z', 'if-eqz', 'timeInternal'],
     [], ['Lcom/chaoxing/mobile/webapp/Protocol;'],
     '.method public execute(Ljava/lang/String;)V'),
    ('B4 CLIENT_SCREEN_MONITOR.execute 可开关', 'classes11.dex', 'mrf.smali',
     ['Lcom/ka/ksn/KsnConfig;->examGuardOn()Z', 'if-eqz', 'randomMin'],
     [], ['Lcom/chaoxing/mobile/webapp/Protocol;'],
     '.method public execute(Ljava/lang/String;)V'),
    ('B5a 回前台取证可开关', 'classes9.dex', 'hy5$a.smali',
     ['Lcom/ka/ksn/KsnConfig;->examGuardOn()Z', 'if-eqz', 'onAppForeground'], [], [],
     '.method public K(Landroid/app/Activity;)V'),
    ('B5b 切后台取证可开关', 'classes9.dex', 'hy5$a.smali',
     ['Lcom/ka/ksn/KsnConfig;->examGuardOn()Z', 'if-eqz', 'onAppBackground'], [], [],
     '.method public P(Landroid/app/Activity;)V'),
    ('B6 CLIENT_LIMIT_KEYBOARD.execute 可开关', 'classes11.dex', 'lr2.smali',
     ['Lcom/ka/ksn/KsnConfig;->examGuardOn()Z', 'if-eqz', 'enableGuide'],
     [], ['Lcom/chaoxing/mobile/webapp/Protocol;'],
     '.method public execute(Ljava/lang/String;)V'),
    ('B7 CLIENT_FACE_COLLECTION.execute 可开关', 'classes11.dex', 'ky5.smali',
     ['Lcom/ka/ksn/KsnConfig;->examGuardOn()Z', 'if-eqz', 'WebAppViewerFrag'],
     [], ['Lcom/chaoxing/mobile/webapp/Protocol;'],
     '.method public execute(Ljava/lang/String;)V'),

    # ---- C · qcxs 参考修复 ----
    ('C1 更新响应在 f() 之后提前返回', 'classes11.dex', 'opi.smali',
     ['Lopi;->f(Lcom/chaoxing/mobile/settings/about/model/VersionInfo;)V',
      'return-void'], [], [],
     '.method public static synthetic a(Lopi;Landroidx/fragment/app/FragmentActivity;Lcom/chaoxing/android/cxhttp/ResponseData;)V'),
    ('C2 开屏广告取不到 Ad', 'classes8.dex',
     'com/chaoxing/mobile/activity/SplashViewModel.smali',
     ['Lcom/chaoxing/mobile/activity/Ad;', 'return-object'],
     ['Lto0;->a(Landroid/content/Context;)'], [],
     '.method public a(Landroid/app/Activity;)Lcom/chaoxing/mobile/activity/Ad;'),
    ('C3 不理会被踢下线', 'classes9.dex', 'ce2.smali',
     [], ['onUserLoginAnotherDeviceWithDeviceName'], [],
     '.method public final N1(Ljava/lang/String;)V'),
    ('C5a 倍速闸门恒开（不再跟随服务端）', 'classes11.dex',
     'com/chaoxing/mobile/player/course/CourseVideoPlayer.smali',
     ['const/4 p1, 0x1', '->l3:Z'], [], [],
     '.method public setCanSpeed(Z)V'),
    ('C5b 快进闸门恒开（不再跟随服务端）', 'classes11.dex',
     'com/chaoxing/mobile/player/course/CourseVideoPlayer.smali',
     ['const/4 p1, 0x1', '->i3:Z'], [], [],
     '.method public setCanTraceAfter(Z)V'),
    ('C5c isRollbackStatus 恒 false', 'classes11.dex',
     'com/chaoxing/mobile/player/course/model/CourseDotRes.smali',
     ['const/4 p0, 0x0', 'return p0'], ['->rollbackStatus:Z'], [],
     '.method public isRollbackStatus()Z'),
    ('C6 CLIENT_DEVICE_FLAG 随机化', 'classes11.dex', 'zu4.smali',
     ['Ljava/util/UUID;->randomUUID()'], [], [],
     '.method public final J(Ljava/lang/String;)V'),
]

# 全包级检查
GLOBAL = [
    ('classes15.dex 存在（KSN 注入 dex）', lambda names: 'classes15.dex' in names),
    ('assets/app.js 存在', lambda names: 'assets/app.js' in names),
    ('assets/ksn/lg.dex 存在', lambda names: 'assets/ksn/lg.dex' in names),
    ('assets/ksn/ks-stdlib.dex 存在', lambda names: 'assets/ksn/ks-stdlib.dex' in names),
    ('libnativegauss.so arm64', lambda names: 'lib/arm64-v8a/libnativegauss.so' in names),
    ('classes2..14 都在（没漏 dex）',
     lambda names: all('classes%d.dex' % i in names for i in range(2, 15))),
]


def extract_method(text, sig):
    """从 baksmali 文本里抠出某个方法（含 .method 到 .end method）。找不到返回 None。"""
    hits = [m.start() for m in
            re.finditer('^' + re.escape(sig) + r'\r?$', text, re.M)]
    if len(hits) != 1:
        return None
    start = hits[0]
    m = re.compile(r'\r?\n\.end method').search(text, start)
    return text[start:m.end()] if m else None


def main():
    apk = sys.argv[1] if len(sys.argv) > 1 else DEFAULT_APK
    if not os.path.exists(apk):
        raise SystemExit('找不到 APK: ' + apk)

    print('校验 %s  (%.1f MB)\n' % (os.path.basename(apk),
                                    os.path.getsize(apk) / 1e6))
    z = zipfile.ZipFile(apk)
    names = set(z.namelist())
    fails = 0

    print('== 包结构 ==')
    for desc, fn in GLOBAL:
        ok = fn(names)
        print('  [%s] %s' % ('OK  ' if ok else 'FAIL', desc))
        fails += 0 if ok else 1

    # 需要的 dex 抽出来反编译
    needed = sorted({c[1] for c in CHECKS})
    tmp = tempfile.mkdtemp(prefix='ksnverify_')
    try:
        for d in needed:
            dex = os.path.join(tmp, d)
            # 某个断言引用了包里不存在的 dex（例如新增的 classes15.dex 还没构建）时，
            # 走干净 FAIL 而不是抛未捕获 KeyError 堆一堆 traceback。
            if d not in names:
                print('\n== dex 层面 ==')
                print('  [FAIL] 所需 dex 不在包里: %s' % d)
                print('\n' + '=' * 68)
                print('失败 1 项')
                return 1
            with open(dex, 'wb') as f:
                f.write(z.read(d))
            out = os.path.join(tmp, d + '.smali')
            os.makedirs(out, exist_ok=True)
            r = subprocess.run(
                ['java', '-Xmx4g', '-cp', classpath(), 'org.jf.baksmali.Main',
                 'disassemble', '-a', '30', '--jobs', '8', '-o', out, dex],
                capture_output=True, text=True, errors='replace')
            if r.returncode != 0:
                raise SystemExit('baksmali %s 失败: %s' % (d, r.stderr[:400]))

        print('\n== dex 层面 ==')
        for desc, dex, rel, must, mustnot, cls_must, scope in CHECKS:
            p = os.path.join(tmp, dex + '.smali', rel)
            if not os.path.exists(p):
                print('  [FAIL] %s  → 类文件不存在: %s' % (desc, rel))
                fails += 1
                continue
            with open(p, 'r', encoding='utf-8', errors='replace') as f:
                text = f.read()
            body = extract_method(text, scope) if scope else text
            if body is None:
                print('  [FAIL] %s  → 方法不存在: %s' % (desc, scope))
                fails += 1
                continue
            bad = ['缺少: %s' % x for x in must if x not in body]
            bad += ['不应出现: %s' % x for x in mustnot if x in body]
            # 类级注解（如 @Protocol）在方法外面，单独判
            bad += ['类上缺少: %s' % x for x in cls_must if x not in text]
            if bad:
                print('  [FAIL] %s' % desc)
                for b in bad:
                    print('         └ %s' % b.replace('\n', '\\n')[:110])
                fails += 1
            else:
                print('  [OK  ] %s' % desc)
    finally:
        shutil.rmtree(tmp, ignore_errors=True)

    print('\n' + '=' * 68)
    if fails:
        print('失败 %d 项' % fails)
        return 1
    print('APK 校验全部通过')
    return 0


if __name__ == '__main__':
    sys.exit(main())
