#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""smali 版 dex 构建：反编译 → 打补丁 → 回编。

只处理真正需要改的 4 个 dex（classes8/9/10/11），其余 10 个原样复用。

  baksmali  --root work/smali    反编译（已存在则跳过，除非 --redecode）
  打补丁     tools/smali_patch.py  （幂等，可 --revert）
  smali     --out work/patched/

为什么要「反编译→打补丁→回编」而不是直接改 dex：
  smali 文本可读、可 diff、可复现；而且同一个脚本换个版本只要改锚点字符串。
  代价是 dex 会按 smali 重新排布（结论：语义等价，见 work/ROUNDTRIP.md），
  所以每次回编后都要跑一遍 patch 的 --check 与 zipalign/sign 校验。

用法：
    python tools/smali_build.py              # 全流程
    python tools/smali_build.py --check       # 只跑补丁校验（假设已反编译）
    python tools/smali_build.py --redecode    # 强制重新反编译
"""
import argparse
import os
import shutil
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SMALI_TOOLS = os.path.join(ROOT, 'work', 'tools', 'smali')
DEX_DIR = os.path.join(ROOT, 'dumps', '7.0.6', 'dex')
SMALI_ROOT = os.path.join(ROOT, 'work', 'smali')
OUT_DIR = os.path.join(ROOT, 'work', 'patched')

TARGETS = ['classes8', 'classes9', 'classes10', 'classes11']


def classpath():
    """smali/baksmali 的依赖 jar 清单（版本必须与 pom 一致，否则 NoClassDefFoundError）。"""
    jars = [
        'baksmali-2.5.2.jar', 'smali-2.5.2.jar', 'dexlib2-2.5.2.jar',
        'util-2.5.2.jar', 'guava-27.1-android.jar', 'jcommander-1.64.jar',
        'antlr-runtime-3.5.2.jar', 'stringtemplate-3.2.1.jar', 'jsr305-3.0.2.jar',
    ]
    missing = [j for j in jars if not os.path.exists(os.path.join(SMALI_TOOLS, j))]
    if missing:
        raise SystemExit('缺少 jar: %s\n（见 HANDOVER 或重新从 maven 下载 org.smali:*:2.5.2）'
                         % ', '.join(missing))
    return ';'.join(os.path.join(SMALI_TOOLS, j) for j in jars)


def java(main, argv, heap='6g'):
    cmd = ['java', '-Xmx' + heap, '-cp', classpath(), 'org.jf.%s.Main' % main] + argv
    print('  $ ' + ' '.join(cmd[:3] + ['...'] + argv[-2:]))
    r = subprocess.run(cmd)
    if r.returncode != 0:
        raise SystemExit('%s 失败 (exit %d)' % (main, r.returncode))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--redecode', action='store_true', help='强制重新 baksmali')
    ap.add_argument('--check', action='store_true', help='只校验补丁')
    ap.add_argument('--revert', action='store_true', help='还原本地 smali 改动')
    args = ap.parse_args()

    patcher = [sys.executable, os.path.join(ROOT, 'tools', 'smali_patch.py'),
               '--root', SMALI_ROOT]

    if args.revert:
        subprocess.run(patcher + ['--revert'])
        return 0

    if args.check:
        return subprocess.run(patcher + ['--check']).returncode

    # 1) 反编译
    for d in TARGETS:
        out = os.path.join(SMALI_ROOT, d)
        if os.path.isdir(out) and os.listdir(out) and not args.redecode:
            n = sum(len(f) for _, _, f in os.walk(out))
            print('[1/3] %s 已反编译（%d 文件），跳过' % (d, n))
            continue
        shutil.rmtree(out, ignore_errors=True)
        os.makedirs(out, exist_ok=True)
        print('[1/3] baksmali %s' % d)
        java('baksmali', ['disassemble', '-a', '30', '--jobs', '8',
                          '-o', out, os.path.join(DEX_DIR, d + '.dex')])

    # 2) 打补丁
    print('[2/3] 打补丁')
    rc = subprocess.run(patcher).returncode
    if rc != 0:
        raise SystemExit('补丁失败，未回编')

    # 3) 回编
    print('[3/3] smali 回编')
    os.makedirs(OUT_DIR, exist_ok=True)
    for d in TARGETS:
        dst = os.path.join(OUT_DIR, d + '.dex')
        if os.path.exists(dst):
            os.remove(dst)
        java('smali', ['assemble', '-a', '30', '--jobs', '8',
                       '-o', dst, os.path.join(SMALI_ROOT, d)])
        sz = os.path.getsize(dst)
        orig = os.path.getsize(os.path.join(DEX_DIR, d + '.dex'))
        print('      %s.dex  %d B（原 %d B，%+d）' % (d, sz, orig, sz - orig))

    # 4) 版本号降回 035
    #    smali 2.5.2 默认按 039 汇编，而原始包是 035。
    #    Android 8.x 的 ART 只认 035，遇到 039 直接不加载这个 dex：
    #      Zip open failed: Unrecognized version number in ...!classes8.dex: 0 3 9
    #    表现是开屏就崩 ClassNotFoundException: com.chaoxing.mobile.AppApplication。
    #    真机 Android 16 能跑 039，所以这个问题只在低版本设备上暴露。
    print('[4/4] dex 版本号 → 035（Android 8.x 兼容）')
    r = subprocess.run([sys.executable, os.path.join(ROOT, 'tools', 'dex_to_035.py')] +
                       [os.path.join(OUT_DIR, d + '.dex') for d in TARGETS])
    if r.returncode != 0:
        raise SystemExit('dex 版本降级失败')

    print('\n[+] 回编完成，产物在 work/patched/')
    return 0


if __name__ == '__main__':
    sys.exit(main())
