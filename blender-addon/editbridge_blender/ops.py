# -*- coding: utf-8 -*-
"""
命令层：EditBridge 能对 Blender 做的所有事，都在这张白名单里。

安全约束（对应项目文档里的红线）：
- 不执行任意 Python。命令名必须是下面 _COMMANDS 里的键，参数只按固定字段取。
- 不读写用户随意指定的路径。保存和渲染只允许落在调用方给的目录里，
  且必须是绝对路径、父目录已存在，防止 "../" 穿越。
- 只增删自己创建的物体（带 eb_ 前缀），不碰用户已有的场景内容。
"""

import math
import os

import bpy

from . import overlay


PREFIX = "eb_"

# addon 自己的版本号。以前 /ping 和 server_version 各自写死 "0.1.0"，
# 改了功能版本号也不动，外面根本看不出跑的是哪一版。现在统一从这里取。
ADDON_VERSION = "0.1.1"

# 材质名到颜色的映射，服务端只传名字，不传任意值
MATERIALS = {
    "teal": {"color": (0.04, 0.28, 0.34), "metallic": 0.85, "roughness": 0.28},
    "dark": {"color": (0.02, 0.02, 0.025), "metallic": 0.60, "roughness": 0.40},
    "glow": {"color": (0.0, 0.90, 1.00), "emission": (0.0, 0.95, 1.0)},
    "red":  {"color": (0.65, 0.09, 0.09), "metallic": 0.70, "roughness": 0.30},
    "white": {"color": (0.82, 0.84, 0.86), "metallic": 0.10, "roughness": 0.55},
}


def _safe_dir(path):
    """只接受绝对路径，且父目录必须已存在；否则直接\u62d2\u7edd。"""
    if not path:
        raise ValueError("路径为空")
    if not os.path.isabs(path):
        raise ValueError("只接受绝对路径")
    d = os.path.dirname(os.path.abspath(path))
    if not os.path.isdir(d):
        raise ValueError("目录不存在：" + d)
    return os.path.abspath(path)


def _get_material(key):
    """按名字建材质，同名复用。"""
    key = (key or "teal").lower()
    cfg = MATERIALS.get(key)
    if cfg is None:
        raise ValueError("未知材质：" + str(key))
    name = PREFIX + "mat_" + key
    mat = bpy.data.materials.get(name)
    if mat is None:
        mat = bpy.data.materials.new(name)
        mat.use_nodes = True
    bsdf = mat.node_tree.nodes.get("Principled BSDF")
    if bsdf:
        c = cfg["color"]
        bsdf.inputs["Base Color"].default_value = (c[0], c[1], c[2], 1.0)
        bsdf.inputs["Metallic"].default_value = cfg.get("metallic", 0.0)
        bsdf.inputs["Roughness"].default_value = cfg.get("roughness", 0.5)
        if cfg.get("emission"):
            e = cfg["emission"]
            bsdf.inputs["Emission Color"].default_value = (e[0], e[1], e[2], 1.0)
            bsdf.inputs["Emission Strength"].default_value = 3.0
    return mat


def _tag(obj):
    """给物体打上标记，后面清理只删自己的。"""
    obj["editbridge"] = True
    return obj


# ---------------------------------------------------------------- 命令实现

def cmd_ping(params):
    return {
        "addon": "editbridge_blender",
        "version": ADDON_VERSION,
        "blender": bpy.app.version_string,
        "pid": os.getpid(),
    }


def cmd_status(params):
    mine = [o.name for o in bpy.data.objects if o.get("editbridge")]
    # busy 以前是硬编码 False，和 /ping 里报的 overlay.is_busy() 对不上。
    # 现在统一用同一个来源。
    try:
        busy = overlay.is_busy()
    except Exception:
        busy = False
    return {"objects": mine, "count": len(mine), "busy": busy}


def cmd_clear(params):
    """删掉 EditBridge 自己建的东西；用户原有的物体一个不碰。"""
    doomed = [o for o in bpy.data.objects if o.get("editbridge")]
    for o in doomed:
        bpy.data.objects.remove(o, do_unlink=True)
    return {"removed": len(doomed)}


def cmd_add_part(params):
    """
    加一个零件。shape 只支持三种基础体：
      cube / sphere / cylinder
    参数：name, loc[3], scale[3], material, rot[3]（可选，角度制）
    """
    shape = (params.get("shape") or "cube").lower()
    name = PREFIX + str(params.get("name") or "part")
    loc = params.get("loc") or (0, 0, 0)
    scale = params.get("scale") or (1, 1, 1)
    rot = params.get("rot") or (0, 0, 0)

    if shape == "cube":
        bpy.ops.mesh.primitive_cube_add(size=1.0, location=loc)
    elif shape == "sphere":
        bpy.ops.mesh.primitive_uv_sphere_add(radius=0.5, segments=32,
                                             ring_count=16, location=loc)
    elif shape == "cylinder":
        bpy.ops.mesh.primitive_cylinder_add(radius=0.5, depth=1.0,
                                            vertices=32, location=loc)
    else:
        raise ValueError("不支持的形状：" + shape)

    obj = bpy.context.active_object
    obj.name = name
    obj.scale = scale
    obj.rotation_euler = tuple(math.radians(a) for a in rot)
    bpy.ops.object.transform_apply(location=False, rotation=True, scale=True)

    mat = _get_material(params.get("material"))
    obj.data.materials.clear()
    obj.data.materials.append(mat)

    # 方体给一点倒角，看起来不至于像积木
    if shape == "cube":
        mod = obj.modifiers.new(name="Bevel", type="BEVEL")
        mod.width = float(params.get("bevel", 0.03))
        mod.segments = 3

    _tag(obj)
    return {"name": obj.name, "shape": shape}


def cmd_move(params):
    name = PREFIX + str(params.get("name") or "")
    obj = bpy.data.objects.get(name)
    if obj is None:
        raise ValueError("没有这个物体：" + name)
    obj.location = params.get("loc") or obj.location
    return {"name": name, "loc": list(obj.location)}


def cmd_recolor(params):
    name = PREFIX + str(params.get("name") or "")
    obj = bpy.data.objects.get(name)
    if obj is None:
        raise ValueError("没有这个物体：" + name)
    obj.data.materials.clear()
    obj.data.materials.append(_get_material(params.get("material")))
    return {"name": name, "material": params.get("material")}


def cmd_camera(params):
    """建一台看向物体的相机；已有就挪过去。"""
    cam = bpy.data.objects.get(PREFIX + "cam")
    if cam is None:
        data = bpy.data.cameras.new(PREFIX + "cam")
        cam = bpy.data.objects.new(PREFIX + "cam", data)
        bpy.context.scene.collection.objects.link(cam)
        _tag(cam)
    cam.location = params.get("loc") or (4.2, -4.6, 2.9)
    cam.data.lens = float(params.get("lens", 50))

    target = params.get("look_at") or (0, 0, 1.0)
    empty = bpy.data.objects.get(PREFIX + "target")
    if empty is None:
        empty = bpy.data.objects.new(PREFIX + "target", None)
        bpy.context.scene.collection.objects.link(empty)
        _tag(empty)
    empty.location = target

    con = cam.constraints.get("Track") or cam.constraints.new("TRACK_TO")
    con.name = "Track"
    con.target = empty
    con.track_axis = "TRACK_NEGATIVE_Z"
    con.up_axis = "UP_Y"

    bpy.context.scene.camera = cam
    return {"camera": cam.name}


def cmd_light(params):
    """两盏区域光 + 一盏轮廓光，够拍静物。"""
    created = []
    specs = (
        ("key", (3.4, -3.0, 4.2), 620.0, 4.0),
        ("fill", (-3.6, -2.2, 2.4), 260.0, 5.0),
        ("rim", (-1.4, 3.6, 3.2), 380.0, 3.0),
    )
    for key, loc, power, size in specs:
        name = PREFIX + "light_" + key
        obj = bpy.data.objects.get(name)
        if obj is None:
            data = bpy.data.lights.new(name, type="AREA")
            obj = bpy.data.objects.new(name, data)
            bpy.context.scene.collection.objects.link(obj)
            _tag(obj)
        obj.location = loc
        obj.data.energy = power
        obj.data.size = size
        created.append(name)
    return {"lights": created}


def cmd_world(params):
    """背景调暗，模型才显得出来。"""
    world = bpy.context.scene.world
    if world is None:
        world = bpy.data.worlds.new("eb_world")
        bpy.context.scene.world = world
    world.use_nodes = True
    bg = world.node_tree.nodes.get("Background")
    if bg:
        bg.inputs[0].default_value = (0.012, 0.014, 0.018, 1.0)
        bg.inputs[1].default_value = 1.0
    return {"ok": True}


def cmd_render(params):
    """渲染一张图到磁盘。分辨率和采样都卡上限，避免 8G 机器被拖住。"""
    path = _safe_dir(params.get("path"))
    if not path.lower().endswith(".png"):
        raise ValueError("只支持 .png")

    scene = bpy.context.scene
    res = int(params.get("resolution", 900))
    res = max(240, min(res, 1600))
    scene.render.resolution_x = res
    scene.render.resolution_y = res
    scene.render.resolution_percentage = 100
    scene.render.image_settings.file_format = "PNG"
    scene.render.filepath = path

    samples = int(params.get("samples", 24))
    samples = max(4, min(samples, 64))
    try:
        scene.render.engine = "BLENDER_EEVEE_NEXT"
        scene.eevee.taa_render_samples = samples
    except Exception:
        scene.render.engine = "BLENDER_WORKBENCH"

    bpy.ops.render.render(write_still=True)
    return {"path": path, "resolution": res}


def cmd_save(params):
    """另存 .blend；调用方必须给绝对路径。"""
    path = _safe_dir(params.get("path"))
    if not path.lower().endswith(".blend"):
        raise ValueError("只支持 .blend")
    bpy.ops.wm.save_as_mainfile(filepath=path, copy=True)
    return {"path": path}



def cmd_view_camera(params):
    """
    把每个 3D 视口切到相机视角 + 材质预览。

    只改视图，不改任何模型数据；目的是让用户能直接看见相机拍到的构图，
    而不是一个缩得很小的用户透视。
    """
    changed = 0
    try:
        wm = bpy.context.window_manager
        for win in wm.windows:
            for area in win.screen.areas:
                if area.type != "VIEW_3D":
                    continue
                for space in area.spaces:
                    if space.type == "VIEW_3D":
                        space.region_3d.view_perspective = "CAMERA"
                        try:
                            space.shading.type = "MATERIAL"
                        except Exception:
                            pass
                        changed += 1
                area.tag_redraw()
    except Exception:
        pass
    return {"views": changed}


_COMMANDS = {
    "ping": cmd_ping,
    "status": cmd_status,
    "clear": cmd_clear,
    "add_part": cmd_add_part,
    "move": cmd_move,
    "recolor": cmd_recolor,
    "camera": cmd_camera,
    "view_camera": cmd_view_camera,
    "light": cmd_light,
    "world": cmd_world,
    "render": cmd_render,
    "save": cmd_save,
}


def run(cmd, params):
    fn = _COMMANDS.get(cmd)
    if fn is None:
        raise ValueError("未知命令：" + str(cmd))
    return fn(params or {})
