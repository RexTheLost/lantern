#!/usr/bin/env python3
"""
Builds Lantern's APK with the Android SDK tools directly (no Gradle):
  1. the mGBA libretro core (already built by CMake in ../build/mgba-arm64), stripped
  2. native/frontend.c -> liblantern.so (NDK clang)
  3. src/**/*.java -> classes (javac against android.jar) -> classes.dex (d8)
  4. AndroidManifest.xml -> a bare APK (aapt2), then the dex and the .so files added,
     zipaligned and signed with a local debug key (keytool)
Output: out/lantern.apk

  build.py
"""
import glob
import os
import shutil
import subprocess
import sys
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
ANDROID = os.path.normpath(os.path.join(HERE, '..'))
SDK = os.path.join(ANDROID, 'sdk')
NDK = os.path.join(SDK, 'ndk', '26.3.11579264')
BT = os.path.join(SDK, 'build-tools', '34.0.0')
JAR = os.path.join(SDK, 'platforms', 'android-34', 'android.jar')
LLVM = os.path.join(NDK, 'toolchains', 'llvm', 'prebuilt', 'windows-x86_64', 'bin')
CORE = os.path.join(ANDROID, 'build', 'mgba-arm64', 'mgba_libretro.so')
LIBRETRO_H = os.path.join(ANDROID, 'mgba', 'src', 'platform', 'libretro')
OPENXR = os.path.join(ANDROID, 'openxr')   # the Khronos OpenXR loader for Android: include/, lib/
OUT = os.path.join(HERE, 'out')
MIN_SDK = 24


def run(cmd, **kw):
    print('>', ' '.join(os.path.basename(c) if i == 0 else c for i, c in enumerate(cmd))[:200], flush=True)
    r = subprocess.run(cmd, **kw)
    if r.returncode:
        sys.exit('failed: %s' % cmd[0])


def main():
    shutil.rmtree(OUT, ignore_errors=True)
    lib = os.path.join(OUT, 'lib', 'arm64-v8a')
    classes = os.path.join(OUT, 'classes')
    os.makedirs(lib)
    os.makedirs(classes)

    # 1-2: the native libraries
    run([os.path.join(LLVM, 'llvm-strip.exe'), '--strip-unneeded', CORE, '-o', os.path.join(lib, 'libmgba_libretro.so')])
    shutil.copy(os.path.join(OPENXR, 'lib', 'libopenxr_loader.so'), lib)
    run([os.path.join(LLVM, 'aarch64-linux-android%d-clang.cmd' % MIN_SDK), '-shared', '-fPIC', '-O2', '-Wall',
         '-I', LIBRETRO_H, '-I', os.path.join(OPENXR, 'include'), os.path.join(HERE, 'native', 'frontend.c'),
         '-L', lib, '-lopenxr_loader', '-lEGL', '-lGLESv3',
         '-landroid', '-ljnigraphics', '-llog', '-ldl', '-Wl,-s',
         '-o', os.path.join(lib, 'liblantern.so')])

    # 3: Java -> dex
    sources = glob.glob(os.path.join(HERE, 'src', '**', '*.java'), recursive=True)
    run(['javac', '--release', '8', '-classpath', JAR,
         '-encoding', 'UTF-8', '-d', classes] + sources)
    jar = os.path.join(OUT, 'classes.jar')
    with zipfile.ZipFile(jar, 'w') as z:
        for f in glob.glob(os.path.join(classes, '**', '*.class'), recursive=True):
            z.write(f, os.path.relpath(f, classes).replace(os.sep, '/'))
    run([os.path.join(BT, 'd8.bat'), '--release', '--min-api', str(MIN_SDK), '--lib', JAR,
         '--output', OUT, jar])

    # 4: the APK
    bare = os.path.join(OUT, 'bare.apk')
    run([os.path.join(BT, 'aapt2.exe'), 'link', '--manifest', os.path.join(HERE, 'AndroidManifest.xml'),
         '-I', JAR, '--min-sdk-version', str(MIN_SDK), '--target-sdk-version', '34', '-o', bare])
    unaligned = os.path.join(OUT, 'unaligned.apk')
    shutil.copy(bare, unaligned)
    with zipfile.ZipFile(unaligned, 'a', zipfile.ZIP_DEFLATED) as z:
        z.write(os.path.join(OUT, 'classes.dex'), 'classes.dex')
        for so in glob.glob(os.path.join(lib, '*.so')):
            z.write(so, 'lib/arm64-v8a/' + os.path.basename(so))
    aligned = os.path.join(OUT, 'aligned.apk')
    run([os.path.join(BT, 'zipalign.exe'), '-f', '-p', '4', unaligned, aligned])

    key = os.path.join(HERE, 'lantern-debug.keystore')
    if not os.path.exists(key):
        run(['keytool', '-genkeypair', '-keystore', key, '-storepass', 'lantern', '-keypass', 'lantern',
             '-alias', 'lantern', '-keyalg', 'RSA', '-keysize', '2048', '-validity', '10000',
             '-dname', 'CN=Lantern, O=Lantern, C=US'])
    apk = os.path.join(OUT, 'lantern.apk')
    run([os.path.join(BT, 'apksigner.bat'), 'sign', '--ks', key, '--ks-pass', 'pass:lantern',
         '--key-pass', 'pass:lantern', '--ks-key-alias', 'lantern', '--out', apk, aligned])
    print('built %s (%d KB)' % (apk, os.path.getsize(apk) // 1024))


if __name__ == '__main__':
    main()
