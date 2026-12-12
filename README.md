# EditBridge 使用说明

版本 0.1.7 · 适配 CLion 2026.2（build CL-262）· 无第三方依赖 · macOS / Windows / Linux

> **项目状态：开发中。** 0.1.7 起 Blender 不再只是「检测」：IDE 可以把命令转发过去，让 AI 在 Blender 里一条条搭模型，全程在视口里看得见。
> 路线图与边界写在 [PROJECT_STATUS.md](PROJECT_STATUS.md)（中英双语）。
>
> **Status: active.** 0.1.7 lets the IDE drive Blender: commands go out one at a time, parts grow in the viewport, and the editor card reports progress. 0.1.6 added Blender detection (`/blender/status`).
> Roadmap and boundaries: [PROJECT_STATUS.md](PROJECT_STATUS.md) (Chinese + English).

EditBridge 是一个装在 CLion 里的插件。它在 IDE 内部开一个**只监听本机回环地址**的 HTTP 服务，
任何 AI 只要把代码交过来，文件就真实写进你的项目，CLion 立刻刷新项目树并在编辑器里打开——
你能直接看、直接改、直接编译，不用在聊天窗口和 IDE 之间来回复制代码。

---

## 一、安装

### 从 zip 安装

1. CLion → `Settings`（macOS 快捷键 ⌘,；Windows / Linux 是 `Ctrl+Alt+S`）→ `Plugins`
2. 右上角齿轮 `⚙` → `Install Plugin from Disk…`
3. 选 `editbridge-plugin-0.1.7.zip`
4. 重启 CLion

安装目录（装错版本时可以去这里手动清）：

- macOS：`~/Library/Application Support/JetBrains/CLion2026.2/plugins/editbridge`
- Windows：`%APPDATA%\JetBrains\CLion2026.2\plugins\editbridge`
- Linux：`~/.local/share/JetBrains/CLion2026.2/plugins/editbridge`

### 各平台差异

| 平台 | 确认框 | 状态 |
|---|---|---|
| macOS | 默认用自绘的苹果风卡片 | 实测通过 |
| Windows | 默认用 IDE 原生确认框 | 代码层面已去平台依赖，未实机验证 |
| Linux | 默认用 IDE 原生确认框 | 同上 |

自绘卡片是按 macOS 调的（圆角裁剪、1px 环、逐帧位移），换到 Windows 上字体度量和 DPI 缩放不保证一致，
所以非 macOS 默认走原生框，稳但普通。想试卡片可以在 `Settings → Tools → EditBridge` 里关掉「用系统原生确认框」。

端口同理：服务默认从 7788 开始，被占用就在本机往后找 10 个端口，实际端口以面板状态行和 `/ping` 为准。

### 确认装好了

重启后右侧边栏出现 **EditBridge** 工具窗口，点开，顶部状态行显示：

```
运行中  http://127.0.0.1:7788  ·  你的项目名
```

也可以在终端验证：

```bash
curl http://127.0.0.1:7788/ping
# {"ok":true,"name":"EditBridge","version":"0.1.7","port":7788,"projects":["你的项目名"]}
```

服务会跟着项目自动启动，不需要手动点按钮。端口被占用时会自动往后试，最多试 10 个（7788→7797）。

---

## 二、面板长什么样

从上到下四块：

| 区域 | 内容 |
|---|---|
| 状态行 | 运行状态、接口地址、当前项目、免问剩余时间 |
| 粘贴区 | 粘 AI 回复的地方；右上角实时显示「识别到 N 个文件」 |
| 本次写入 | 刚写完的文件清单，绿色 ✔ / 红色 ✘，**点一行直接跳到编辑器打开** |
| 日志 | 带时间戳的完整记录，外部 AI 走接口写入也会出现在这里 |

底部五个按钮：

| 按钮 | 作用 |
|---|---|
| 从剪贴板写入 | 一步到位：读剪贴板 → 解析 → 写入，省掉粘贴和点按钮 |
| 解析并写入项目 | 写入粘贴区里的内容 |
| 复制提示词 | 复制一段给 AI 的开头说明，让它按格式输出 |
| 复制接口用法 | 复制一段能让 AI 直接调接口的说明（不用复制粘贴） |
| 清空 | 清空粘贴区、结果区、日志 |

顶部右侧三个按钮：`取消免问`（只在免问窗口生效时出现）、`启动/重启`、`接口文档`。

---

## 三、四种用法

### 用法 A：粘贴（最通用，豆包、ChatGPT 网页版都能用）

1. 点「复制提示词」，粘到对话框最前面发给 AI
2. AI 按这个格式回你：

```
<<<FILE: src/main.cpp>>>
#include <iostream>
int main() { return 0; }
<<<END>>>
```

3. 整段回复贴进粘贴区（或直接点「从剪贴板写入」）
4. 点「解析并写入项目」，文件落盘并在编辑器打开

也认 Markdown 代码块带路径的写法：

````
```cpp path=src/main.cpp
#include <iostream>
```
````

两种写法可以混用，一次贴多个文件就会一次写多个。
如果整段内容里一个标记都没有，会按粘贴区右上角「没识别到标记就写到」的文件名整体写入。

### 用法 A+：剪贴板监听（网页 AI 最省事的一条路）

先说清楚一件事，免得白折腾：**网页版 AI 永远连不上这个插件。** ChatGPT、Claude、豆包这些网页里的 JS，被页面的 `Content-Security-Policy` 里 `connect-src` 白名单管着，向 `127.0.0.1` 发请求会被浏览器当场拦掉，报 `Refused to connect`。换端口、换协议都没用，浏览器还有一层 Private Network Access 拦着。所以网页 AI 想写文件，只能靠"人把内容递过来"——剪贴板监听就是把这一步也做成自动的。

打开 `Settings → Tools → EditBridge → 监听剪贴板`（默认关闭），之后：

1. 在任何 AI 网页上点它回复里的「复制代码」
2. 插件 0.8 秒内收到，读文件路径 → 弹确认框 → 点 **Allow**，文件就在项目里了

**注意网页「复制代码」按钮的实际行为**：它复制的是**纯代码**，没有 ```` ``` ```` 围栏，也没有代码块上面那行文件名。0.1.3 之前这种最常见的复制方式会被静默丢掉（已实测复现），0.1.4 起整段裸代码也能接住：按代码内容猜语言、弹框让你填路径（预填 `src/snippet.cpp`），确认后写入。

**路径从哪来**（0.1.4 起五种都认，按优先级从上往下）：

| 写法 | 例子 |
| --- | --- |
| 围栏里带 `path=` | ```` ```cpp path=src/main.cpp ```` |
| 原生标记 | `<<<FILE: src/main.cpp>>>` … `<<<END>>>` |
| 代码块**上一行**单独写文件名 | `**src/main.cpp**`、`### src/main.cpp`、`File: src/main.cpp`、`文件：src/main.cpp` |
| 代码块**第一行**是路径注释 | `// path: src/main.cpp`、`# file: tools/run.py` |
| 整段就是裸代码（网页「复制代码」按钮） | 没有围栏也没有文件名，插件按内容猜语言后问你路径 |

四种都没有的话，会弹一个小输入框让你手填，预填的是按语言猜出来的名字（比如 `src/snippet.cpp`）；不想写就点 Cancel，这段代码不会被写进任何地方。插件**永远不自己编一个文件名乱写**。

普通聊天文字、日志、图片、网址一律忽略，所以复制别的东西不会乱弹窗。同一段内容只处理一次。手机上的 AI App 不行——剪贴板不在这台电脑上。

### 用法 A++：浏览器扩展（不用复制，点一下就送进来）

剪贴板监听还得你按一下「复制代码」。浏览器扩展把这一下也省了：代码块右下角多一个 **Send to IDE**，点它，代码直接进 IDE，然后照旧弹确认框。

1. `chrome://extensions` → 打开「开发者模式」→「加载未打包的扩展程序」→ 选 `editbridge-extension` 目录
2. 扩展设置页里粘上 IDE 的「访问令牌」，点「测试连接」
3. 之后在 ChatGPT / Claude / DeepSeek 里点按钮就行

这条路和剪贴板不是二选一：扩展没装、或者某个站点改了版，剪贴板监听照样兜底。

具体装法和安全边界见 `editbridge-extension/README.md`。

### 用法 B：让 AI 直接调接口（不复制代码）

点「复制接口用法」，把那段文字发给有网络能力的 AI / Agent。它会自己：

```bash
# 先看上下文：当前文件、你选中的代码、最近改动、目录树
curl http://127.0.0.1:7788/context

# 新建文件
curl -X POST http://127.0.0.1:7788/write \
  -H 'Content-Type: application/json' \
  -d '{"path":"src/new.cpp","content":"...\n"}'

# 改已有文件里的某一段（只换 old 那一段，其余字节不动）
curl -X POST http://127.0.0.1:7788/edit \
  -H 'Content-Type: application/json' \
  -d '{"path":"src/main.cpp","old":"原来的那几行","new":"改后的那几行"}'
```

这条路子完全不经过对话框复制，AI 改完你立刻能在编辑器里看到。

提示词里的地址是实时读出来的——端口被占用自动后移之后，复制出去的地址也会跟着变，不会给 AI 一个死地址。

### 用法 C：写脚本批量生成

自己写 shell / Python 也可以，接口就是普通 HTTP + JSON，没有鉴权负担（除非开了令牌）。

---

## 四、接口总表

所有接口只监听 `127.0.0.1`，外部网络访问不到。返回统一是 JSON，成功带 `"ok":true`，失败带 `"ok":false` + `"error"`，部分还带 `"hint"` 告诉 AI 该怎么改。

| 方法 | 路径 | 参数 | 说明 |
|---|---|---|---|
| GET | `/` | — | 内置接口说明页（浏览器打开即可） |
| GET | `/ping` | — | 健康检查，返回版本、端口、已打开项目 |
| GET | `/projects` | — | 已打开的项目名列表 |
| GET | `/context` | `?tree=0` 省掉目录树 | **上下文一把抓**：当前打开的文件、选中代码（含起止行）、光标行、最近改过的 8 个文件、两级目录树 |
| GET | `/tree` | `?path=&depth=` | 目录树。遇到 `.git`、`.idea`、`build`、`out`、`target`、`node_modules`、`cmake-build-*` 整枝跳过 |
| GET | `/read` | `?path=` | 读整个文件 |
| GET | `/lines` | `?path=&from=&to=` | 读指定行范围，每行带行号，方便精确改 |
| POST | `/write` | `{path, content, open?, project?, mode?}` | **只能新建文件**。已有文件返回 409 |
| POST | `/edit` | `{path, old, new, all?, project?}` | **改已有文件的正路**。精确替换某一段 |
| POST | `/append` | `{path, content, project?}` | 在文件末尾追加 |
| POST | `/mkdir` | `{path, project?}` | 建目录（含多级） |
| POST | `/open` | `{path, project?}` | 在编辑器里打开某个文件 |
| GET | `/blender/status` | `?path=` 指定自定义安装位置 | **Blender 检测（只检测，不连接）**：是否安装、版本、可执行文件路径、架构（`arm64` / `x86_64` / `universal`）、是否正在运行。没装返回 `"status":"NOT_FOUND"`，不是错误。只接受 GET，其它方法返回 405 + `Allow: GET` |
| GET | `/blender/ping` | — | 确认 Blender 插件在跑，返回插件版本和 Blender 版本。只接受 GET |
| POST | `/blender/exec` | JSON：`{"project":"...","cmd":"add_part","params":{...},"final":false}` | 把建模命令转发给 Blender。执行期间编辑器中央出现「AI 正在生成 3D 模型」卡片，`final:true` 时变蓝显示「生成完成」后自动收起。只接受 POST |

多项目同时开着时，加 `"project": "项目名"` 指定目标；不加就用第一个打开的项目。

### `/write` 的三种情况

| 情况 | 结果 |
|---|---|
| 文件不存在 | 弹窗问你是否创建，你同意才写 |
| 文件已存在 | **409**，拒绝整篇重写 |
| `"mode":"append"` | 走追加，保留原内容，返回 `"mode":"append"` |

### `/edit` 的三种情况

| 情况 | 结果 |
|---|---|
| `old` 唯一匹配 | 替换 1 处，返回 `"replaced":1` |
| `old` 找不到 | **409**，提示先 `GET /read` 核对空格和缩进 |
| `old` 匹配多处 | **409**，要求把 `old` 写长一点带上上下文，或传 `"all":true` 全部替换 |

状态码含义：`200` 成功、`400` 没有打开的项目、`401` 令牌不对、`405` 方法不对、`409` 被规则拒绝、`500` 其它错误。

---

## 五、硬规则（写在插件里，不靠 AI 自觉）

这几条不是提示词劝告，是代码里的判断，任何模型都绕不过去：

1. **新文件必须你点头。** 没确认就一个字节都不写。弹窗异常、IDE 关项目、线程出错——一律按「拒绝」处理。
2. **已有文件不许整篇重写。** `/write` 直接 409。要加代码用 `/append`，要改某段用 `/edit`（精确匹配那一段，其余字节不动）。
3. **只写你明确要求的文件。** 给 AI 的提示词里写死了：不许自作主张加 build 脚本、配置、README、demo。
4. **不许写项目目录外。** 相对路径解析后必须落在项目根目录内，越界直接拒绝；要放开得手动开设置开关。

### 弹窗长什么样

**从 0.1.1 起弹窗文案是英文**（面板和日志仍是中文），免得非中文用户分不清哪个按钮是拒绝。

- macOS：自绘的苹果风卡片——标题 `Allow AI to create new files?` → 一句副标题 → 文件卡片（等宽路径 + 类型图标 + 悬停看全路径）→ 按钮行
- Windows / Linux：默认用 IDE 原生确认框，外观跟着系统走

卡片上的布局：

- 左 `Allow` 灰色次要，右 `Don't create` 蓝色主按钮
- `Esc` / `Enter` 一律当作 `Don't create`
- 左下角小字 `Don't ask again for 10 min`：点了才生效，只对**当前项目**、只对 **10 分钟**，到期自动恢复询问；面板状态行会显示剩余时间，顶部也有「取消免问」可以随时收回

macOS 上弹窗从屏幕底部中央缓缓升起，落位时雾气散开，过程顺滑不掉帧。

### 逐字展开动画

新文件写入后，编辑器里会以字幕式的逐字展开效果出现：约 2.8 秒写完，起手慢、中间快、收尾轻，上方有毛玻璃进度卡片。

- 只对**新文件**生效；`/edit` 改已有文件是立刻显示，不放动画
- 超过 20000 字符或 600 行的文件自动跳过动画，直接显示
- 可以在设置里整个关掉

---

## 六、设置

`Settings → Tools → EditBridge`：

| 设置项 | 默认 | 说明 |
|---|---|---|
| 监听端口 | 7788 | 被占用自动往后找 10 个 |
| 写入后自动打开文件 | 开 | 关掉就只写不打开 |
| 逐字展开动画 | 开 | 关掉就一次性显示 |
| 新建文件要弹窗确认 | 开 | 强烈建议保持开启 |
| 允许在面板里整文件覆盖已有文件 | 关 | 只影响面板手动操作，**接口永远禁止覆盖** |
| 要求携带访问令牌 | 关 | 开启后请求要带 `X-EditBridge-Token` 头或 `?token=`；浏览器扩展的请求始终强制校验 |
| 允许写入项目目录以外的路径 | 关 | 开启后可以用绝对路径写到任意位置，慎用 |
| 用系统原生确认框 | macOS 关、其它开 | 关掉就用自绘卡片；Windows / Linux 上建议保持开启 |
| 监听剪贴板 | 关 | 网页版 AI 复制代码块后自动写入项目，仍会弹确认框 |
| 没写文件名时弹框问路径 | 开 | 关掉后，认不出路径的代码块直接跳过，不打扰 |

设置文件位置：

- macOS：`~/Library/Application Support/JetBrains/CLion2026.2/options/editbridge.xml`
- Windows：`%APPDATA%\JetBrains\CLion2026.2\options\editbridge.xml`
- Linux：`~/.local/share/JetBrains/CLion2026.2/options/editbridge.xml`

---

## 七、出问题怎么查

| 现象 | 排查 |
|---|---|
| 面板显示「服务未运行」 | 点「启动/重启」；看端口是否被别的程序占了 |
| `curl` 连不上 | 确认 CLion 开着项目；macOS 用 `lsof -i :7788`，Windows 用 `netstat -ano \| findstr :7788` 看谁在监听 |
| 写入报 409 | 这是规则拦截：新建用 `/write`，改已有用 `/edit`，追加用 `/append` |
| 文件写了但项目树没刷新 | `File → Reload All from Disk`，或等一秒（VFS 刷新是异步的） |
| 弹窗没出现但文件也没写 | 看日志里是否有「用户拒绝创建」——弹窗异常会按拒绝处理 |
| 扩展按钮点了没反应 | `chrome://extensions` 看扩展是否启用；设置页「测试连接」看是否连得上；令牌不对会提示 |
| 想看详细日志 | macOS：`~/Library/Logs/JetBrains/CLion2026.2/idea.log`；Windows：`%LOCALAPPDATA%\JetBrains\CLion2026.2\log\idea.log`。搜 `dev.editbridge` |

---

## 八、卸载

最稳的办法是在 `Settings → Plugins` 里点插件旁边的齿轮选 `Uninstall`，然后重启。手动删也可以：

```bash
# macOS
rm -rf ~/Library/Application\ Support/JetBrains/CLion2026.2/plugins/editbridge
rm -f  ~/Library/Application\ Support/JetBrains/CLion2026.2/options/editbridge.xml
```

```bat
:: Windows（资源管理器地址栏里粘贴也行）
rmdir /s /q "%APPDATA%\JetBrains\CLion2026.2\plugins\editbridge"
del "%APPDATA%\JetBrains\CLion2026.2\options\editbridge.xml"
```

```bash
# Linux
rm -rf ~/.local/share/JetBrains/CLion2026.2/plugins/editbridge
rm -f  ~/.local/share/JetBrains/CLion2026.2/options/editbridge.xml
```

删完重启 CLion。

---

## 九、自己改代码

源码在 `src/dev/editbridge/`，一共 15 个 Java 文件。改完在源码根目录执行：

```bash
./build.sh
```

它会用 CLion 自带的 JBR（`/Applications/CLion.app/Contents/jbr/Contents/Home`）和 430 多个平台 jar 直接编译，
不需要 Gradle、不需要联网、不需要下 IDE SDK，几秒出包，产物是 `editbridge-plugin-0.1.7.zip`。

`build.sh` 是 bash 脚本，写死了 macOS 下的 CLion 路径。**Windows 上用 Git Bash 或 WSL 跑，得先把脚本里
`/Applications/CLion*.app` 那几行改成 `C:/Program Files/JetBrains/CLion 2026.2` 这类路径**；如果你不打算改代码，
直接用 Release 里那个 zip 就行，不需要编译。

编译好想立刻生效，可以手动覆盖插件目录再重启 CLion：

```bash
# macOS
cp -r dist/editbridge ~/Library/Application\ Support/JetBrains/CLion2026.2/plugins/editbridge
```

Windows 对应位置是 `%APPDATA%\JetBrains\CLion2026.2\plugins\editbridge`。

### 源码结构

| 文件 | 作用 |
|---|---|
| `EditBridgeStartup.java` | 项目打开时后台拉起服务（实现 `ProjectActivity`） |
| `EditBridgeServer.java` | HTTP 服务与全部路由，只绑回环地址，4 线程池；也负责扩展来源的 CORS 与令牌校验 |
| `BlenderDetector.java` | 检测 Blender：安装位置、版本（读 Info.plist）、架构（读 Mach-O 头）、是否在跑。只依赖 JDK，不 import IDE 类 |
| `BlenderBridge.java` | 把命令转发给 `127.0.0.1:9877` 的 Blender 插件，共用 `~/.editbridge/blender_token` |
| `EditBridgeContext.java` | 组装 `/context`：当前文件、选区、最近改动、行读取、打开文件 |
| `EditBridgeFileOps.java` | 真正动文件：路径解析、写入、追加、片段替换、目录树、逐字动画 |
| `EditBridgeGuard.java` | 新建文件闸门 + 10 分钟免问窗口 |
| `EditBridgeConfirmDialog.java` | 苹果风确认弹窗（无边框、圆角裁切、升起动效） |
| `EditBridgeOverlay.java` | 编辑器中央的毛玻璃进度卡片 |
| `EditBridgeParser.java` | 解析文件块格式 + 生成给 AI 的提示词 |
| `EditBridgePanel.java` | 工具窗口面板 |
| `EditBridgeToolWindowFactory.java` | 把面板挂到 IDE 右侧 |
| `EditBridgeSettings.java` / `EditBridgeSettingsPage.java` | 配置持久化与设置页 |
| `MiniJson.java` | 自带的迷你 JSON 解析器，零依赖 |

浏览器扩展是单独的模块（`editbridge-extension/`），不参与上面的 Java 编译，改它只需在 `chrome://extensions` 里点刷新。
Blender 插件也是单独模块（`blender-addon/`），纯 Python、只用标准库，不参与 Java 编译。

### 改的地方在哪

| 想改什么 | 看哪个文件 |
|---|---|
| 弹窗外观、动画时长 | `EditBridgeConfirmDialog.java`（`RISE_MS`、`SETTLE_MS`） |
| 逐字动画速度 | `EditBridgeFileOps.java` 的 `typeOut()`（`durationMs`） |
| 「不能重写」的判断 | `EditBridgeFileOps.write()` 的 `overwrite` 参数 + `EditBridgeServer` 的 409 |
| 给 AI 的规则 | `EditBridgeParser.aiPrompt()`（现在 8 条） |
| 免问窗口时长 | `EditBridgeGuard.java` 的 `TRUST_MS` |
| 新增接口 | `EditBridgeServer.java` 的 `RootHandler.handle()` |
| 扩展支持新站点 | `editbridge-extension/manifest.json` 的 `matches` + `content.js` 的选择器 |
| CORS / 令牌策略 | `EditBridgeServer.java` 的 `prepareCors()` / `checkToken()` |

想了解这些设计为什么这么做（包括卡顿、透明窗口、投影这些平台坑怎么解决的），看同目录的 `更新日志.md`。

---

## 十、Unreal Engine 支持（进行中，仅检测）

目标是把 EditBridge 从「AI → JetBrains IDE」扩到「AI → Unreal Engine」。**目前只做完了检测，没有任何 UE 文件读写能力**，请不要按「已经能用」来理解。

### 为什么不是自己写一个 UE 插件

UE 5.8 起内置了 Epic 官方的 **ModelContextProtocol** 插件，5.9 默认随编辑器启动，监听 `http://127.0.0.1:8000/mcp`（端口和路径可在 `Editor Preferences → Agentic Workflows → Model Context Protocol` 改）。既然 Epic 已经维护了一座桥，再自己写一个 C++ 编辑器插件、每个引擎版本重编一次，是重复劳动。所以方向定为：EditBridge 当 MCP 客户端，去连这个官方服务。

同时说清一个不会变的边界：网页版 AI 仍然连不上 `127.0.0.1`（CSP + Private Network Access），MCP 这条路只对**本机进程**（Claude Code、Codex、Cursor 之类）成立。

### 怎么检测本机有没有装

```bash
python3 tools/detect_ue.py                 # 人看的报告
python3 tools/detect_ue.py --json          # 给程序读
python3 tools/detect_ue.py --path /某个盘/UE_5.9   # 装在自定义位置时直接指过去
```

它会查：Epic Launcher 的 `LauncherInstalled.dat`、各平台常见安装根、`Engine/Build/Build.version`（版本以这个文件为准）、以及 `UnrealEditor` 可执行文件是否真的存在。只看目录名不算数——一个叫 `UE_5.9` 的空壳目录会被判成未安装。

退出码：`0` 找到目标版本并可用，`2` 未安装或版本不符，方便脚本判断。

### 没有 UE 也能验证这套逻辑

```bash
python3 tools/detect_ue.py --self-test
```

在临时目录里造 4 种假安装（空壳、完整 5.9、完整 5.8、缺编辑器），断言各自的结果。不读真实安装、不要求本机有引擎，任何机器几十毫秒跑完，4/4 通过即逻辑正常。加这个自测的直接原因是：维护者的机器装不下 UE，不能让「代码对不对」也依赖一台跑得动 UE 的电脑。

### 需要什么条件才能继续往前推

UE 5.9 官方 macOS 开发要求：**内存最低 16 GB**（推荐 32 GB），处理器最低 M1 / M2（视渲染特性），C++ 项目需要 Xcode 26.0+，此外还要几十 GB 磁盘。

**维护者的机器是 8 GB 内存的 M2，低于最低要求，装不下引擎。** 所以「检测」之后的每一步——MCP 握手、`tools/list` 返回什么、能不能安全地写 UE 项目文件——都需要在符合条件、且真的装了 5.9 的机器上验证。如果你有这样的环境，跑一遍 `detect_ue.py --json` 把结果贴到 Issue，就是当前最有用的贡献。

---

## 十一、Blender 支持：检测 + 实时建模

这一节分两层，别混着看：**上半部分是「发现 Blender 装在哪」**（0.1.6，只读不连）；**本节末尾《让它真的动起来》是 0.1.7 新增的驱动能力**。即便能驱动，也仍然不是双向连接——EditBridge 不读你的场景、不改你的 `.blend`，接口里也不会出现 `CONNECTED` 这种词。

### 调一次看看

```bash
curl http://127.0.0.1:7788/blender/status
curl "http://127.0.0.1:7788/blender/status?path=/Volumes/外置盘/Blender.app"
```

装了的话：

```json
{"ok":true,"status":"READY","installed":true,"running":false,"version":"4.2.3",
 "executablePath":"/Applications/Blender.app/Contents/MacOS/Blender",
 "architecture":"arm64","source":"applications","error":null,"note":"仅检测，未连接 Blender"}
```

没装就是一次正常回答，不是报错：

```json
{"ok":true,"status":"NOT_FOUND","installed":false,"running":false,"version":null,
 "executablePath":null,"architecture":null,"source":null,"error":null,"note":"仅检测，未连接 Blender"}
```

HTTP 状态码：正常检测恒为 200，判断检测结果看 `status` 字段，不要用状态码；用错方法（`POST` / `PUT` 等）返回 **405**，并在 `Allow` 头里写明只允许 `GET`。

### 四个状态

| status | 含义 |
|---|---|
| `NOT_FOUND` | 所有候选位置都没有 Blender |
| `FOUND` | 找到可执行文件，但版本读不出来（Info.plist 缺失或格式不认识） |
| `READY` | 找到可执行文件，版本也读到了 |
| `ERROR` | 找到线索但结构不对（比如 `Blender.app` 里没有 `Contents/MacOS/Blender`），或读取过程出错；`error` 里有人话说明 |

`installed` 表示"找到东西了"，`running` 表示"此刻有 Blender 进程"，两者都不等于"连上了"。

### 怎么找的，为什么这么找

- **候选**：`/Applications/Blender.app`、`~/Applications/Blender.app`、`/Applications` 下 `Blender*.app`（只列这一层，不递归）、`PATH` 里的 `blender`、`?path=` 参数或环境变量 `EDITBRIDGE_BLENDER_PATH`。
- **版本**：读 `Blender.app/Contents/Info.plist` 的 `CFBundleShortVersionString`。**故意不执行 `blender --version`**——那会把 Blender 拉起来，和"不自动启动、不后台常驻"的规矩冲突。
- **软链**：`PATH` 里拿到的通常是符号链接（`/usr/local/bin/blender` → `Blender.app/...`），会先解析真身再往上找 plist，所以 Homebrew 装的也读得到版本。
- **架构**：读 Mach-O 头前 256 字节。`0xFEEDFACF` 是单架构（`0x0100000C` → arm64，`0x01000007` → x86_64），`0xCAFEBABE` 是多架构，报 `universal`。
- **多候选**：按 `READY > FOUND > ERROR` 取最好的，一个坏掉的残骸 `.app` 不会盖住 `PATH` 里能用的那个。

整个检测只读两样东西：一个几 KB 的 plist、256 字节文件头。不写文件、不扫全盘、不碰 Blender 配置和项目。实测一次 50–90 ms（含 `curl` 自身开销）。

### 测试

```bash
javac -encoding UTF-8 -d /tmp/eb_test \
  src/dev/editbridge/MiniJson.java src/dev/editbridge/BlenderDetector.java \
  test/dev/editbridge/BlenderDetectorTest.java
java -cp /tmp/eb_test dev.editbridge.BlenderDetectorTest
```

假 `.app` 全造在系统临时目录，跑完自动删，不碰真实的 `/Applications`。覆盖：未安装、已安装、自定义路径、缺可执行文件、版本读不出、路径无权限、`PATH` 软链、x86_64 / universal 架构、坏候选不压过好候选，共 32 项断言。

### 下一阶段需要什么

1. **进程与通道**：Blender 默认不开监听端口，得靠它自带的 Python 或 Blender MCP 插件开一个本地 socket。
2. **握手**：先探通、再谈能力，不能假设对方接口长什么样。
3. **只读场景**：对象、材质、当前文件路径。
4. **写入**：按项目一贯规则，新建和改动都要弹确认窗。

第 1–3 步已在维护者机器上跑通（Blender 4.5.17 LTS / macOS 26.3）：命令能下发、零件能一个个出现、能渲染能另存。第 4 步——按项目规则往已有 `.blend` 里写东西——还没做。

---

### 让它真的动起来（0.1.7）

前面那些只是「发现 Blender 装在哪」。这一版开始，EditBridge 能真的驱动它。

![Blender 正在生成：右脚还没长出来](docs/images/blender-loading.jpg)

上图是生成到一半的样子：左脚本上还是空的，头栏写着「AI 生成 3D 模型加载中」，右上角是转圈的琥珀色徽章。零件是一条条下发的，所以你看到的是「长出来」，不是「一下全冒出来」。

![生成完成：徽章变蓝](docs/images/blender-success.jpg)

完成后徽章变蓝、显示对勾，停两秒多一点自己淡出，不用你点任何东西。渲染出来的成品：

![渲染结果](docs/images/blender-render.jpg)

IDE 这边同步显示状态，用的是和写文件时同一块毛玻璃卡片：

![IDE 里显示正在生成](docs/images/clion-generating.jpg)
![完成后变蓝](docs/images/clion-done.jpg)

#### 装 Blender 插件

把 `blender-addon/editbridge_blender` 整个文件夹放进 Blender 的 `scripts/addons`：

| 系统 | 目录 |
|---|---|
| macOS | `~/Library/Application Support/Blender/4.5/scripts/addons/` |
| Windows | `%APPDATA%\Blender Foundation\Blender\4.5\scripts\addons\` |
| Linux | `~/.config/blender/4.5/scripts/addons/` |

然后在 偏好设置 → 插件 里勾上 **EditBridge Bridge**。启用后它会：

- 在 `127.0.0.1:9877` 开一个只监听本机的端口
- 生成令牌 `~/.editbridge/blender_token`（权限 600），IDE 读同一个文件，两边都不用配置
- 在 3D 视口右上角画状态徽章

#### 调一次看看

```bash
TOKEN=$(cat ~/.editbridge/blender_token)

# 先确认活着
curl -H "X-EditBridge-Token: $TOKEN" http://127.0.0.1:9877/ping

# 走 IDE 转发（推荐：鉴权、日志、浮层都在 IDE 这一层）
curl -X POST -H "X-EditBridge-Token: $TOKEN" \
     -H "Content-Type: application/json" \
     -d '{"project":"你的项目名","cmd":"add_part",
          "params":{"shape":"cube","name":"box","loc":[0,0,1],
                    "scale":[1,1,1],"material":"teal"},
          "final":true}' \
     http://127.0.0.1:7788/blender/exec
```

#### 命令只有这些，多一个都执行不了

`ping` / `status` / `clear` / `add_part` / `move` / `recolor` / `camera` / `view_camera` / `light` / `world` / `render` / `save`

写死的白名单。Blender 侧不执行任意 Python，命令名不在表里直接报错；`render` 和 `save` 只接受绝对路径且父目录必须存在，挡掉 `../` 穿越；清理只删自己建的 `eb_` 前缀物体，你原来的场景一个不碰。

#### 这一步没做的事

- 不支持「实时双向」：不是改一下模型编辑器里就同步出代码，目前是 IDE 发指令、Blender 执行。
- 断线不会自动重连，下次请求报错，需要重开 Blender 插件。
- 跨平台只在 macOS 上实机跑过。Windows / Linux 用的是纯标准库（`http.server` + `os.path`）和按平台列举的字体路径，逻辑上没有平台分支，但没在真机上验证过。
