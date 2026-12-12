#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
detect_ue.py —— 探测本机是否安装了 Unreal Engine，以及是不是 5.9。

只做检测，不启动任何程序、不写入任何 UE 文件。
纯 Python 标准库，macOS / Windows / Linux 都能跑。

用法：
    python3 tools/detect_ue.py                # 人类可读报告
    python3 tools/detect_ue.py --json         # 机器可读 JSON（给上层程序用）
    python3 tools/detect_ue.py --path /数据/UE_5.9   # 额外指定一个安装根目录
    python3 tools/detect_ue.py --want 5.9     # 指定要匹配的版本（默认 5.9）
    python3 tools/detect_ue.py --self-test    # 自测：不需要装 UE，几分钟内验证逻辑

退出码：
    0 = 找到了目标版本（--self-test 时表示全部用例通过）
    2 = 没找到目标版本（未安装，或装的是别的版本）
    1 = 探测过程本身出错 / 自测失败

检测顺序（先快后慢，任何一步命中都不影响后面继续补充信息）：
    1. Epic Games Launcher 的安装清单 LauncherInstalled.dat —— 最权威，
       它记录的是 Launcher 真正装过的引擎和路径，用户装在哪个盘都在里面
    2. 各平台常见安装根目录下的 UE_* 目录
    3. 每个候选目录读 Engine/Build/Build.version —— 精确到 5.9.x 的唯一依据
    4. 检查 UnrealEditor 可执行文件是否真的在（目录残骸不算安装）

注意：只有 Build.version 里的主次版本号才算“版本确认”。
光看到一个叫 UE_5.9 的空目录，不会被当成已安装。

为什么带 --self-test：
    维护者的机器是 8 GB 内存的 M2，低于 UE 5.9 官方最低要求（16 GB），
    装不下引擎。为了不让“检测逻辑对不对”必须依赖一台能跑 UE 的机器，
    这里用临时假目录把 4 种真实场景跑一遍，任何机器都能验证。
"""

import argparse
import datetime
import json
import os
import platform
import shutil
import sys
import tempfile

# 目标版本，写死一个默认值，命令行可覆盖
DEFAULT_WANT = "5.9"


def launcher_manifest_paths():
    """返回各平台 Epic Launcher 安装清单的候选路径。"""
    home = os.path.expanduser("~")
    sysname = platform.system()
    paths = []
    if sysname == "Darwin":
        paths.append(os.path.join(home, "Library/Application Support/Epic/UnrealEngineLauncher/LauncherInstalled.dat"))
        paths.append("/Users/Shared/Epic/UnrealEngineLauncher/LauncherInstalled.dat")
    elif sysname == "Windows":
        program_data = os.environ.get("PROGRAMDATA", r"C:\ProgramData")
        paths.append(os.path.join(program_data, "Epic", "UnrealEngineLauncher", "LauncherInstalled.dat"))
    else:
        paths.append(os.path.join(home, ".config/Epic/UnrealEngineLauncher/LauncherInstalled.dat"))
        paths.append("/var/lib/Epic/UnrealEngineLauncher/LauncherInstalled.dat")
    return paths


def common_engine_roots():
    """返回各平台常见的引擎安装根目录（里面通常直接放 UE_5.x）。"""
    home = os.path.expanduser("~")
    sysname = platform.system()
    roots = []
    if sysname == "Darwin":
        roots += [
            "/Users/Shared/Epic Games",   # Launcher 默认位置
            "/Applications/Epic Games",
            os.path.join(home, "Epic Games"),
            os.path.join(home, "UnrealEngine"),
        ]
    elif sysname == "Windows":
        roots += [
            r"C:\Program Files\Epic Games",
            r"D:\Epic Games",
            r"E:\Epic Games",
            os.path.join(home, "Epic Games"),
        ]
    else:
        roots += [
            os.path.join(home, "Epic Games"),
            os.path.join(home, "UnrealEngine"),
            "/opt/UnrealEngine",
            "/usr/local/UnrealEngine",
        ]
    return roots


def read_build_version(engine_root):
    """
    读 Engine/Build/Build.version，返回 (版本字符串, 原始字典)。
    读不到就返回 (None, None) —— 说明这个目录不是完整的引擎。
    """
    path = os.path.join(engine_root, "Engine", "Build", "Build.version")
    try:
        with open(path, "r", encoding="utf-8") as f:
            data = json.load(f)
    except (OSError, ValueError):
        return None, None
    major = data.get("MajorVersion")
    minor = data.get("MinorVersion")
    patch = data.get("PatchVersion", 0)
    if major is None or minor is None:
        return None, data
    return "%s.%s.%s" % (major, minor, patch), data


def find_editor_binary(engine_root):
    """
    找 UnrealEditor 可执行文件。
    macOS 上是 .app 里的二进制，Windows 是 exe，Linux 是裸文件。
    找到返回路径，找不到返回 None。
    """
    sysname = platform.system()
    if sysname == "Darwin":
        candidates = ["Engine/Binaries/Mac/UnrealEditor.app/Contents/MacOS/UnrealEditor"]
    elif sysname == "Windows":
        candidates = [
            "Engine/Binaries/Win64/UnrealEditor.exe",
            "Engine/Binaries/Win64/UnrealEditor-Cmd.exe",
        ]
    else:
        candidates = ["Engine/Binaries/Linux/UnrealEditor"]
    for rel in candidates:
        full = os.path.join(engine_root, rel)
        if os.path.isfile(full):
            return full
    return None


def looks_like_engine(path):
    """粗筛：有 Engine/Build/Build.version 或 UnrealEditor 才算引擎目录。"""
    if not os.path.isdir(path):
        return False
    if os.path.isfile(os.path.join(path, "Engine", "Build", "Build.version")):
        return True
    return find_editor_binary(path) is not None


def scan_root(root):
    """
    扫一个根目录：
      - 如果根本身就是引擎目录，直接收下
      - 否则看它下面的一级子目录（UE_5.9、UE_5.5、UnrealEngine 之类）
    只扫一层，不递归全盘，避免把机器拖死。
    """
    found = []
    if looks_like_engine(root):
        found.append(root)
        return found
    try:
        entries = sorted(os.listdir(root))
    except OSError:
        return found
    for name in entries:
        child = os.path.join(root, name)
        if looks_like_engine(child):
            found.append(child)
    return found


def read_launcher_manifest(path):
    """读 Launcher 清单，返回 [(安装路径, AppName, AppVersion)]。文件不存在返回空表。"""
    try:
        with open(path, "r", encoding="utf-8") as f:
            data = json.load(f)
    except (OSError, ValueError):
        return []
    out = []
    for item in data.get("InstallationList", []) or []:
        loc = item.get("InstallLocation")
        if loc:
            out.append((loc, item.get("AppName", ""), item.get("AppVersion", "")))
    return out


def describe(engine_root, want):
    """给一个引擎目录做完整描述：版本、编辑器可执行、是否目标版本。"""
    version, raw = read_build_version(engine_root)
    editor = find_editor_binary(engine_root)
    root_name = os.path.basename(engine_root.rstrip("/\\"))
    return {
        "path": engine_root,
        "dir_name": root_name,
        "version": version,                      # None 表示没读到版本文件
        "is_complete": version is not None and editor is not None,
        "editor": editor,
        "branch": (raw or {}).get("BranchName"),
        "changelist": (raw or {}).get("Changelist"),
        "matches_want": bool(version and ".".join(version.split(".")[:2]) == want),
        "version_source": "Engine/Build/Build.version" if version else None,
    }


def probe(extra_roots, want):
    """
    真正的探测流程，返回结果字典。
    抽成独立函数是为了让 --self-test 能直接调用同一套逻辑，
    而不是复制一份，避免“测的和跑的不是一份代码”。
    """
    checked_sources = []   # 记录查过哪些地方，方便排查“为什么没找到”
    candidates = []        # (路径, 来源说明)

    # 第一步：Launcher 清单 —— 最权威，用户装在哪个盘都能知道
    for manifest in launcher_manifest_paths():
        exists = os.path.isfile(manifest)
        checked_sources.append({"type": "launcher_manifest", "path": manifest, "exists": exists})
        if not exists:
            continue
        for loc, app_name, app_version in read_launcher_manifest(manifest):
            candidates.append((loc, "Epic Launcher 清单（%s %s）" % (app_name, app_version)))

    # 第二步：常见安装根 + 用户额外指定的路径
    for root in common_engine_roots() + list(extra_roots):
        exists = os.path.isdir(root)
        checked_sources.append({"type": "common_root", "path": root, "exists": exists})
        if not exists:
            continue
        for hit in scan_root(root):
            candidates.append((hit, "常见安装根：%s" % root))

    # 第三步：去重后逐个确认版本和可执行文件
    seen = set()
    installations = []
    for path, source in candidates:
        real = os.path.realpath(path)
        if real in seen:
            continue
        seen.add(real)
        if not os.path.isdir(real):
            continue
        info = describe(real, want)
        info["source"] = source
        installations.append(info)

    matches = [i for i in installations if i["matches_want"]]
    usable = [i for i in matches if i["is_complete"]]   # 版本对上且编辑器真的在

    return {
        "checked_at": datetime.datetime.now().isoformat(timespec="seconds"),
        "platform": "%s %s %s" % (platform.system(), platform.release(), platform.machine()),
        "want_version": want,
        "installed_any": len(installations) > 0,
        "want_installed": len(matches) > 0,
        "want_usable": len(usable) > 0,
        "installations": installations,
        "sources_checked": checked_sources,
    }


# ---------------- 自测 ----------------

def _make_fake_engine(parent, dir_name, version, with_editor=True):
    """
    造一个假引擎目录，结构按真实引擎来：
        <parent>/<dir_name>/Engine/Build/Build.version
        <parent>/<dir_name>/Engine/Binaries/<平台>/UnrealEditor(...)
    version 传 None 时只造空目录，用来测“目录名骗人”的情况。
    """
    root = os.path.join(parent, dir_name)
    if version is None:
        os.makedirs(root, exist_ok=True)
        return root

    build_dir = os.path.join(root, "Engine", "Build")
    os.makedirs(build_dir, exist_ok=True)
    major, minor, patch = version.split(".")
    with open(os.path.join(build_dir, "Build.version"), "w", encoding="utf-8") as f:
        json.dump({
            "MajorVersion": int(major),
            "MinorVersion": int(minor),
            "PatchVersion": int(patch),
            "BranchName": "++UE5+Release-%s.%s" % (major, minor),
            "Changelist": 41000000,
            "IsPromotedBuild": 1,
        }, f)

    if with_editor:
        sysname = platform.system()
        if sysname == "Darwin":
            rel = "Engine/Binaries/Mac/UnrealEditor.app/Contents/MacOS/UnrealEditor"
        elif sysname == "Windows":
            rel = "Engine/Binaries/Win64/UnrealEditor.exe"
        else:
            rel = "Engine/Binaries/Linux/UnrealEditor"
        full = os.path.join(root, rel)
        os.makedirs(os.path.dirname(full), exist_ok=True)
        with open(full, "w", encoding="utf-8") as f:
            f.write("fake binary for tests\n")
        try:
            os.chmod(full, 0o755)
        except OSError:
            pass
    return root


def run_self_test(want=DEFAULT_WANT):
    """
    4 个用例，全部在临时目录里跑，不碰真实安装，也不要求本机有 UE。
    每个用例都断言“应该是什么结果”，任何一条不符合就整体失败。
    """
    cases = []
    tmp = tempfile.mkdtemp(prefix="ue_detect_selftest_")
    try:
        # 用例 1：名字叫 UE_5.9，但里面是空的 —— 必须判为未安装
        d1 = os.path.join(tmp, "case_empty")
        os.makedirs(d1, exist_ok=True)
        _make_fake_engine(d1, "UE_5.9", None)
        r1 = probe([d1], want)
        cases.append(("空壳目录不算安装", not r1["installed_any"] and r1["want_usable"] is False,
                      "installed_any=%s" % r1["installed_any"]))

        # 用例 2：完整的 5.9.0 —— 必须识别出版本、判为可用
        d2 = os.path.join(tmp, "case_59")
        os.makedirs(d2, exist_ok=True)
        _make_fake_engine(d2, "UE_5.9", "5.9.0")
        r2 = probe([d2], want)
        ok2 = (r2["want_usable"] is True
               and r2["installations"]
               and r2["installations"][0]["version"] == "5.9.0")
        cases.append(("识别 5.9.0 为可用", ok2,
                      "version=%s" % (r2["installations"][0]["version"] if r2["installations"] else None)))

        # 用例 3：完整的 5.8.2 —— 装的是别的版本，不能冒充 5.9
        d3 = os.path.join(tmp, "case_58")
        os.makedirs(d3, exist_ok=True)
        _make_fake_engine(d3, "UE_5.8", "5.8.2")
        r3 = probe([d3], want)
        ok3 = (r3["installed_any"] is True
               and r3["want_installed"] is False
               and r3["want_usable"] is False)
        cases.append(("5.8.2 不被当成 5.9", ok3,
                      "installed_any=%s want_installed=%s" % (r3["installed_any"], r3["want_installed"])))

        # 用例 4：有版本文件但没有编辑器二进制 —— 目录不完整，不能判为可用
        d4 = os.path.join(tmp, "case_half")
        os.makedirs(d4, exist_ok=True)
        _make_fake_engine(d4, "UE_5.9", "5.9.1", with_editor=False)
        r4 = probe([d4], want)
        ok4 = (r4["want_installed"] is True and r4["want_usable"] is False)
        cases.append(("缺编辑器不算可用", ok4,
                      "want_installed=%s want_usable=%s" % (r4["want_installed"], r4["want_usable"])))
    finally:
        shutil.rmtree(tmp, ignore_errors=True)

    failed = 0
    for name, ok, detail in cases:
        print("%s  %s   (%s)" % ("PASS" if ok else "FAIL", name, detail))
        if not ok:
            failed += 1
    print()
    print("%d/%d 通过" % (len(cases) - failed, len(cases)))
    return 1 if failed else 0


def main():
    parser = argparse.ArgumentParser(description="检测本机 Unreal Engine 安装情况")
    parser.add_argument("--want", default=DEFAULT_WANT, help="要匹配的版本，默认 5.9")
    parser.add_argument("--json", action="store_true", help="输出 JSON")
    parser.add_argument("--path", action="append", default=[], help="额外检查的安装根目录，可多次指定")
    parser.add_argument("--self-test", action="store_true", help="跑内置自测，不依赖本机是否装了 UE")
    args = parser.parse_args()

    if args.self_test:
        return run_self_test(args.want)

    want = args.want
    result = probe(args.path, want)

    if args.json:
        print(json.dumps(result, ensure_ascii=False, indent=2))
    else:
        print("平台        %s" % result["platform"])
        print("目标版本    UE %s" % want)
        print()
        if not result["installations"]:
            print("结论        未安装任何 Unreal Engine")
            print("            （Launcher 清单为空，常见安装根下也没有引擎目录）")
        else:
            print("结论        找到 %d 处引擎安装" % len(result["installations"]))
            for i in result["installations"]:
                ver = i["version"] or "版本未知"
                mark = "★ 目标版本" if i["matches_want"] else ""
                print()
                print("  路径      %s" % i["path"])
                print("  版本      %s %s" % (ver, mark))
                print("  编辑器    %s" % (i["editor"] or "缺失（目录不完整）"))
                print("  来源      %s" % i["source"])
        if not result["want_usable"]:
            print()
            print("结论        UE %s 当前不可用（未安装或安装不完整），无法建立连接" % want)
        print()
        print("查过的位置：")
        for s in result["sources_checked"]:
            print("  [%s] %s" % ("有" if s["exists"] else "无", s["path"]))

    return 0 if result["want_usable"] else 2


if __name__ == "__main__":
    sys.exit(main())
