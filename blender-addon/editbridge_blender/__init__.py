# -*- coding: utf-8 -*-
"""
EditBridge Blender 桥接插件（入口）。

它做两件事：
1. 在本机 127.0.0.1:9877 开一个 HTTP 端口，接收 EditBridge 下发的建模命令；
2. 在 3D 视口右上角画一块状态浮层，显示「生成中 / 完成」，完成后自动淡出。

安装：
    把 editbridge_blender 整个文件夹放进 Blender 的 scripts/addons 目录，
    或在偏好设置 → 插件 → 从磁盘安装 zip。

macOS    ~/Library/Application Support/Blender/4.5/scripts/addons/
Windows  %APPDATA%\\Blender Foundation\\Blender\\4.5\\scripts\\addons\\
Linux    ~/.config/blender/4.5/scripts/addons/
"""

bl_info = {
    "name": "EditBridge Bridge",
    "author": "EditBridge",
    "version": (0, 1, 0),
    "blender": (4, 2, 0),
    "location": "3D 视口右上角 / 侧边栏 EditBridge",
    "description": "接收本地 EditBridge 服务下发的建模命令，并在视口右上角显示状态",
    "category": "Development",
}

import bpy

from . import bridge
from . import overlay


class EDITBRIDGE_OT_ping(bpy.types.Operator):
    """确认桥接在跑，并把状态打到信息栏"""

    bl_idname = "editbridge.ping"
    bl_label = "检查连接"
    bl_description = "确认本地端口在监听"

    def execute(self, context):
        overlay.show_loading(title="正在自检", detail="127.0.0.1:" + str(bridge.PORT))
        self.report({"INFO"}, "EditBridge 桥接端口 127.0.0.1:%d" % bridge.PORT)
        return {"FINISHED"}


class EDITBRIDGE_OT_preview(bpy.types.Operator):
    """手动触发一次浮层动画，用来确认样式"""

    bl_idname = "editbridge.preview"
    bl_label = "预览浮层"
    bl_description = "看一眼加载中和完成长什么样"

    def execute(self, context):
        import threading
        import time

        def run():
            time.sleep(0.1)
            overlay.show_loading()
            time.sleep(2.0)
            overlay.show_success()

        threading.Thread(target=run, daemon=True).start()
        return {"FINISHED"}


class EDITBRIDGE_PT_panel(bpy.types.Panel):
    bl_label = "EditBridge"
    bl_space_type = "VIEW_3D"
    bl_region_type = "UI"
    bl_category = "EditBridge"

    def draw(self, context):
        col = self.layout.column(align=True)
        col.label(text="本机端口：127.0.0.1:%d" % bridge.PORT)
        col.label(text="令牌文件：~/.editbridge/blender_token")
        col.separator()
        col.operator("editbridge.ping", icon="PLUGIN")
        col.operator("editbridge.preview", icon="IMAGE_DATA")


_classes = (
    EDITBRIDGE_OT_ping,
    EDITBRIDGE_OT_preview,
    EDITBRIDGE_PT_panel,
)


def register():
    for cls in _classes:
        bpy.utils.register_class(cls)
    overlay.register()
    bridge.start()


def unregister():
    bridge.stop()
    overlay.unregister()
    for cls in reversed(_classes):
        try:
            bpy.utils.unregister_class(cls)
        except Exception:
            pass


if __name__ == "__main__":
    register()
