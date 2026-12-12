# 项目状态：开发已恢复
# Project status: development resumed

更新日期：2026-12-12 · 当前版本：0.1.7 · 下一版：0.1.8
Updated: 2026-12-12 · Current version: 0.1.7 · Next: 0.1.8

---

## 中文

上周我一度决定把项目停在 0.1.5，理由写在第三节。现在重新启动，先把状态说清楚：**代码一直是好的，停的是我的判断，不是这个工具。**

### 一、现在是什么状态

- 0.1.5 已发布：插件侧补齐 CORS 预检、Private Network Access 响应头、扩展来源强制校验令牌；新增独立模块 `editbridge-extension`（Chrome MV3）
- 网页 AI 的代码块出现「Send to IDE」，点一下送到本地 CLion，弹确认框，你点同意才落盘
- 0.1.6 加 Blender 检测：`GET /blender/status` 报安装位置、版本、架构、是否在跑；只检测，不连接、不启动进程
- 0.1.7 把 Blender 从「检测」推进到「能驱动」：`/blender/exec` 转发建模命令，视口右上角徽章 + 头栏状态，编辑器里同步显示进度卡片
- 剪贴板监听、粘贴写入、命令行调接口三条老路都在，行为不变

### 二、接下来做什么

| 版本 | 内容 | 状态 |
|---|---|---|
| 0.1.5 | 浏览器扩展第一阶段（新建文件闭环） | 已发布 |
| 0.1.6 | Blender 检测（`/blender/status`）：版本、路径、架构、运行状态 | 已完成 |
| 0.1.7 | Blender 从「检测」到「能驱动」：`/blender/ping`、`/blender/exec`，视口徽章 + 编辑器进度卡片 | 已完成 |
| 0.1.8 | 一键配对（IDE 面板出配对码，扩展免手抄令牌）；`/ping` 返回项目列表，扩展改成下拉选项目而不是手填 | 计划 |
| 0.2.0 | MCP 服务，命令行 Agent 直接接入 | 计划 |
| 0.3.0 | Unreal Engine 5.9：检测（`tools/detect_ue.py` 已完成）+ 对接编辑器自带的 MCP（`127.0.0.1:8000/mcp`） | 检测已完成，连接待验证 |
| 待定 | Edge / Firefox 适配；确认框被抢焦点时按取消处理的老问题定位；上架商店 | 评估中 |

Windows 从 0.1.4 起就默认走 IDE 原生确认框，去掉了对 macOS 自绘卡片的依赖，代码层面已无平台分支；Linux 同理。

UE 方向目前只做到检测。维护者的机器是 8 GB 内存的 M2，低于 UE 5.9 官方最低 16 GB，装不下引擎，所以连接那一半需要社区在能跑 5.9 的机器上验证。

Blender 方向 0.1.7 起已经能驱动：维护者机器上装了 4.5.17 LTS，16 条命令把机器人搭出来并渲染（23 秒、峰值内存 56 MB）。还没做的是「按项目规则往已有 `.blend` 里写东西」，以及 Windows / Linux 的实机验证——代码里没有平台分支，但只在 macOS 上真跑过。

### 三、暂停时记下的四条顾虑，现在的处理方式

1. **扩展把「开箱即用」换成「装扩展配令牌」** → 0.1.8 做一键配对，把抄令牌这一步去掉；开发者模式的限制是 Chrome 的规矩，只能靠上架解决，短期不承诺
2. **高权限服务的安全责任** → 不加新攻击面，新功能全部复用现有写入链路和确认门；每次改动都跑「不点按钮必不落盘」的复测
3. **边际收益薄** → 0.1.7 起不再只是「省一次复制」，而是做复制粘贴做不到的事：在 Blender 里一条条搭模型，IDE 里同步看得见
4. **维护无终点** → 站点适配器抽成独立配置文件，网页结构一变只改配置，不改主逻辑

### 四、边界（不变）

网页里的 JS 永远连不上 `127.0.0.1`：页面 CSP 的 `connect-src` 和 Chrome 的 Private Network Access 双重拦截，换端口、绑 `0.0.0.0`、加令牌都不行。能合法发请求的只有浏览器扩展（service worker 用自身 origin，受 manifest `host_permissions` 约束）和本机命令行进程。任何写操作都要你在 IDE 里点确认，这条不会为了「更顺手」而放宽。

---

## English

Last week I decided to stop at 0.1.5; the four reasons are in section 3. I'm restarting now, so let me state the status plainly: **the code was never the problem — my judgement was.**

### 1. Where it stands

- 0.1.5 is out: CORS preflight, Private Network Access headers, mandatory token checks for extension origins; new standalone module `editbridge-extension` (Chrome MV3)
- Web AI code blocks get a "Send to IDE" button that hands the code to your local CLion, which then asks for confirmation — nothing is written until you approve
- 0.1.6 adds Blender detection: `GET /blender/status` reports install path, version, architecture and whether it is running — detection only, no connection, no process started
- 0.1.7 drives Blender for real: `/blender/exec` forwards modelling commands, a viewport badge shows amber while building and blue when done, and the editor shows the same progress card
- Clipboard watching, paste-to-write and the command-line API all still work exactly as before

### 2. What's next

| Version | Scope | Status |
|---|---|---|
| 0.1.5 | Browser extension, stage 1 (create new files) | Released |
| 0.1.6 | Blender detection (`/blender/status`): version, path, architecture, running state | Done |
| 0.1.7 | Blender goes from "detected" to "driven": `/blender/ping`, `/blender/exec`, viewport badge + editor progress card | Done |
| 0.1.8 | One-click pairing (pairing code in the IDE panel, no hand-copied token); `/ping` returns the project list so the extension can offer a dropdown | Planned |
| 0.2.0 | MCP server for command-line agents | Planned |
| 0.3.0 | Unreal Engine 5.9: detection (`tools/detect_ue.py`, done) + connecting to the editor's built-in MCP (`127.0.0.1:8000/mcp`) | Detection done, connection unverified |
| TBD | Edge / Firefox support; the old "stolen focus cancels the dialog" issue; store listings | Evaluating |

Windows has used the IDE's native confirmation dialog since 0.1.4 — no dependency on the macOS-styled card, no platform branches left in the code. Same for Linux.

The Unreal Engine work stops at detection for now. The maintainer's machine is an 8 GB M2, below UE 5.9's official 16 GB minimum, so it cannot hold an engine — the connection half needs to be verified by the community on hardware that can run 5.9.

Blender has been driven since 0.1.7: with 4.5.17 LTS on the maintainer's machine, 16 commands built a robot and rendered it (23 s, 56 MB peak). What is still missing: writing into existing `.blend` files under the project's confirmation rules, and real-hardware runs on Windows / Linux — there are no platform branches in the code, but only macOS has actually been exercised.

### 3. The four concerns I wrote down when pausing, and how they're handled now

1. **The extension traded "works out of the box" for "install and pair a token"** → 0.1.8 removes the token copying. Developer mode itself is a Chrome rule and can only be avoided by shipping to the store — no short-term promise there.
2. **Security responsibility of a high-privilege service** → no new attack surface: every new feature reuses the existing write path and confirmation gate, and each change is re-tested with the "never click anything → no file appears" check.
3. **Thin marginal gain** → from 0.1.7 on, the goal is no longer "skip one copy" but things copy-paste cannot do: building a model part by part in Blender while the IDE shows the progress.
4. **Endless maintenance** → site adapters become a separate config file, so a front-end change means editing config, not core logic.

### 4. Boundaries (unchanged)

JavaScript inside a web page can never reach `127.0.0.1` — CSP `connect-src` plus Chrome's Private Network Access block it, and changing the port, binding `0.0.0.0` or adding tokens doesn't help. Only a browser extension (its service worker requests from its own origin, constrained by manifest `host_permissions`) and local command-line processes can legitimately call the service. Every write still needs your click in the IDE, and that will not be relaxed for convenience.
