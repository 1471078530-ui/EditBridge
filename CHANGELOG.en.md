# EditBridge Changelog

Current version: 0.1.7 (Blender add-on 0.1.1)
Date: 2026-12-12

> Blender is now driven, not just detected. Roadmap: [PROJECT_STATUS.md](PROJECT_STATUS.md).

---

## 0.1.7: Blender goes from "detected" to "driven"

New module `blender-addon/editbridge_blender` (pure Python, standard library only):

- loopback-only HTTP endpoint on `127.0.0.1:9877`; shared token at `~/.editbridge/blender_token` (mode 600), read by both sides, so nothing to configure
- fixed command whitelist: `ping`, `status`, `clear`, `add_part`, `move`, `recolor`, `camera`, `view_camera`, `light`, `world`, `render`, `save`. No arbitrary Python execution
- commands are pumped one per timer tick, so parts appear one at a time instead of all at once
- viewport overlay: amber spinner while building, blue check when done, fades by itself
- `render` and `save` accept absolute paths only, and the parent directory must exist (blocks `../` traversal)
- cleanup only removes objects it created (the `eb_` prefix), never the user's own scene

Server side: `GET /blender/ping` and `POST /blender/exec`. Both proxy to the add-on. While a command runs, the editor shows the same frosted-glass card used for file writes — "AI is generating a 3D model", turning blue with "Done" on the final command.

Verified end to end on macOS 26.3 + Blender 4.5.17 + CLion 2026.2: 16 commands built a robot, rendered in 23 s with 56 MB peak memory.

Known limits: no real-time two-way sync, no auto-reconnect, and Windows / Linux are implemented but not tested on real hardware.

The editor card first said "AI is generating a 3D model". It was wrong: the editor should talk about code, Blender is the one building a 3D model. It now reads "AI is generating code", with `blender · cmd · project` on the second line saying where the command actually went.

### After 0.1.7: add-on 0.1.1, security and stability pass (BLENDER-003)

No new features, just tightening the transport layer:

- **P0**: the whole body of `_pump` is now inside `try`. A `bpy.app.timers` callback that raises gets the timer silently unregistered by Blender — after that every `/exec` hangs until timeout and only a restart fixes it. Nothing escapes the callback now.
- **P1**: request bodies are capped at 1 MB; a larger `Content-Length` gets `413` instead of being read on the sender's word.
- **P1**: before rendering, the overlay says "Rendering 3D view / the window will freeze for a moment, don't force-quit". Synchronous rendering is how Blender works; this only stops people from killing the process thinking it crashed.
- **P2**: token comparison uses `hmac.compare_digest`; new tokens are 32 hex chars; `~/.editbridge` is `0700`; if the token file cannot be written the add-on prints a warning with the path instead of silently falling back to an in-memory token the IDE can never match.
- **P3**: `status` reports `busy` from `overlay.is_busy()` (same source as `/ping`); the version lives in `ADDON_VERSION` (0.1.1) instead of two hard-coded strings.

Two files come with it: `blender-addon/test_security.py` (22 checks, repeatable) and `blender-addon/BLENDER-003.md` (findings, fixes, results).

Verified: 22/22 pass (4 auth checks return 401, 4 body checks return 400/413, 4 path checks return 400, five commands in a row all succeed and `status` still answers afterwards). P0 was tested separately by replacing the overlay calls with functions that always raise — `_pump` still returned and the next command still ran.

Not in this version: paths are still not confined to the project root (needs a protocol change, left for BLENDER-004), and rendering still blocks the main thread (it just says so now).

---

## 0.1.6: answer only "is it installed?"

`GET /blender/status` reads `Blender.app/Contents/Info.plist` and the first bytes of the Mach-O header, and reports `installed` / `version` / `executablePath` / `architecture` (arm64 / x86_64 / universal) / `running`, with status `NOT_FOUND` / `FOUND` / `READY` / `ERROR`.

This version deliberately does nothing else: no Blender process is started, nothing is downloaded, nothing is installed, no disk is scanned, no user config is touched. Finding Blender is not the same as connecting to it, so it never claims CONNECTED.

`GET` only; anything else gets `405` with `Allow: GET`.

## 0.1.5: a legal door for the browser extension

New module `editbridge-extension` (Chrome MV3) puts a "Send to IDE" button on code blocks in web AI pages. Two small changes on the plugin side make it possible at all:

1. **CORS preflight.** The extension's service worker sends a custom header, so the browser preflights with `OPTIONS`. The server used to answer that with 401. Now CORS headers and the preflight pass only for `chrome-extension://` / `moz-extension://` origins; plain web pages still get 403 and never see an `Access-Control-*` header.
2. **Private Network Access.** Chrome asks for `Access-Control-Allow-Private-Network: true` when a page or extension reaches loopback, otherwise the request dies anyway.

One rule got stricter: **requests from a browser extension must always carry the right token**, even when "require token" is off. The command-line AI path is unchanged (loopback only, local processes only).

Logs are distinguishable now: extension writes say "browser extension wrote …".

Verified with curl pretending to be the extension: preflight → 204 with the right headers; web page preflight → 403 with no CORS headers; wrong token → 401; right token → the IDE confirmation dialog appears; three writes with nobody clicking anything → all three denied, no file created.

## 0.1.4: the bare code a web AI's "Copy code" button actually gives you

0.1.3 fixed path detection, but missed the most common case of all: the "Copy code" button on ChatGPT / Claude / DeepSeek copies **the code only** — no ```` ``` ```` fence and no filename line above it. Tested on a real Chrome + web ChatGPT session:

- 0.1.3: after clicking copy, nothing happened at all. The parser only knew fenced blocks, `parseBlocks()` returned an empty list and `handle()` returned on its first line.
- 0.1.4: the same bare code is treated as one path-less block, the language is guessed from the code, a small dialog asks where it should go, then the usual `Allow AI to create new files?` confirmation writes it and opens it in the editor.

Implementation: `EditBridgeParser.parseClipboard()` — a clipboard-only entry point, so the paste area and the HTTP API behave exactly as before. Fenced blocks still go through `parseBlocks()`; the bare-code path is only tried when nothing was found.

The bare-code test is deliberately strict so copying chat text never pops a dialog: 2+ non-empty lines (or 30+ chars), the old punctuation check, and a count of "code-looking lines" (ending in `;` `{` `}`, or starting with `#include`, `def`, `class`, `public`, `return`, `console.` …) — at least two such lines. Six cases were checked: bare C++ ✅, bare Python ✅, fenced block with filename above ✅ (unchanged), chat text ❌ ignored, a timestamped log line ❌ ignored (this one used to be a false positive), single short line ❌ ignored.

## 0.1.3: it actually catches what a web AI gives you

Date: 2026-12-05

**Why**: 0.1.2 shipped clipboard watch and then tripped over its own first step. Paste what ChatGPT or Claude's "Copy code" button produces and the plugin stayed silent — the parser only accepted a `path=` inside the fence or a `<<<FILE:>>>` marker, and the copy button output carries **no path at all**. The filename normally sits on the line above the block. The channel worked; the door was shut.

**What changed**

- **Three more real-world path styles are recognised.** Besides `path=` in the fence: a standalone filename line right above the block (`**src/main.cpp**`, `### src/main.cpp`, `File: src/main.cpp`, `文件：src/main.cpp`), and a path comment as the first line inside the block (`// path: src/main.cpp`, `# file: tools/run.py` — that line is stripped and never lands in the file).
- **If there really is no path, you get asked.** A small prompt, pre-filled with a name guessed from the language (cpp → `src/snippet.cpp`, py → `src/snippet.py`, plus java/js/ts/html/css and more). Cancel writes nothing. The plugin never invents a filename on its own.
- **New setting "Ask me for a path when the clipboard block has none"**, on by default. Turn it off to go back to silently skipping.
- **Stricter path detection**: URLs, absolute paths and anything containing `..` are rejected, and nearby text is only consulted when the block itself looks like code (2+ lines or long enough), so copying a chat message will not pop a dialog.
- Parser split into `parseBlocks()` (every block, path may be null) and `parse()` (path required); the paste panel and the HTTP API behave exactly as before.

**Verified**: 12 parser cases (bold filename, heading style, `File:` prefix, Chinese label, path comment, fenced `path=`, native marker, short and long path-less blocks, plain chat text, a URL as a decoy, an explanatory line above the block) all behave as intended; on the real machine, copying `**src/claude_style.cpp**` plus a code block logged `剪贴板检测到 1 个待写入文件 → 用户允许创建 1 个新文件 → 剪贴板写入 src/claude_style.cpp`, and the file landed and opened in the editor.

**Cost**: one more setting, on by default — copying a path-less block will prompt once. Turn it off if that is too chatty.

---

## 0.1.2: web AI gets a way in

Date: 2026-12-05

**Why**: after 0.1.1 I actually tested whether a web-based AI can drive the plugin. It cannot, structurally. Calling `127.0.0.1:7788` from a ChatGPT page is refused by the page's own `Content-Security-Policy` (`connect-src` allow-list); the console shows `Refused to connect because it violates the document's Content Security Policy`. Changing the port, binding `0.0.0.0` or adding a token does not help. So that path had to change channel: not the network, the clipboard.

**What changed**

- **Clipboard watch** (off by default). Copy a fenced block that carries a path (```` ```cpp path=src/xxx.cpp ```` or `<<<FILE: xxx>>>`) on any AI web page; the plugin parses it, asks for confirmation, writes the file and opens it. No network request is made, so CSP, CORS and Private Network Access simply do not apply — which is why it works with ChatGPT, Claude, Gemini, Doubao, DeepSeek and whatever ships next, with no per-site code. Blocks without a path, plain prose and images are ignored; the same content is handled once.
- **Fixed `/ping` version**: it was hard-coded to `0.1.0`, so a fresh 0.1.1 install still reported 0.1.0. It now reads the real version from `plugin.xml`.
- **Fixed the settings page `reset()`**: it skipped the "allow whole-file overwrite" checkbox.
- **Confirmation denials are logged distinctly**: "user clicked Don't create", "dialog was closed by something else" and "dialog failed" used to collapse into one line.
- **`build.sh` reads the version from `plugin.xml`**, so the artifact name can no longer drift from the version inside.

**Cost**: one new setting, off by default. Turning it on means the plugin watches your clipboard, so it is opt-in; any copied block with a path will trigger a confirmation.

---

## 0.1.1: fix the port, switch to English, run on Windows

Date: 2026-12-05

**Why**: three things that would have hit a first-time user directly. The endpoint handed to the AI was hard-coded to `7788`, while the server deliberately shifts ports — once it shifted, the AI could never connect. The confirmation dialog was Chinese-only, so a non-Chinese user could not tell which button meant "deny". And the plugin had only ever run on macOS; a Windows user was likely to meet a misaligned window on the very first request.

**What changed**

- **The endpoint is no longer hard-coded.** The prompt text copied by "Copy API usage" had `127.0.0.1:7788` baked into a string. But the server tries 10 ports when 7788 is taken, so after a shift the AI was handed a dead address and kept failing. It now reads the port the server actually listens on.
- **The confirmation dialog is in English.** Title, subtitle, `Allow` / `Don't create`, the 10-minute trust link and the overflow line are all English now, matching the bilingual docs.
- **Windows and Linux use the native dialog.** The custom card was tuned on macOS (rounded window shape, 1px ring, per-frame window movement). On Windows the font metrics, DPI scaling and window stacking are not guaranteed to match, and a broken dialog is worse than a plain one. So outside macOS the plugin defaults to the IDE's native confirmation dialog; a new setting lets you switch back to the custom card.
- **`plugin.xml` gained change-notes**, a bilingual description, and a real vendor name instead of the placeholder.

**Cost**: one new setting ("use native confirmation dialog"), defaulted per platform (off on macOS, on elsewhere). Existing `editbridge.xml` files have no such field, so they pick up the default — nothing breaks.

---

## Renamed to EditBridge

**Why**: the original name CLEON was a placeholder and said nothing about what the plugin does. EditBridge states it outright — it builds a bridge between an AI and the editor.

**What changed**: not just the display name. Plugin name, plugin id, Java package, all 12 class names, tool window title, settings page, log prefix, settings file name, install directory and build artifact were all renamed. The old plugin directory is removed so two builds can never race for the same port.

**Cost**: the settings file was renamed, so previous settings reset to defaults.

---

## AI can now modify existing code instead of only appending

**Why**: the previous version banned all rewriting so an AI could not destroy a file — with the side effect that it could not change a single function either. Users had to delete code by hand and ask the AI to write it again. That was a design defect.

**What changed**: new `/edit` endpoint. You send the original snippet and the replacement; the plugin finds that snippet in the file, swaps it, and leaves every other byte untouched.

- If the snippet is not found it returns **409** and tells the caller to run `GET /read` first to check spaces, indentation and line breaks — an AI can correct itself from that error
- Multiple matches also fail, asking for a longer snippet or an explicit replace-all
- Resending a whole file is still rejected (`/write` returns 409 for existing files)

**Along the way**: added `/lines` to read a line range and `/open` to open a file; fixed the directory tree listing children of `.idea` and `build` — those subtrees are now skipped entirely.

---

## AI can fetch its own context

**Why**: previously an AI could only learn the project structure or which file you were editing if you pasted it manually. That is passive.

**What changed**: new `/context` returns, in one call, the currently open file, your selected code with its line range, the caret line, the 8 most recently modified files, and a two-level directory tree. The AI no longer has to ask which file you are working on.

---

## A "don't ask again for 10 minutes" option in the confirm dialog

**Why**: the safety confirmation is right, but creating a dozen small files a day means a dozen popups. People eventually switch the confirmation off entirely, which is less safe than the popup was.

**What changed**: a small text link on the far left of the button row. It only takes effect when clicked, applies only to the current project, only for 10 minutes, then reverts to asking. The panel status line shows the remaining time, and a "Cancel trust" button takes it back at any moment.

**Why it is not prominent**: the default should lean safe. This is a pressure valve, not the main path.

---

## Panel rebuilt, feedback is clearer

**Why**: previously there was only a log stream, so you had to scroll to find out which files were written; and the copy-paste flow had too many steps.

**What changed**:

- New "Write from clipboard" button: read clipboard → parse → write, in one step
- New "This write" area, one row per file, green for success, red for failure, **click a row to open the file**
- The paste area shows "N files detected" live, so you know whether parsing worked before clicking
- On completion the status line changes colour and reports "N succeeded / M failed"

---

## Ban on rewriting existing files (how it came about)

**Why**: the most dangerous thing an AI can do is resend a whole file — one slip and the entire file is replaced by a broken version.

**What changed**:

> **This is enforced at the API layer, not by prompting.** The prompt merely reminds the AI; what actually stops it is a server-side check.

`/write` on an existing file returns **409** immediately. To add code use `/append`; to change a section use `/edit`. In the panel, existing files automatically fall back to appending. A settings toggle allows whole-file overwrite, off by default, and it only affects manual panel use — the API never allows it.

---

## Dialog motion and appearance

**Why**: the first version used the platform's native prompt, which looks nothing like macOS; the hand-drawn replacement was smooth-looking but stuttered.

### What users can perceive

- A hand-drawn Apple-style card rising slowly from the bottom centre of the screen, with a mist that dissolves as it settles
- "Allow" is a secondary grey button on the left, "Don't create" is the blue primary button on the right; `Esc` and `Enter` both count as refusing
- File paths in a monospaced font with a small icon coloured by extension; hover to see the full path
- Information split into four blocks: title / one-line explanation / file card / safety note, instead of one dense paragraph
- No stutter, no ghosting, no dropped frames

### Implementation notes

**How the stutter was fixed**: an earlier build used a full-screen opaque window that captured the screen behind it and blurred it as a backdrop. Showing it blocked the UI thread for about a second and the animation managed only two or three frames. The window is now exactly the size of the card, its content is fully static, and only its position is moved by the system compositor. The animation became smooth immediately — about 19ms per frame in measurement.

**The cost**: no outer drop shadow. Leaving a margin, pasting a captured background, sampling an average colour, sampling the four corners — every variant left a visible rectangle that did not match the real background, because the window is opaque; and per-pixel transparency does not work on macOS with this JBR. The window is therefore clipped to the card's rounded corners, without a shadow.

---

## Initial release

**Why**: let any AI write code straight into a CLion project, without copying back and forth between a chat window and an editor.

**What it is**: a dependency-free plugin that opens an endpoint on the local loopback address. An AI can deliver files over HTTP or by pasting file blocks; each file is written to disk, the project tree refreshes, the file opens in the editor, and new files get a character-by-character reveal animation.

**Technical choice**: the Gradle route was dropped (it requires downloading 1–2GB of IDE SDK). The plugin is compiled directly against CLion's bundled JDK and platform jars — a few seconds per build, 70KB artifact.

---

## Known limitations

- The dialog has no outer drop shadow (reason above)
- Only tested on macOS with CLion 2026.2; other platforms and versions are unverified
- **Primarily built for CLion.** It uses only general platform APIs, but PyCharm, IntelliJ IDEA, WebStorm and other JetBrains IDEs have not been fully tested — they may work, or may differ in UI or API behaviour
- The browser extension has only been loaded in Chrome; Firefox / Edge / Safari are unverified
- "Content preview" and "multi-file selection" in the dialog are not implemented
- The Blender add-on has only been run on Blender 4.5.17 LTS / macOS arm64; Windows / Linux are untested on real hardware
- Rendering is synchronous, so the Blender window freezes while it runs; paths are not yet confined to the project root

---

## Developer notes: pitfalls

This section is for people modifying the code; ordinary use does not require it. Reading it before touching the plugin saves a lot of time.

| Problem | Conclusion |
|---|---|
| Editing a document directly from a timer callback | Forbidden by the platform. Wrap it in a command plus a write action, and post every frame back to the UI thread |
| Project startup hook | The new API only accepts the Kotlin coroutine form; in Java you must implement the matching signature and return a `Unit` instance |
| Monospace font helper | Not present in this version; use `Font.MONOSPACED` |
| Per-pixel window transparency on macOS | Setting it has no effect; the window still renders as a black rectangle |
| Leaving a margin on an opaque window for a shadow | Always shows a rectangle that does not match the real background; clip to rounded corners instead |
| First show of a full-screen window | Blocks the UI thread for about a second; the animation drops to three frames |
| An exception in a timer callback | Blender unregisters the timer silently, so every later command hangs until timeout. Wrap the whole body in `try` |
