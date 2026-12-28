#!/usr/bin/env python3
"""
Mengonfigurasi folder android/ hasil `npx cap add android` secara otomatis:
1. Menyalin plugin Java murni (OthellosisSenseiPlugin.java, GameDatabaseHelper.java, MainActivity.java).
2. Memodifikasi android/app/build.gradle (minSdk 26, arm64-v8a, CMake target othellosis_jni, useLegacyPackaging=false).
3. Menyesuaikan android/variables.gradle (minSdkVersion = 26) & android/gradle.properties (heap 4 GB).
4. Menyalin NOTICE.txt & SENSEI_APACHE_LICENSE.txt ke android/app/src/main/assets/.
5. Menyalin file dari folder assets-offline/ (jika ada) dan aset asli borassi/othello-sensei ke android/app/src/main/assets/sensei/.
6. Opsional: menghapus izin INTERNET dari AndroidManifest.xml untuk mode offline ketat.
"""

import os
import re
import shutil
import sys

ROOT = os.getcwd()
ANDROID_DIR = os.path.join(ROOT, "android")
APP_DIR = os.path.join(ANDROID_DIR, "app")
BUILD_GRADLE = os.path.join(APP_DIR, "build.gradle")
VARS_GRADLE = os.path.join(ANDROID_DIR, "variables.gradle")
GRADLE_PROPS = os.path.join(ANDROID_DIR, "gradle.properties")
MANIFEST = os.path.join(APP_DIR, "src", "main", "AndroidManifest.xml")
JAVA_DST = os.path.join(APP_DIR, "src", "main", "java", "com", "othellosis", "app")
JAVA_SRC = os.path.join(ROOT, "android-plugin", "src", "main", "java", "com", "othellosis", "app")
ASSETS_DIR = os.path.join(APP_DIR, "src", "main", "assets")
SENSEI_ASSETS_DIR = os.path.join(ASSETS_DIR, "sensei")
OFFLINE_SRC_DIR = os.path.join(ROOT, "assets-offline")


def find_block_end(text, open_brace_idx):
    """Temukan indeks '}' yang cocok sambil mengabaikan komentar dan string."""
    depth = 0
    i = open_brace_idx
    n = len(text)
    in_line_comment = False
    in_block_comment = False
    in_str = None
    while i < n:
        ch = text[i]
        nxt = text[i + 1] if i + 1 < n else ""
        if in_line_comment:
            if ch == "\n":
                in_line_comment = False
        elif in_block_comment:
            if ch == "*" and nxt == "/":
                in_block_comment = False
                i += 1
        elif in_str:
            if ch == "\\":
                i += 1
            elif ch == in_str:
                in_str = None
        else:
            if ch == "/" and nxt == "/":
                in_line_comment = True
                i += 1
            elif ch == "/" and nxt == "*":
                in_block_comment = True
                i += 1
            elif ch in ('"', "'"):
                in_str = ch
            elif ch == "{":
                depth += 1
            elif ch == "}":
                depth -= 1
                if depth == 0:
                    return i
        i += 1
    raise ValueError("Kurung kurawal tidak seimbang di build.gradle!")


def patch_build_gradle(path, ndk_version=""):
    with open(path, "r", encoding="utf-8") as f:
        text = f.read()

    if "othellosis_jni" in text:
        print("[INFO] build.gradle sudah pernah dipatch.")
        return

    # 1. Pastikan defaultConfig memiliki minSdk 26, abiFilters arm64-v8a, dan cmake target othellosis_jni
    m_dc = re.search(r"\bdefaultConfig\s*\{", text)
    if not m_dc:
        raise RuntimeError("Blok defaultConfig { tidak ditemukan di android/app/build.gradle")
    dc_open = text.find("{", m_dc.start())
    dc_close = find_block_end(text, dc_open)
    dc_body = text[dc_open + 1:dc_close]

    if re.search(r"\bminSdkVersion\s+\S+", dc_body):
        dc_body = re.sub(r"\bminSdkVersion\s+[^\n]+", "minSdkVersion 26", dc_body, count=1)
    else:
        dc_body = "\n        minSdkVersion 26\n" + dc_body

    dc_inject = (
        "\n        ndk {\n"
        '            abiFilters "arm64-v8a"\n'
        "        }\n"
        "        externalNativeBuild {\n"
        "            cmake {\n"
        '                cppFlags "-std=c++17"\n'
        '                arguments "-DANDROID=TRUE", "-DCMAKE_BUILD_TYPE=Release"\n'
        '                targets "othellosis_jni"\n'
        "            }\n"
        "        }\n"
    )
    text = text[:dc_open + 1] + dc_body + dc_inject + text[dc_close:]

    # 2. Inject externalNativeBuild path & packagingOptions inside android { ... }
    m_and = re.search(r"^android\s*\{", text, re.M)
    if not m_and:
        raise RuntimeError("Blok android { tidak ditemukan di android/app/build.gradle")
    and_open = text.find("{", m_and.start())
    and_close = find_block_end(text, and_open)

    ndk_line = f'    ndkVersion "{ndk_version}"\n' if ndk_version else ""
    and_inject = (
        "\n"
        + ndk_line
        + "    externalNativeBuild {\n"
        "        cmake {\n"
        '            path file("../../native/CMakeLists.txt")\n'
        "        }\n"
        "    }\n"
        "    packagingOptions {\n"
        "        jniLibs {\n"
        "            useLegacyPackaging = false\n"
        "        }\n"
        "    }\n"
    )
    text = text[:and_close] + and_inject + text[and_close:]

    # Sanity check brace balance
    find_block_end(text, text.find("{", m_and.start()))

    with open(path, "w", encoding="utf-8") as f:
        f.write(text)
    print(f"[OK] Berhasil mengonfigurasi {path}")


def patch_variables_gradle(path):
    if not os.path.exists(path):
        return
    with open(path, "r", encoding="utf-8") as f:
        text = f.read()
    text_new = re.sub(r"(minSdkVersion\s*=\s*)\d+", r"\g<1>26", text)
    if text_new != text:
        with open(path, "w", encoding="utf-8") as f:
            f.write(text_new)
        print(f"[OK] minSdkVersion diperbarui ke 26 di {path}")


def patch_gradle_props(path):
    if not os.path.exists(path):
        return
    with open(path, "r", encoding="utf-8") as f:
        text = f.read()
    if "org.gradle.jvmargs=" in text:
        text = re.sub(r"org\.gradle\.jvmargs=.*", "org.gradle.jvmargs=-Xmx4096m -Dfile.encoding=UTF-8", text)
    else:
        text += "\norg.gradle.jvmargs=-Xmx4096m -Dfile.encoding=UTF-8\n"
    with open(path, "w", encoding="utf-8") as f:
        f.write(text)
    print(f"[OK] Heap Gradle diatur ke 4 GB di {path}")


def strip_internet_permission(path):
    if not os.path.exists(path):
        return
    with open(path, "r", encoding="utf-8") as f:
        text = f.read()
    new_text, count = re.subn(
        r'\s*<uses-permission\s+android:name="android\.permission\.INTERNET"\s*/>',
        "",
        text,
    )
    if count > 0:
        with open(path, "w", encoding="utf-8") as f:
            f.write(new_text)
        print("[OK] Izin INTERNET dihapus dari AndroidManifest.xml (mode offline ketat).")
    else:
        print("[INFO] Izin INTERNET tidak ditemukan / sudah dihapus.")


def copy_java_sources():
    os.makedirs(JAVA_DST, exist_ok=True)
    for name in ("MainActivity.java", "GameDatabaseHelper.java", "OthellosisSenseiPlugin.java"):
        src = os.path.join(JAVA_SRC, name)
        dst = os.path.join(JAVA_DST, name)
        if not os.path.exists(src):
            raise FileNotFoundError(f"File plugin Java tidak ditemukan: {src}")
        shutil.copy2(src, dst)
        print(f"[OK] Disalin: {dst}")

    dup_kt = os.path.join(JAVA_DST, "MainActivity.kt")
    if os.path.exists(dup_kt):
        os.remove(dup_kt)
        print("[OK] MainActivity.kt duplikat dihapus.")


def copy_offline_assets():
    os.makedirs(SENSEI_ASSETS_DIR, exist_ok=True)
    copied_manual = []
    if os.path.isdir(OFFLINE_SRC_DIR):
        for root, _, filenames in os.walk(OFFLINE_SRC_DIR):
            for fn in filenames:
                if fn.lower().startswith("taruh_file_") or fn.lower().endswith(".md") or fn == ".keep":
                    continue
                src = os.path.join(root, fn)
                rel = os.path.relpath(src, OFFLINE_SRC_DIR)
                dst = os.path.join(SENSEI_ASSETS_DIR, rel)
                os.makedirs(os.path.dirname(dst), exist_ok=True)
                shutil.copy2(src, dst)
                copied_manual.append(rel)
    print(f"[OK] Aset manual disalin dari assets-offline/: {len(copied_manual)} file")

    # Salin otomatis aset asli hasil clone borassi/othello-sensei
    sensei_assets_src = os.path.join(ROOT, "native", "othello-sensei", "assets")
    copied_auto = 0

    eval_src = os.path.join(sensei_assets_src, "pattern_evaluator.dat")
    eval_dst = os.path.join(SENSEI_ASSETS_DIR, "pattern_evaluator.dat")
    if os.path.isfile(eval_src) and not os.path.exists(eval_dst):
        shutil.copy2(eval_src, eval_dst)
        copied_auto += 1
        print("[OK] Otomatis disalin: pattern_evaluator.dat -> assets/sensei/")

    thor_src_dir = os.path.join(sensei_assets_src, "archive", "Thor")
    thor_dst_dir = os.path.join(SENSEI_ASSETS_DIR, "thor")  # huruf kecil agar cocok dengan plugin Java
    if os.path.isdir(thor_src_dir):
        os.makedirs(thor_dst_dir, exist_ok=True)
        for fn in sorted(os.listdir(thor_src_dir)):
            if fn.lower().endswith(".wtb"):
                src = os.path.join(thor_src_dir, fn)
                dst = os.path.join(thor_dst_dir, fn)
                if os.path.isfile(src) and not os.path.exists(dst):
                    shutil.copy2(src, dst)
                    copied_auto += 1
        print("[OK] Otomatis disalin database WTHOR -> assets/sensei/thor/")

    canon_src = os.path.join(sensei_assets_src, "archive", "sequence_canonicalizer.bin")
    canon_dst = os.path.join(SENSEI_ASSETS_DIR, "archive", "sequence_canonicalizer.bin")
    if os.path.isfile(canon_src) and not os.path.exists(canon_dst):
        os.makedirs(os.path.dirname(canon_dst), exist_ok=True)
        shutil.copy2(canon_src, canon_dst)
        copied_auto += 1
        print("[OK] Otomatis disalin: sequence_canonicalizer.bin -> assets/sensei/archive/")

    print(f"[OK] Total aset otomatis dari borassi/othello-sensei: {copied_auto} file")

    for name in ("NOTICE.txt", "SENSEI_APACHE_LICENSE.txt"):
        src = os.path.join(ROOT, name)
        if os.path.exists(src):
            shutil.copy2(src, os.path.join(ASSETS_DIR, name))
            print(f"[OK] Lisensi disalin ke assets/: {name}")


def main():
    if not os.path.isdir(ANDROID_DIR):
        print("[GAGAL] Folder android/ belum ada. Jalankan `npx cap add android` terlebih dahulu.")
        sys.exit(1)

    ndk_version = os.environ.get("OTHELLOSIS_NDK_VERSION", "").strip()
    strict_offline = os.environ.get("OFFLINE_STRICT_MANIFEST", "true").lower() == "true"

    copy_java_sources()
    patch_build_gradle(BUILD_GRADLE, ndk_version=ndk_version)
    patch_variables_gradle(VARS_GRADLE)
    patch_gradle_props(GRADLE_PROPS)
    copy_offline_assets()
    if strict_offline:
        strip_internet_permission(MANIFEST)
    print("[SELESAI] Konfigurasi otomatis Android selesai.")


if __name__ == "__main__":
    main()
