#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""KSN × 学习通 一键构建：源码 → 注入 dex → 组装 APK → 对齐 → 签名。

用法：
    python build_all.py                    # 全量构建
    python build_all.py --skip-dex         # 只重新打包（改了 assets / manifest 时）

产物：dist/学习通-KSN-7.0.6.apk
"""
import argparse
import os
import shutil
import subprocess
import sys

ROOT = os.path.dirname(os.path.abspath(__file__))
SDK = r'G:\Program Files\Android\Sdk'
BUILD_TOOLS = os.path.join(SDK, 'build-tools', '36.0.0')
ANDROID_JAR = os.path.join(SDK, 'platforms', 'android-37.0', 'android.jar')
D8 = os.path.join(SDK, 'cmdline-tools', 'latest', 'bin', 'd8.bat')
# cmdline-tools 可能没装（这台机器上就消失过一次），退回 build-tools 里的 d8。
# 两者功能一致，build-tools 只要有就能用。
if not os.path.exists(D8):
    _bt = os.path.join(SDK, 'build-tools')
    _cand = []
    if os.path.isdir(_bt):
        for _v in sorted(os.listdir(_bt), reverse=True):
            _p = os.path.join(_bt, _v, 'd8.bat')
            if os.path.exists(_p):
                _cand.append(_p)
    if _cand:
        D8 = _cand[0]
        print('[i] cmdline-tools 缺失，改用 build-tools 的 d8: ' + D8)
    else:
        raise SystemExit('找不到 d8.bat（cmdline-tools 与 build-tools 都没有），'
                         '请在 Android SDK 里装一个 cmdline-tools 或 build-tools')
ZIPALIGN = os.path.join(BUILD_TOOLS, 'zipalign.exe')
APKSIGNER = os.path.join(BUILD_TOOLS, 'apksigner.bat')

SRC_APK = os.path.join(ROOT, 'dumps', '7.0.6', 'chaoxing-7.0.6-patched.apk')
# 零smali版：manifest 的 android:name 换成 KsnBoot，dex 全用原包
MANIFEST = os.path.join(ROOT, 'work', 'repack', 'AndroidManifest_ksn.xml')
# smali 版：manifest 保持官方 AppApplication，只追加 KSN 组件声明；
# 注入点全在回编后的 classes8/9/10/11 里
MANIFEST_SMALI = os.path.join(ROOT, 'work', 'repack', 'AndroidManifest_smali.xml')
PATCHED_DEX_DIR = os.path.join(ROOT, 'work', 'patched')
SMALI_DEXES = ['classes8.dex', 'classes9.dex', 'classes10.dex', 'classes11.dex']
APPJS = os.path.join(ROOT, 'KSNStudy', 'src', 'assets', 'app.js')
LG_DEX = os.path.join(ROOT, 'work', 'lg', 'out', 'classes.dex')
KS_DEX = os.path.join(ROOT, 'work', 'lg', 'out2', 'classes.dex')
GAUSS_ARM64 = os.path.join(ROOT, 'work', 'lg', 'aar', 'jni', 'arm64-v8a', 'libnativegauss.so')
GAUSS_V7A = os.path.join(ROOT, 'work', 'lg', 'aar', 'jni', 'armeabi-v7a', 'libnativegauss.so')

WORK = os.path.join(ROOT, 'work', 'ksnbuild')
STUB = os.path.join(ROOT, 'build', 'stub', 'com', 'chaoxing', 'mobile', 'AppApplication.java')
KSNDIR = os.path.join(ROOT, 'KSNStudy', 'src', 'com', 'ka', 'ksn')
KEYSTORE = os.path.expanduser(r'~\.android\debug.keystore')


def run(cmd, **kw):
    print('  $ ' + (' '.join(cmd) if isinstance(cmd, list) else cmd))
    r = subprocess.run(cmd, **kw)
    if r.returncode != 0:
        raise SystemExit('命令失败(exit %d): %s' % (r.returncode, cmd))
    return r


def build_dex():
    cls = os.path.join(WORK, 'classes')
    out = os.path.join(WORK, 'out')
    shutil.rmtree(cls, ignore_errors=True)
    shutil.rmtree(out, ignore_errors=True)
    os.makedirs(cls, exist_ok=True)
    os.makedirs(out, exist_ok=True)

    java = sorted(os.path.join(KSNDIR, f) for f in os.listdir(KSNDIR) if f.endswith('.java'))
    print('[1/3] javac  %d 个源文件' % len(java))
    run(['javac', '-encoding', 'UTF-8', '-source', '8', '-target', '8',
         '-bootclasspath', ANDROID_JAR, '-nowarn', '-d', cls] + java + [STUB])

    # 桩类只是让 javac 认得 com.chaoxing.mobile.AppApplication，绝不能进 dex
    # （会和 APK 里真实的那个类撞名）
    shutil.rmtree(os.path.join(cls, 'com', 'chaoxing'), ignore_errors=True)

    jar = os.path.join(WORK, 'ksn-classes.jar')
    if os.path.exists(jar):
        os.remove(jar)
    print('[2/3] jar')
    run(['jar', '--create', '--file', '..\\ksn-classes.jar', 'com'], cwd=cls)

    print('[3/3] d8 → dex')
    run([D8, '--min-api', '23', '--lib', ANDROID_JAR,
         '--classpath', os.path.join(WORK, 'stub.jar'),
         '--output', out, jar])
    return os.path.join(out, 'classes.dex')


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--skip-dex', action='store_true', help='复用已编好的注入 dex')
    ap.add_argument('--skip-smali', action='store_true',
                    help='跳过 smali 回编（改了 Java 源码、没动 smali 时用）')
    ap.add_argument('--zero-smali', action='store_true',
                    help='走零smali版路线（manifest→KsnBoot，dex 用原包）')
    ap.add_argument('--out', default=None)
    args = ap.parse_args()

    if args.zero_smali:
        manifest = MANIFEST
        replace = []
        out_default = os.path.join(ROOT, 'dist', '学习通-KSN-7.0.6-zerosmali.apk')
        need = [SRC_APK, MANIFEST, APPJS, LG_DEX, KS_DEX]
    else:
        manifest = MANIFEST_SMALI
        replace = [os.path.join(PATCHED_DEX_DIR, d) for d in SMALI_DEXES]
        out_default = os.path.join(ROOT, 'dist', '学习通-KSN-7.0.6.apk')
        need = [SRC_APK, MANIFEST_SMALI, APPJS, LG_DEX, KS_DEX] + replace
    args.out = args.out or out_default

    for p in need:
        if not os.path.exists(p):
            raise SystemExit('缺少输入: ' + p)

    if args.skip_dex:
        ksndex = os.path.join(WORK, 'out', 'classes.dex')
        print('[0/6] 复用已有注入 dex: %s' % ksndex)
    else:
        ksndex = build_dex()

    repack = os.path.join(ROOT, 'work', 'repack')
    os.makedirs(repack, exist_ok=True)
    unsigned = os.path.join(repack, 'build-unsigned.apk')
    aligned = os.path.join(repack, 'build-aligned.apk')

    print('[4/6] 组装 APK  (%s)' % ('零smali版' if args.zero_smali else 'smali 版'))
    cmd = [sys.executable, os.path.join(ROOT, 'tools', 'build_apk.py'),
           '--src', SRC_APK, '--out', unsigned,
           '--ksndex', ksndex, '--manifest', manifest, '--appjs', APPJS,
           '--lgdex', LG_DEX, '--ksdex', KS_DEX,
           '--so', 'arm64-v8a=' + GAUSS_ARM64, 'armeabi-v7a=' + GAUSS_V7A]
    if replace:
        # replace 里是 work/patched/classesN.dex，APK 里的条目名就是 classesN.dex
        cmd += ['--replace'] + ['%s=%s' % (os.path.basename(p), p) for p in replace]
    run(cmd)

    print('[5/6] zipalign')
    run([ZIPALIGN, '-f', '-p', '4', unsigned, aligned])

    print('[6/6] 签名')
    os.makedirs(os.path.dirname(args.out), exist_ok=True)
    if os.path.exists(args.out):
        os.remove(args.out)
    run([APKSIGNER, 'sign',
         '--ks', KEYSTORE, '--ks-pass', 'pass:android', '--key-pass', 'pass:android',
         '--ks-key-alias', 'androiddebugkey', '--min-sdk-version', '23',
         '--out', args.out, aligned])

    print('\n[+] 完成: %s  %.1f MB' % (args.out, os.path.getsize(args.out) / 1e6))


if __name__ == '__main__':
    main()
