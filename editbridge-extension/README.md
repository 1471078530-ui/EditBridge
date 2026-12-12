# EditBridge 浏览器扩展

把网页 AI 代码块里的「复制代码」，变成代码块右下角的一个 **Send to IDE** 按钮。点一下，代码就在 CLion 里了——但**落盘前 IDE 里还会弹窗问你一次**，你不点 Allow 就不会写。

## 为什么网页 AI 需要它

网页里的 JS 受页面 `Content-Security-Policy` 的 `connect-src` 管着，向 `127.0.0.1` 发请求会被浏览器当场拦掉（报 `Refused to connect`），Chrome 还叠了一层 Private Network Access。换端口、绑 `0.0.0.0`、加令牌都没用。

扩展不一样：它的 service worker 用自己的 origin 发请求，只受 manifest 里 `host_permissions` 的约束，所以它是浏览器规则内唯一合法的通道。这也是这个模块存在的全部理由。

## 装法

1. 先装插件（0.1.5 或更高），确认 IDE 里 `Settings → Tools → EditBridge` 能看到「访问令牌」
2. 生成图标（仓库里不放二进制文件，所以本地生成一次；只需 Python 标准库）：

   ```bash
   cd editbridge-extension
   python3 tools/make_icons.py
   ```

   不跑也能加载，只是工具栏上显示 Chrome 默认的灰色拼图。

3. Chrome 打开 `chrome://extensions` → 右上角打开「开发者模式」
4. 点「加载未打包的扩展程序」，选这个 `editbridge-extension` 目录
5. 扩展会自动打开设置页：把 IDE 里那串令牌粘进去 → 保存 → 点「测试连接」
6. 看到「连上了：EditBridge 0.1.5（端口 7788）」就行了

> 改了 `content.js` / `background.js` 之后，要在 `chrome://extensions` 点扩展卡片上的刷新，并刷新已打开的 AI 页面，新代码才生效。

## 用法

在 ChatGPT / Claude / DeepSeek 的回复里，代码块右下角会有一个淡淡的 `Send to IDE`，鼠标移上去变亮，点一下：

- 认得出文件名（代码块上一行写的 `**src/main.cpp**`、`File: xxx`、代码首行 `// path: xxx`）→ 直接用
- 认不出 → 弹一个小输入框问你，预填按语言猜的名字（`src/snippet.cpp`）
- IDE 弹 `Allow AI to create new files?` → 点 **Allow** 才写，点 Don't create 什么都不写

成功/失败都会在页面底部弹一条提示，不再靠猜。

## 安全边界

| 规则 | 怎么保证 |
| --- | --- |
| 网页不能绕过确认写文件 | 写入仍然走 IDE 的 `EditBridgeGuard.confirmCreate()`，弹窗在 IDE 里，网页那头拿不到任何写权限 |
| 任意网站不能调本地服务 | 服务端只对 `chrome-extension://` / `moz-extension://` 的 Origin 回 CORS 头，普通网页连预检都过不了（403），响应里也不会出现任何 `Access-Control-*` |
| 身份校验 | 来自扩展的请求**必须**带对令牌，即使用户把「要求令牌」关掉也一样 |
| 路径穿越 | 沿用插件的 `EditBridgeFileOps.resolve()`：只允许项目内的相对路径，拒绝绝对路径和 `..` |
| 不覆盖已有文件 | `/write` 对已存在的文件返回 409，只允许新建；改已有文件走 `/edit` / `/append` |

## 文件

| 文件 | 作用 |
| --- | --- |
| `manifest.json` | MV3 声明：只申请 `storage` 和 `http://127.0.0.1/*`，只匹配 4 个 AI 站点 |
| `background.js` | 端口探测（7788–7797）、带令牌 `POST /write`、把结果回给页面 |
| `content.js` | 找代码块、注入按钮、抽代码/语言/文件名、提示条 |
| `content.css` | 按钮和提示条的样式（深色，尽量不抢页面原生样式） |
| `options.html` / `options.js` | 令牌、端口、项目名，以及「测试连接」 |
| `tools/make_icons.py` | 生成 16/48/128 图标，只用标准库 |

## 已知限制

- 只支持 ChatGPT、Claude、DeepSeek 三个站点（要加别的，改 `manifest.json` 的 `matches`，再在 `content.js` 里看代码块结构）
- 目前只能新建文件；改已有文件（409 时选「替换某段」或「追加」）、批量多文件、Firefox/Edge 适配还在做
- 站点改版可能让按钮注入失效，这时候刷新页面；还不行就是选择器要跟着改
- 必须开「开发者模式」加载未打包扩展。这是 Chrome 对未上架扩展的规矩，只能靠上架商店解决
