#!/usr/bin/env python3
"""生成扩展需要的三个图标（16 / 48 / 128），只用 Python 标准库。

为什么要这个脚本：仓库里不放二进制文件（图片走 git 会让 diff 没法看，
也不好让别人审）。所以图标在本地生成一次就行：

    python3 tools/make_icons.py

跑完会在 icons/ 下得到 16.png、48.png、128.png 三个文件，扩展就能正常加载了。
不跑也能加载，只是 Chrome 工具栏上显示默认的灰色拼图。
"""

import os
import struct
import zlib

# 深色底 + 青绿桥：和插件面板、确认框的配色一致
BG = (22, 24, 29)
FG = (126, 231, 135)

SIZES = (16, 48, 128)


def in_rounded(x, y, w, h, r):
    """判断点是否落在圆角矩形内（四个角用圆来裁）"""
    if x < 0 or y < 0 or x >= w or y >= h:
        return False
    cx = min(max(x, r), w - 1 - r)
    cy = min(max(y, r), h - 1 - r)
    dx = x - cx
    dy = y - cy
    return dx * dx + dy * dy <= r * r


def bridge(x, y, w):
    """画一个简化的“桥”：一条横梁 + 两根竖支撑"""
    u = w / 16.0  # 以 16 格为基准，按比例缩放
    # 横梁
    if 2.6 * u <= x <= 13.4 * u and 6.2 * u <= y <= 7.6 * u:
        return True
    # 左支撑 / 右支撑
    for left in (3.4, 11.4):
        if left * u <= x <= (left + 1.4) * u and 7.4 * u <= y <= 11.8 * u:
            return True
    return False


def render(size):
    rows = []
    r = max(2, int(size * 0.22))
    for y in range(size):
        row = []
        for x in range(size):
            if not in_rounded(x, y, size, size, r):
                row.append((0, 0, 0, 0))      # 圆角外透明
            elif bridge(x, y, size):
                row.append(FG + (255,))
            else:
                row.append(BG + (255,))
        rows.append(row)
    return rows


def png_bytes(size, rows):
    raw = bytearray()
    for row in rows:
        raw.append(0)                          # 每行开头的 filter type
        for px in row:
            raw.extend(px)

    def chunk(tag, data):
        out = struct.pack('>I', len(data)) + tag + data
        out += struct.pack('>I', zlib.crc32(tag + data) & 0xFFFFFFFF)
        return out

    ihdr = struct.pack('>IIBBBBB', size, size, 8, 6, 0, 0, 0)  # 8bit RGBA
    return (b'\x89PNG\r\n\x1a\n'
            + chunk(b'IHDR', ihdr)
            + chunk(b'IDAT', zlib.compress(bytes(raw), 9))
            + chunk(b'IEND', b''))


def main():
    here = os.path.dirname(os.path.abspath(__file__))
    out_dir = os.path.join(os.path.dirname(here), 'icons')
    os.makedirs(out_dir, exist_ok=True)
    for size in SIZES:
        path = os.path.join(out_dir, '%d.png' % size)
        with open(path, 'wb') as f:
            f.write(png_bytes(size, render(size)))
        print('已生成 %s' % path)
    print('搞定，去 chrome://extensions 点一下扩展卡片上的刷新就行。')


if __name__ == '__main__':
    main()
