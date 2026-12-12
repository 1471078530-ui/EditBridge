# -*- coding: utf-8 -*-
"""
视口右上角的状态浮层。

为什么不用 Blender 的 UI 面板：面板会占掉侧边栏位置，还要用户切 tab。
这里用 draw_handler 直接往 3D 视口上画，坐标以像素算，跟着窗口走。

三种状态：
    loading  琥珀色转圈 + 标题，底部一条来回跑的光带
    success  蓝色对勾 + 标题
    error    红色感叹号 + 标题
成功/失败浮层停留几秒后自己淡出，不需要用户点。

图形用 GPU 画（卡片、图标、进度条），文字用视口头栏的原生 UI 画：
4.5 里同一个视口只要有 GPU 绘制，blf 就一个字也不出，绕不开。
"""

import math
import os
import time
import traceback

import blf
import bpy

from gpu_extras.batch import batch_for_shader

# 颜色：跟 EditBridge 卡片保持一个调子，深底 + 细边
CARD_BG = (0.055, 0.062, 0.075, 0.92)
CARD_EDGE = (1.0, 1.0, 1.0, 0.10)
TEXT_MAIN = (0.94, 0.95, 0.97, 0.96)
TEXT_SUB = (0.68, 0.71, 0.77, 0.85)

AMBER = (0.95, 0.64, 0.22, 1.0)
BLUE = (0.23, 0.51, 0.96, 1.0)
RED = (0.94, 0.27, 0.27, 1.0)

CARD_W = 88.0
CARD_H = 56.0
MARGIN = 18.0
RADIUS = 14.0
# 往下让 52px，避开视口右上角那套导航球和 Options 下拉
TOP_OFFSET = 52.0

# 中文字体不是 Blender 自带的，得从系统里找；找不到就退回英文，不能显示方块。
# 注意 macOS 26 上 PingFang.ttc 已经不在 /System/Library/Fonts 下了，
# 稳定可用的是 Hiragino Sans GB 和 STHeiti。
FONT_CANDIDATES = (
    # macOS（Arial Unicode 是单文件 ttf，比 ttc 集合稳）
    "/System/Library/Fonts/Supplemental/Arial Unicode.ttf",
    "/System/Library/Fonts/Hiragino Sans GB.ttc",
    "/System/Library/Fonts/STHeiti Medium.ttc",
    "/System/Library/Fonts/Supplemental/Songti.ttc",
    # Windows
    "C:/Windows/Fonts/msyh.ttc",
    "C:/Windows/Fonts/msyhbd.ttc",
    "C:/Windows/Fonts/simhei.ttf",
    "C:/Windows/Fonts/simsun.ttc",
    # Linux
    "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
    "/usr/share/fonts/truetype/noto/NotoSansCJK-Regular.ttc",
    "/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc",
    "/usr/share/fonts/truetype/wqy/wqy-microhei.ttc",
)

_state = {
    "mode": "idle",     # idle / loading / success / error
    "title": "",
    "detail": "",
    "start": 0.0,       # 浮层出现的时间，用来算动画相位
    "expire": 0.0,      # 到这个时间开始淡出
}

_handle_card = None
_timer_on = False
_font_id = 0
_font_path = None


# ---------------------------------------------------------------- 对外接口

def show_loading(title="AI 生成 3D 模型加载中", detail=""):
    _enter("loading", title, detail, expire=0.0)


def show_success(title="生成完成", detail=""):
    _enter("success", title, detail, expire=time.time() + 2.4)


def show_error(title="生成失败", detail=""):
    _enter("error", title, detail, expire=time.time() + 4.0)


def hide():
    _state["mode"] = "idle"
    _stop_timer()


def is_busy():
    return _state["mode"] == "loading"


# ---------------------------------------------------------------- 内部

def _enter(mode, title, detail, expire):
    _state.update(mode=mode, title=title, detail=detail,
                  start=time.time(), expire=expire)
    _start_timer()


def _ensure_font():
    """加载一个能显示中文的字体；只加载一次。"""
    global _font_id, _font_path
    if _font_id:
        return _font_id
    for path in FONT_CANDIDATES:
        if not os.path.exists(path):
            continue
        try:
            fid = blf.load(path)
            if fid and fid > 0:
                _font_id = fid
                _font_path = path
                return fid
        except Exception:
            continue
    # 一个都没找到：用默认字体，界面文字自动退回英文
    _font_id = 0
    return 0


def _tick():
    """浮层活着的时候，每帧把视口标脏，让动画走起来。"""
    global _timer_on
    if _state["mode"] == "idle":
        _timer_on = False
        return None

    now = time.time()
    if _state["expire"] and now > _state["expire"] + 0.5:
        # 淡出结束，收工
        _state["mode"] = "idle"
        _timer_on = False
        _redraw()
        return None

    _redraw()
    return 0.033


def _start_timer():
    global _timer_on
    if _timer_on:
        return
    _timer_on = True
    bpy.app.timers.register(_tick, first_interval=0.01, persistent=True)


def _stop_timer():
    global _timer_on
    if _timer_on:
        _timer_on = False
        try:
            bpy.app.timers.unregister(_tick)
        except Exception:
            pass


def _redraw():
    """把每个 3D 视口标脏；窗口最小化或后台模式下静默跳过。"""
    try:
        wm = bpy.context.window_manager
        for win in wm.windows:
            for area in win.screen.areas:
                if area.type == "VIEW_3D":
                    area.tag_redraw()
    except Exception:
        pass


def _layout(region):
    """算出卡片位置和整体透明度；两个绘制回调共用，保证图形和文字对齐。"""
    now = time.time()
    alpha = 1.0
    if _state["expire"]:
        left = _state["expire"] + 0.45 - now
        if left < 0.45:
            alpha = max(0.0, left / 0.45)

    # 出现时从右侧滑入 10px，0.35 秒到位
    t = min(1.0, (now - _state["start"]) / 0.35)
    ease = 1.0 - (1.0 - t) ** 3
    x0 = region.width - MARGIN - CARD_W + (1.0 - ease) * 10.0
    y0 = region.height - MARGIN - CARD_H - TOP_OFFSET
    return x0, y0, alpha, now


# ---------------------------------------------------------------- 绘制：图形

def _rounded_points(x, y, w, h, r, seg=6):
    """圆角矩形的周界点，逆时针。"""
    r = max(0.0, min(r, w * 0.5, h * 0.5))
    pts = []
    corners = (
        (x + w - r, y + r, -90.0, 0.0),
        (x + w - r, y + h - r, 0.0, 90.0),
        (x + r, y + h - r, 90.0, 180.0),
        (x + r, y + r, 180.0, 270.0),
    )
    for cx, cy, a0, a1 in corners:
        for i in range(seg + 1):
            a = math.radians(a0 + (a1 - a0) * i / seg)
            pts.append((cx + r * math.cos(a), cy + r * math.sin(a)))
    return pts


def _fill(shader, verts, color):
    batch = batch_for_shader(shader, "TRI_FAN", {"pos": verts})
    shader.uniform_float("color", color)
    batch.draw(shader)


def _line(shader, verts, color, width=1.0, loop=False):
    if len(verts) < 2:
        return
    batch = batch_for_shader(shader, "LINE_LOOP" if loop else "LINE_STRIP",
                             {"pos": verts})
    shader.uniform_float("color", color)
    batch.draw(shader)


def _draw_card():
    if _state["mode"] == "idle":
        return
    try:
        region = bpy.context.region
        if region is None:
            return
        import gpu

        x0, y0, alpha, now = _layout(region)
        mode = _state["mode"]

        shader = gpu.shader.from_builtin("UNIFORM_COLOR")
        shader.bind()
        gpu.state.blend_set("ALPHA")

        # 卡片底
        pts = _rounded_points(x0, y0, CARD_W, CARD_H, RADIUS)
        _fill(shader, [(x0 + CARD_W / 2, y0 + CARD_H / 2)] + pts + [pts[0]],
              (CARD_BG[0], CARD_BG[1], CARD_BG[2], CARD_BG[3] * alpha))
        # 细边
        _line(shader, pts, (CARD_EDGE[0], CARD_EDGE[1], CARD_EDGE[2],
                            CARD_EDGE[3] * alpha), loop=True)

        accent = {"loading": AMBER, "success": BLUE, "error": RED}[mode]
        cx = x0 + CARD_W / 2
        cy = y0 + CARD_H / 2 + 6.0

        if mode == "loading":
            # 转圈：260° 的弧，随时间旋转
            r = 8.0
            arc = []
            phase = (now - _state["start"]) * 4.2
            for i in range(23):
                a = phase + math.radians(260.0) * i / 22.0
                arc.append((cx + r * math.cos(a), cy + r * math.sin(a)))
            _line(shader, arc, (accent[0], accent[1], accent[2], alpha), width=2.0)
        elif mode == "success":
            _line(shader, [(cx - 7, cy), (cx - 2, cy - 5), (cx + 7, cy + 5)],
                  (accent[0], accent[1], accent[2], alpha), width=2.2)
        else:
            _line(shader, [(cx, cy + 7), (cx, cy - 2)],
                  (accent[0], accent[1], accent[2], alpha), width=2.4)
            _line(shader, [(cx, cy - 6), (cx, cy - 7)],
                  (accent[0], accent[1], accent[2], alpha), width=2.4)

        # 底部状态条：加载中是来回跑的光带，完成是整条实色
        bar_x = x0 + 10.0
        bar_w = CARD_W - 20.0
        bar_y = y0 + 8.0
        bar_h = 2.4
        _fill(shader, [(bar_x, bar_y), (bar_x + bar_w, bar_y),
                       (bar_x + bar_w, bar_y + bar_h), (bar_x, bar_y + bar_h)],
              (1.0, 1.0, 1.0, 0.10 * alpha))

        if mode == "loading":
            head = ((now - _state["start"]) * 0.55) % 1.0
            seg_w = bar_w * 0.38
            left = bar_x + (bar_w - seg_w) * (0.5 - 0.5 * math.cos(head * math.tau))
            _fill(shader, [(left, bar_y), (left + seg_w, bar_y),
                           (left + seg_w, bar_y + bar_h), (left, bar_y + bar_h)],
                  (accent[0], accent[1], accent[2], 0.95 * alpha))
        else:
            _fill(shader, [(bar_x, bar_y), (bar_x + bar_w, bar_y),
                           (bar_x + bar_w, bar_y + bar_h), (bar_x, bar_y + bar_h)],
                  (accent[0], accent[1], accent[2], 0.95 * alpha))

        gpu.state.blend_set("NONE")
    except Exception:
        # 绘制永远不能把 Blender 拖挂；但要把原因留下来，不然只能看空白
        traceback.print_exc()


def _draw_header(self, context):
    """在 3D 视口头栏右侧显示状态文字；原生 UI 绘制，中文不会缺字。"""
    if _state["mode"] == "idle":
        return
    try:
        row = self.layout.row(align=True)
        row.alignment = "RIGHT"
        icon = {"loading": "SORTTIME",
                "success": "CHECKMARK",
                "error": "ERROR"}[_state["mode"]]
        row.label(text="  " + _state["title"], icon=icon)
    except Exception:
        pass


# ---------------------------------------------------------------- 注册

def register():
    global _handle_card
    _ensure_font()
    if _handle_card is None:
        _handle_card = bpy.types.SpaceView3D.draw_handler_add(
            _draw_card, (), "WINDOW", "POST_PIXEL")
    try:
        bpy.types.VIEW3D_HT_header.remove(_draw_header)
    except Exception:
        pass
    bpy.types.VIEW3D_HT_header.append(_draw_header)


def unregister():
    global _handle_card, _font_id, _font_path
    try:
        bpy.types.VIEW3D_HT_header.remove(_draw_header)
    except Exception:
        pass
    if _handle_card is not None:
        try:
            bpy.types.SpaceView3D.draw_handler_remove(_handle_card, "WINDOW")
        except Exception:
            pass
    _handle_card = None
    if _font_id and _font_path:
        try:
            blf.unload(_font_path)
        except Exception:
            pass
    _font_id = 0
    _font_path = None
    _stop_timer()
