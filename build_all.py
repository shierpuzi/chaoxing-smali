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
ZIPALIGN = os.path.join(BUILD_TOOLS, 'zipalign.exe')
APKSIGNER = os.path.join(BUILD_TOOLS, 'apksigner.bat')

SRC_APK = os.path.join(ROOT, 'dumps', '7.0.6', 'chaoxing-7.0.6-patched.apk')
MANIFEST = os.path.join(ROOT, 'work', 'repack', 'AndroidManifest_ksn.xml')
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
    ap.add_argument('--skip-dex', action='store_true')
    ap.add_argument('--out', default=os.path.join(ROOT, 'dist', '学习通-KSN-7.0.6.apk'))
    args = ap.parse_args()

    for p in (SRC_APK, MANIFEST, APPJS, LG_DEX, KS_DEX):
        if not os.path.exists(p):
            raise SystemExit('缺少输入: ' + p)

    if args.skip_dex:
        ksndex = os.path.join(WORK, 'out', 'classes.dex')
        print('[0/3] 复用已有注入 dex: %s' % ksndex)
    else:
        ksndex = build_dex()

    repack = os.path.join(ROOT, 'work', 'repack')
    os.makedirs(repack, exist_ok=True)
    unsigned = os.path.join(repack, 'build-unsigned.apk')
    aligned = os.path.join(repack, 'build-aligned.apk')

    print('[4/6] 组装 APK')
    run([sys.executable, os.path.join(ROOT, 'tools', 'build_apk.py'),
         '--src', SRC_APK, '--out', unsigned,
         '--ksndex', ksndex, '--manifest', MANIFEST, '--appjs', APPJS,
         '--lgdex', LG_DEX, '--ksdex', KS_DEX,
         '--so', 'arm64-v8a=' + GAUSS_ARM64, 'armeabi-v7a=' + GAUSS_V7A])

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
