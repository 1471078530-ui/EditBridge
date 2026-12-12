#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
BLENDER-003 安全与稳定性验收脚本。

只打本机 127.0.0.1:9877，只做「该失败的要失败、该拒绝的要拒绝」的检查，
不会去测量你真实场景的尺寸，也不会覆盖任何 .blend。

用法（Blender 已开启 EditBridge 面板、9877 在听）：
    python3 test_security.py
全绿退出码 0，否则 1。可以用来自证一次改动没有把鉴权或白名单搞松。
"""

import json
import os
import socket
import sys
import urllib.error
import urllib.request

TOKEN_FILE = os.path.expanduser("~/.editbridge/blender_token")
BASE = "http://127.0.0.1:9877"

try:
    TOKEN = open(TOKEN_FILE, encoding="utf-8").read().strip()
except OSError:
    print("读不到令牌 %s，请先在 Blender 里启用 EditBridge 面板" % TOKEN_FILE)
    sys.exit(2)

_ok = 0
_fail = 0


def call(method, path, body=None, token=TOKEN, raw=None, timeout=60):
    req = urllib.request.Request(BASE + path, method=method)
    if token is not None:
        req.add_header("X-EditBridge-Token", token)
    data = None
    if raw is not None:
        data = raw
    elif body is not None:
        data = json.dumps(body).encode()
    if data is not None:
        req.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(req, data=data, timeout=timeout) as r:
            return r.status, json.loads(r.read().decode() or "{}")
    except urllib.error.HTTPError as e:
        try:
            return e.code, json.loads(e.read().decode() or "{}")
        except Exception:
            return e.code, {}
    except Exception as e:
        return "error: %s" % e, {}


def check(name, got, want):
    global _ok, _fail
    if got == want:
        _ok += 1
        print("  PASS  %-32s -> %s" % (name, got))
    else:
        _fail += 1
        print("  FAIL  %-32s -> %s（期望 %s）" % (name, got, want))


def raw_status(headers):
    """裸 socket 发请求，才能塞非 ASCII 请求头（urllib 会拦在编码那一步）"""
    s = socket.create_connection(("127.0.0.1", 9877), timeout=5)
    s.sendall(headers)
    head = s.recv(200).decode(errors="replace")
    s.close()
    return head.split("\r\n")[0].split(" ")[1] if head else "none"


def main():
    print("== 1. 鉴权 ==")
    check("无令牌 GET /ping", call("GET", "/ping", token=None)[0], 401)
    check("错令牌 GET /ping", call("GET", "/ping", token="deadbeef")[0], 401)
    check("空令牌 POST /exec", call("POST", "/exec", {}, token="")[0], 401)
    check("非 ASCII 令牌", raw_status(
        b"GET /ping HTTP/1.1\r\nHost: 127.0.0.1\r\nX-EditBridge-Token: "
        + "令牌".encode("utf-8") + b"\r\n\r\n"), "401")
    check("正确令牌 GET /ping", call("GET", "/ping")[0], 200)

    print("== 2. 请求体 ==")
    check("非法 JSON", call("POST", "/exec", raw=b"{not json")[0], 400)
    check("空对象缺 cmd", call("POST", "/exec", {})[0], 400)
    check("未知命令", call("POST", "/exec", {"cmd": "rm_rf"})[0], 400)
    # 声明 2 MB 却一个字节不发：必须被 Content-Length 上的闸门立刻拒掉
    check("超大 Content-Length", raw_status(
        ("POST /exec HTTP/1.1\r\nHost: 127.0.0.1\r\nX-EditBridge-Token: %s\r\n"
         "Content-Type: application/json\r\nContent-Length: 2000000\r\n\r\n" % TOKEN).encode()), "413")

    print("== 3. 路径与白名单 ==")
    check("相对路径 save", call("POST", "/exec", {"cmd": "save", "params": {"path": "a.blend"}})[0], 400)
    check("错误后缀 save", call("POST", "/exec", {"cmd": "save", "params": {"path": "/tmp/a.txt"}})[0], 400)
    check("父目录不存在", call("POST", "/exec", {"cmd": "save", "params": {"path": "/no/such/dir/a.blend"}})[0], 400)
    check("未知材质", call("POST", "/exec", {
        "cmd": "add_part", "params": {"shape": "cube", "name": "x", "material": "gold"}})[0], 400)

    print("== 4. 主线程与 timer 存活 ==")
    call("POST", "/exec", {"cmd": "clear", "params": {}})
    for i in range(5):
        st, _ = call("POST", "/exec", {"cmd": "add_part", "params": {
            "shape": "cube", "name": "sec%d" % i, "loc": [i * 0.5, 0, 0.3],
            "scale": [0.2, 0.2, 0.2], "material": "teal"}})
        check("第 %d 条 add_part" % (i + 1), st, 200)
    st, body = call("POST", "/exec", {"cmd": "status", "params": {}})
    check("5 条之后仍能响应", st, 200)
    check("物体数正确", body.get("result", {}).get("count"), 5)
    check("busy 是布尔", isinstance(body.get("result", {}).get("busy"), bool), True)

    print("== 5. 收尾 ==")
    call("POST", "/exec", {"cmd": "clear", "params": {}, "final": True})
    st, body = call("POST", "/exec", {"cmd": "status", "params": {}})
    check("清理后归零", body.get("result", {}).get("count"), 0)

    print("\n结果：%d 通过，%d 失败" % (_ok, _fail))
    return 0 if _fail == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
