#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
mcp_probe.py —— 探测 Unreal Engine 5.9 编辑器自带的 MCP 服务是否可连。

UE 5.8 起内置 Epic 官方的 ModelContextProtocol 插件，5.9 默认随编辑器启动，
默认地址 http://127.0.0.1:8000/mcp（端口和路径可在
Editor Preferences → Agentic Workflows → Model Context Protocol 里改）。

这个脚本只做一件事：发一次 MCP initialize 握手，把对方回了什么原样告诉你。
它不调用任何工具、不读也不写任何 UE 文件，纯只读探测。

用法：
    python3 tools/mcp_probe.py                      # 探测默认地址
    python3 tools/mcp_probe.py --url http://127.0.0.1:8001/mcp
    python3 tools/mcp_probe.py --json               # 机器可读
    python3 tools/mcp_probe.py --self-test          # 自测：起一个本地假 MCP 服务来验证协议实现

退出码：
    0 = 握手成功，对方是 MCP 服务
    3 = 连不上（端口没服务 / 编辑器没开）
    4 = 连上了，但对方不像 MCP 服务（状态码或响应体不对）
    1 = 自测失败

为什么带 --self-test：
    本机没有 UE（维护者的机器是 8 GB 的 M2，低于 UE 5.9 最低 16 GB 要求），
    真机握手跑不了。但“协议实现对不对”不该依赖一台能跑 UE 的电脑，
    所以内置一个假 MCP 服务，把 JSON 和 SSE 两种真实响应形式都跑一遍。
"""

import argparse
import json
import socket
import sys
import threading
import urllib.error
import urllib.request
from http.server import BaseHTTPRequestHandler, HTTPServer

DEFAULT_URL = "http://127.0.0.1:8000/mcp"
# 用的协议版本；服务端一般会回它自己支持的那个，不一致不算失败，如实记录即可
PROTOCOL_VERSION = "2025-06-18"
TIMEOUT = 8


def build_initialize_request(req_id=1):
    """构造一个最小的 MCP initialize 请求。"""
    return {
        "jsonrpc": "2.0",
        "id": req_id,
        "method": "initialize",
        "params": {
            "protocolVersion": PROTOCOL_VERSION,
            "capabilities": {},
            "clientInfo": {"name": "EditBridge-Probe", "version": "0.1.5"},
        },
    }


def parse_mcp_body(content_type, raw_text):
    """
    解析 MCP 的响应体，返回 (消息字典 或 None, 说明)。
    MCP 的 Streamable HTTP 允许两种回法：
      - application/json：直接一个 JSON 对象
      - text/event-stream：SSE，真正的内容在 data: 行里
    有些服务端 Content-Type 标得不准，所以 body 以 data: 开头也按 SSE 处理。
    """
    text = (raw_text or "").strip()
    if not text:
        return None, "响应体是空的"

    looks_sse = ("text/event-stream" in (content_type or "")) or text.startswith(("data:", "event:"))
    if looks_sse:
        # 逐行找 data: ，取第一条能解析成 JSON 的
        for line in text.splitlines():
            line = line.strip()
            if not line.startswith("data:"):
                continue
            payload = line[len("data:"):].strip()
            if not payload or payload == "[DONE]":
                continue
            try:
                return json.loads(payload), "SSE"
            except ValueError:
                continue
        return None, "看起来是 SSE，但没有一条 data: 能解析成 JSON"

    try:
        return json.loads(text), "JSON"
    except ValueError:
        return None, "响应既不是 JSON 也不是 SSE"


def probe(url, timeout=TIMEOUT):
    """
    向 MCP 端点发一次 initialize，返回结果字典。
    所有失败都变成可读字段，不抛异常——探测工具不该因为对方没开就崩。
    """
    payload = build_initialize_request()
    body = json.dumps(payload).encode("utf-8")
    headers = {
        "Content-Type": "application/json",
        # 两个都声明，服务端爱回哪种都行
        "Accept": "application/json, text/event-stream",
        "User-Agent": "EditBridge-Probe/0.1.5",
    }
    req = urllib.request.Request(url, data=body, headers=headers, method="POST")

    result = {
        "ok": False,
        "endpoint": url,
        "http_status": None,
        "content_type": None,
        "session_id": None,
        "transport": None,
        "protocol_version": None,
        "server_info": None,
        "capabilities": None,
        "error": None,
        "raw_snippet": None,
    }

    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            result["http_status"] = resp.status
            result["content_type"] = resp.headers.get("Content-Type")
            # Streamable HTTP 的会话号，后续请求要带上；这里只记录，用来判断对方实现得全不全
            result["session_id"] = resp.headers.get("Mcp-Session-Id")
            raw = resp.read().decode("utf-8", "replace")
    except urllib.error.HTTPError as e:
        # 能收到状态码说明端口上确实有服务，只是它不接受我们这次请求
        result["http_status"] = e.code
        result["content_type"] = e.headers.get("Content-Type") if e.headers else None
        raw = ""
        try:
            raw = e.read().decode("utf-8", "replace")
        except Exception:
            pass
        result["raw_snippet"] = raw[:400] if raw else None
        result["error"] = "服务端返回 HTTP %d，拒绝或无法处理 initialize" % e.code
        return result
    except (urllib.error.URLError, ConnectionError, socket.timeout, TimeoutError) as e:
        reason = getattr(e, "reason", e)
        result["error"] = "连不上 %s（%s）——端口上没有服务，通常是编辑器没开，或 MCP 服务没启动" % (url, reason)
        return result

    message, how = parse_mcp_body(result["content_type"], raw)
    result["transport"] = how
    result["raw_snippet"] = raw[:400]

    if message is None:
        result["error"] = "响应无法解析：%s" % how
        return result

    # JSON-RPC 错误对象
    if "error" in message and message.get("error"):
        result["error"] = "服务端回了 JSON-RPC 错误：%s" % json.dumps(message["error"], ensure_ascii=False)
        return result

    payload_result = message.get("result") or {}
    result["protocol_version"] = payload_result.get("protocolVersion")
    result["server_info"] = payload_result.get("serverInfo")
    result["capabilities"] = payload_result.get("capabilities")
    result["ok"] = result["server_info"] is not None or result["protocol_version"] is not None

    if not result["ok"]:
        result["error"] = "对方回了 JSON，但不是 MCP initialize 的结构"
    return result


# ---------------- 自测用的假 MCP 服务器 ----------------

class _FakeMCPHandler(BaseHTTPRequestHandler):
    """按 mode 决定用 JSON 还是 SSE 回 initialize。"""
    mode = "json"
    protocol = "HTTP/1.1"

    def do_POST(self):
        length = int(self.headers.get("Content-Length", 0) or 0)
        raw_body = self.rfile.read(length)
        try:
            req = json.loads(raw_body.decode("utf-8"))
        except ValueError:
            req = {}

        resp = {
            "jsonrpc": "2.0",
            "id": req.get("id"),
            "result": {
                "protocolVersion": PROTOCOL_VERSION,
                "capabilities": {"tools": {"listChanged": False}},
                "serverInfo": {"name": "FakeUnrealMCP", "version": "5.9.0"},
            },
        }

        if self.mode == "sse":
            body = ("event: message\ndata: " + json.dumps(resp) + "\n\n").encode("utf-8")
            ctype = "text/event-stream"
        else:
            body = json.dumps(resp).encode("utf-8")
            ctype = "application/json"

        self.send_response(200)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Mcp-Session-Id", "fake-session-123")
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *args):
        pass  # 自测时不要刷屏


def _start_fake_server(mode):
    """在随机空闲端口上起一个假 MCP 服务，返回 (server, url, thread)。"""
    handler = type("Handler", (_FakeMCPHandler,), {"mode": mode})
    server = HTTPServer(("127.0.0.1", 0), handler)
    port = server.server_address[1]
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    return server, "http://127.0.0.1:%d/mcp" % port, thread


def _free_port():
    """找一个当前没人监听的端口，用来测“连不上”的分支。"""
    s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    s.bind(("127.0.0.1", 0))
    port = s.getsockname()[1]
    s.close()
    return port


def run_self_test():
    """
    3 个用例，全部本地完成，不要求装 UE：
      1. JSON 响应 → 能解析出 serverInfo
      2. SSE 响应 → 同样能解析（这是 MCP Streamable HTTP 常见的回法）
      3. 端口没服务 → 明确报“连不上”，而不是崩掉
    """
    cases = []

    # 用例 1 / 2：真实起 HTTP 服务，真发请求、真解析
    for mode, label in (("json", "JSON 响应可解析"), ("sse", "SSE 响应可解析")):
        server, url, thread = _start_fake_server(mode)
        try:
            r = probe(url, timeout=3)
            ok = (r["ok"] is True
                  and r["server_info"] and r["server_info"].get("name") == "FakeUnrealMCP"
                  and r["session_id"] == "fake-session-123")
            cases.append((label, ok, "server=%s transport=%s" % (
                (r["server_info"] or {}).get("name"), r["transport"])))
        finally:
            server.shutdown()
            server.server_close()
            thread.join(timeout=2)

    # 用例 3：连不上时要给出人话，并且 ok=False
    port = _free_port()
    r = probe("http://127.0.0.1:%d/mcp" % port, timeout=2)
    cases.append(("端口无服务时报错不崩", (r["ok"] is False and bool(r["error"])),
                  (r["error"] or "")[:50]))

    failed = 0
    for name, ok, detail in cases:
        print("%s  %s   (%s)" % ("PASS" if ok else "FAIL", name, detail))
        if not ok:
            failed += 1
    print()
    print("%d/%d 通过" % (len(cases) - failed, len(cases)))
    return 1 if failed else 0


def main():
    parser = argparse.ArgumentParser(description="探测 UE 5.9 自带 MCP 服务是否可连")
    parser.add_argument("--url", default=DEFAULT_URL, help="MCP 端点，默认 %s" % DEFAULT_URL)
    parser.add_argument("--json", action="store_true", help="输出 JSON")
    parser.add_argument("--timeout", type=int, default=TIMEOUT, help="超时秒数，默认 8")
    parser.add_argument("--self-test", action="store_true", help="跑内置自测，不依赖本机是否装了 UE")
    args = parser.parse_args()

    if args.self_test:
        return run_self_test()

    r = probe(args.url, timeout=args.timeout)

    if args.json:
        print(json.dumps(r, ensure_ascii=False, indent=2))
    else:
        print("端点        %s" % r["endpoint"])
        if r["ok"]:
            print("结果        握手成功")
            print("服务        %s %s" % (r["server_info"].get("name"), r["server_info"].get("version")))
            print("协议版本    %s" % r["protocol_version"])
            print("传输        %s（HTTP %s）" % (r["transport"], r["http_status"]))
            if r["session_id"]:
                print("会话        %s" % r["session_id"])
            caps = r["capabilities"] or {}
            print("能力        %s" % (", ".join(sorted(caps.keys())) or "（未声明）"))
        else:
            print("结果        未连上")
            if r["http_status"]:
                print("HTTP        %s" % r["http_status"])
            print("原因        %s" % r["error"])
            if r["raw_snippet"]:
                print("响应片段    %s" % r["raw_snippet"].replace("\n", " ")[:200])

    if r["ok"]:
        return 0
    # 收到 HTTP 状态码 = 端口上有东西，只是不对；没状态码 = 根本没服务
    return 4 if r["http_status"] else 3


if __name__ == "__main__":
    sys.exit(main())
