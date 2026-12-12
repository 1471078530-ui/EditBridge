# -*- coding: utf-8 -*-
"""
本地通信层。

结构：
    浏览器/EditBridge  --HTTP-->  _Handler  --队列-->  _pump（Blender 主线程）
                                                              |
                                                           ops.run

为什么绕一圈队列：bpy 只能在主线程碰。HTTP 请求跑在后台线程里，
如果直接在里面建物体，轻则报错，重则把 Blender 搞崩。

节奏：一个 tick 只取一条命令。这样多个零件下发时，你能看见它们一个个出现，
而不是一瞬间全冒出来——浮层上的"加载中"才有意义。

安全：只绑定 127.0.0.1，每个请求都要带 X-EditBridge-Token，
令牌存在 ~/.editbridge/blender_token，和 EditBridge 服务端共用同一个文件。
"""

import http.server
import json
import os
import queue
import socket
import threading
import time
import uuid

import bpy

from . import ops
from . import overlay

PORT = 9877
TOKEN_DIR = os.path.join(os.path.expanduser("~"), ".editbridge")
TOKEN_FILE = os.path.join(TOKEN_DIR, "blender_token")

_queue = queue.Queue()
_pending = {}
_lock = threading.Lock()
_server = None
_thread = None
_token = None


# ---------------------------------------------------------------- 令牌

def _load_token():
    """读令牌；没有就生成一个 16 位十六进制的，权限 600。"""
    global _token
    if _token:
        return _token
    try:
        os.makedirs(TOKEN_DIR, exist_ok=True)
        if os.path.exists(TOKEN_FILE):
            with open(TOKEN_FILE, "r", encoding="utf-8") as f:
                t = f.read().strip()
            if len(t) >= 8:
                _token = t
                return t
        t = uuid.uuid4().hex[:16]
        with open(TOKEN_FILE, "w", encoding="utf-8") as f:
            f.write(t)
        try:
            os.chmod(TOKEN_FILE, 0o600)
        except Exception:
            pass
        _token = t
        return t
    except Exception:
        # 写不了文件也不能让插件起不来：退化成一个内存令牌
        _token = uuid.uuid4().hex[:16]
        return _token


# ---------------------------------------------------------------- 主线程消费

def _pump():
    """Blender 定时器回调：一次一条。"""
    try:
        rid, cmd, params, final = _queue.get_nowait()
    except queue.Empty:
        return 0.05

    try:
        result = ops.run(cmd, params)
        payload = {"ok": True, "result": result}
    except Exception as e:
        payload = {"ok": False, "error": str(e)}

    # 注意：这里只取值、不弹出。弹出交给 _submit 做，
    # 否则请求线程醒来时找不到自己那条，会误报"内部错误"。
    with _lock:
        item = _pending.get(rid)
    if item is not None:
        item["payload"] = payload
        item["event"].set()

    # 最后一条跑完才切到"完成"，中间一直显示加载中
    if final:
        if payload["ok"]:
            overlay.show_success()
        else:
            overlay.show_error(detail=str(payload.get("error", ""))[:40])

    return 0.10


def _submit(cmd, params, final=False, timeout=30.0):
    """后台线程调用：入队，然后等主线程执行完。"""
    rid = uuid.uuid4().hex
    ev = threading.Event()
    with _lock:
        _pending[rid] = {"event": ev, "payload": None}
    _queue.put((rid, cmd, params or {}, final))
    if not ev.wait(timeout):
        with _lock:
            _pending.pop(rid, None)
        raise TimeoutError("Blender 主线程没有响应（可能被模态窗口挡住了）")
    with _lock:
        item = _pending.pop(rid, None)
    return item["payload"] if item else {"ok": False, "error": "内部错误"}


# ---------------------------------------------------------------- HTTP

class _Handler(http.server.BaseHTTPRequestHandler):

    server_version = "EditBridgeBlender/0.1.0"

    def log_message(self, fmt, *args):
        # 别把每个请求都写进 Blender 的终端
        pass

    def _reply(self, code, obj):
        body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        try:
            self.wfile.write(body)
        except Exception:
            pass

    def _token_ok(self):
        got = self.headers.get("X-EditBridge-Token", "")
        return got and got == _load_token()

    def do_GET(self):
        if self.path.split("?")[0] == "/ping":
            if not self._token_ok():
                self._reply(401, {"ok": False, "error": "令牌错误"})
                return
            self._reply(200, {
                "ok": True,
                "addon": "editbridge_blender",
                "version": "0.1.0",
                "blender": bpy.app.version_string,
                "busy": overlay.is_busy(),
            })
            return
        self._reply(404, {"ok": False, "error": "not found"})

    def do_POST(self):
        path = self.path.split("?")[0]
        if path not in ("/exec", "/hide"):
            self._reply(404, {"ok": False, "error": "not found"})
            return
        if not self._token_ok():
            self._reply(401, {"ok": False, "error": "令牌错误"})
            return

        try:
            length = int(self.headers.get("Content-Length") or 0)
            raw = self.rfile.read(length) if length else b"{}"
            body = json.loads(raw.decode("utf-8") or "{}")
        except Exception:
            self._reply(400, {"ok": False, "error": "请求体不是合法 JSON"})
            return

        if path == "/hide":
            overlay.hide()
            self._reply(200, {"ok": True})
            return

        cmd = body.get("cmd")
        params = body.get("params") or {}
        final = bool(body.get("final"))
        if not cmd:
            self._reply(400, {"ok": False, "error": "缺少 cmd"})
            return

        if not overlay.is_busy():
            overlay.show_loading()

        # 首次渲染要编译着色器，给足时间；其余命令 30 秒足够
        budget = 180.0 if cmd == "render" else 30.0
        try:
            payload = _submit(cmd, params, final=final, timeout=budget)
        except TimeoutError as e:
            overlay.show_error(detail="超时")
            self._reply(504, {"ok": False, "error": str(e)})
            return
        except Exception as e:
            overlay.show_error(detail=str(e)[:40])
            self._reply(500, {"ok": False, "error": str(e)})
            return

        self._reply(200 if payload.get("ok") else 400, payload)


class _Server(http.server.ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True

    def server_bind(self):
        # 明确只绑本机，不做局域网服务
        self.socket.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        super().server_bind()


# ---------------------------------------------------------------- 启停

def start():
    """注册定时器并起 HTTP 线程；端口被占用时静默放弃，不打扰用户。"""
    global _server, _thread
    _load_token()
    try:
        if not bpy.app.timers.is_registered(_pump):
            bpy.app.timers.register(_pump, first_interval=0.1, persistent=True)
    except Exception:
        pass

    if _server is not None:
        return
    try:
        _server = _Server(("127.0.0.1", PORT), _Handler)
        _thread = threading.Thread(target=_server.serve_forever,
                                   name="editbridge-bridge", daemon=True)
        _thread.start()
        overlay.show_success(title="EditBridge 已就绪", detail="127.0.0.1:" + str(PORT))
        print("[EditBridge] Blender 桥接已启动 → 127.0.0.1:%d" % PORT)
    except OSError as e:
        _server = None
        print("[EditBridge] 端口 %d 起不来：%s（不影响 Blender 使用）" % (PORT, e))


def stop():
    global _server, _thread
    try:
        if bpy.app.timers.is_registered(_pump):
            bpy.app.timers.unregister(_pump)
    except Exception:
        pass
    if _server is not None:
        try:
            _server.shutdown()
            _server.server_close()
        except Exception:
            pass
        _server = None
    _thread = None
    overlay.hide()
