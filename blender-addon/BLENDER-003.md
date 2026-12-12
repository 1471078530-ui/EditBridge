# BLENDER-003 · 安全性与稳定性验收

范围：只审 `blender-addon/editbridge_blender`（`bridge.py` 265 行、`ops.py` 309 行、
`overlay.py` 354 行、`__init__.py` 108 行），不改功能、不加接口。

日期：2026-12-12 · addon 版本 0.1.0 → 0.1.1 · 对应插件 0.1.7

---

## 一、审查结论（改之前）

| 项 | 结论 |
|---|---|
| 绑定地址 | 只绑 `127.0.0.1`，局域网访问不到 |
| 鉴权 | 每个请求校验 `X-EditBridge-Token`；令牌 16 位十六进制，存 `~/.editbridge/blender_token`，`chmod 600` |
| 命令白名单 | 12 条，`_COMMANDS.get(cmd)`，未命中直接抛错；不执行任意 Python；材质名、形状名都是字典白名单 |
| 场景保护 | 只删 `obj["editbridge"] = True` 的物体，比前缀匹配更严，用户已有内容碰不到 |
| 路径 | `_safe_dir` 要求绝对路径 + 父目录存在 + `.blend` 后缀，挡得住 `../` |
| 主线程 | HTTP 线程入队，`bpy.app.timers` 每 tick 取一条，bpy 只在主线程碰 |

## 二、发现的问题与处置

| 级别 | 位置 | 问题 | 处置 |
|---|---|---|---|
| P0 | `bridge.py: _pump` | `overlay.show_success()` / `show_error()` 写在 `try` 外面。`bpy.app.timers` 的回调一旦抛异常，Blender 会**静默注销这条 timer**，之后所有 `/exec` 卡到超时，只能重启 Blender | 整个函数体包进 `try`，overlay 调用再单独包一层；保证永远返回 |
| P1 | `bridge.py: do_POST` | `Content-Length` 没有上限，`rfile.read(length)` 声明多大就读多大 | 加 `MAX_BODY = 1 MB`，超出直接 `413` |
| P1 | `ops.py: cmd_render` | `bpy.ops.render.render(write_still=True)` 同步跑在主线程，渲染期间整个界面点不动，超时给到 180 秒，没有取消 | 渲染前把浮层文案换成「正在渲染 3D 画面 / 界面会暂时无响应，请勿强退」。同步渲染是 Blender 架构决定的，这一版只解决「用户以为崩了去强杀」 |
| P2 | `bridge.py: _token_ok` | 用 `==` 比较令牌，泄漏前缀匹配度 | 改 `hmac.compare_digest`，非 ASCII 请求头直接判失败 |
| P2 | `bridge.py: _load_token` | 令牌 16 位；`~/.editbridge` 目录没设权限；写不了文件时静默退化成内存令牌，IDE 读的是文件，之后全是 401 且不报原因 | 新令牌 32 位；目录 `0o700`；退化时打印明确警告（含路径和原因） |
| P3 | `ops.py: cmd_status` | `"busy": False` 硬编码，和 `/ping` 里的 `overlay.is_busy()` 对不上 | 改成同一个来源 |
| P3 | `bridge.py` / `ops.py` | 版本号 `"0.1.0"` 写死两处，改了功能外面也看不出来 | 收进 `ops.ADDON_VERSION`，`/ping` 和 `server_version` 都从这里取 |

## 三、验收结果

`blender-addon/test_security.py`，22 项，全过：

```
== 1. 鉴权 ==        无令牌 / 错令牌 / 空令牌 / 非 ASCII 令牌 → 401，正确令牌 → 200
== 2. 请求体 ==      非法 JSON / 缺 cmd / 未知命令 → 400，超大 Content-Length → 413
== 3. 路径 ==        相对路径 / 错误后缀 / 父目录不存在 / 未知材质 → 400
== 4. 主线程 ==      连发 5 条命令全部 200，之后 status 仍能响应，物体数 5，busy 是布尔
== 5. 收尾 ==        clear 后归零
```

P0 单独验证（`Blender -b -P`，把 `overlay.show_success/error` 换成必抛异常的版本）：
第一次 `_pump` 没有把异常漏出去，返回 `0.1`；第二次 `_pump` 仍正常执行 `status`。
——修复前，这里会让 timer 被注销，队列从此没人消费。

## 四、资源占用

- 常驻开销：一条 HTTP 线程 + 一个 `queue.Queue`，进程内可忽略
- 实测一次建模 + 渲染（900×900、EEVEE 24 采样）：峰值 56 MB
- 渲染分辨率封顶 1600、采样封顶 64，8 GB 机器不会因为一次渲染就换页

## 五、这一版没做的

- **路径仍然不限项目根**。`_safe_dir` 只要求绝对路径 + 父目录存在，文档里写的「严格限制项目目录访问」目前靠调用方自觉。要做成硬约束，得让 IDE 侧把项目根一起传过来（或设 `EDITBRIDGE_PROJECT_ROOT`），会改协议，留到 BLENDER-004 定方案。
- 渲染仍然阻塞主线程，只是现在会先说清楚。要真正不冻结，得改成后台渲染 + 事件回调，那是大改。
- 没有请求频率限制（本机回环，优先级低）。
