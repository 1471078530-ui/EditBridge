# EditBridge — Product Overview

## In one sentence

EditBridge is a bridge: it carries code written by an AI straight into real files inside your CLion project, so you stop copying and pasting between a chat window and the IDE.

---

## The problem it solves

This is what writing code with an AI actually looks like today:

1. Describe what you want in the chat
2. The AI produces a long block of code
3. You click copy
4. Switch to CLion, find the file, select all, paste, save
5. The build fails, switch back, paste the error to the AI
6. Repeat steps 3–5

For one file that is tolerable. When a change touches five or six files, the loop runs a dozen times. **The real time sink is the moving of text, not the writing of it.**

EditBridge deletes steps 3 and 4: the AI's output lands directly in files on disk, CLion refreshes and opens them in the editor, you watch the code appear line by line, then hit ⌘F9 to build.

---

## What form it takes

Not a standalone app, not a web service — a **plugin that lives inside CLion**:

- It runs inside the IDE, so every IDE capability is available for editing what it writes
- It opens an HTTP endpoint on `127.0.0.1`, reachable only from this machine
- No extra runtime, no network, no account, no third-party libraries
- 70KB

It is not tied to any single AI vendor. Doubao, ChatGPT, Claude, DeepSeek, local models — anything that can output text or send an HTTP request can drive it.

---

## Three kinds of users, three ways to use it

### 1. Everyday users: paste

Copy a prompt to the AI → the AI replies in a fixed format → paste the whole reply into the panel → click once.

No technical knowledge required; the web version of any chat AI works. Markdown code blocks with a path are also accepted, so an AI that forgets the format still gets through.

### 2. Tool-capable users: let the AI call the API

Hand the API notes to an AI or agent that can make network requests, and it reads context, writes files and edits code by itself.
On this path there is **no copy-paste at all** — you just look at the result.

### 3. Tinkerers: script it

The API is plain HTTP plus JSON. Batch file generation or batch edits from shell or Python work fine.

---

## Core capabilities

| Capability | What it does |
|---|---|
| Create a file | Write to disk, refresh the project tree, open in the editor, with a 2.8-second reveal animation |
| Modify an existing file | `/edit` replaces exactly one section; every other byte stays as it was |
| Append code | `/append` continues at the end of the file |
| Read context | `/context` returns the current file, your selection, recent changes and the directory tree in one call |
| Read a file | Whole file, or a line range with line numbers |
| Create a directory, open a file | `/mkdir`, `/open` |
| Generate in Blender | `/blender/exec` forwards modelling commands to the Blender add-on. Parts appear one at a time in the 3D viewport; a small badge shows amber while building and turns blue when done, and the editor shows the same progress card |

---

## Design stance: safe first, but not annoying

This is where most of the effort went. Giving an AI a channel that can write into your project is handing someone the handle of a knife, so the rules have to live in code — not in a prompt politely asking the AI to behave.

**Four hard rules**

1. **A new file needs your approval.** A broken dialog, a closed project, a thread error — all treated as refusal. Better to write nothing than to write the wrong thing.
2. **An existing file may not be rewritten wholesale.** Only a precise section edit, or an append at the end. One bad move then costs at most a function, never the whole file.
3. **Only files you explicitly asked for.** A passing "I also added a README for you" in a long answer does not get written.
4. **Nothing outside the project directory.** After resolution, a relative path must stay inside the project root.

**But safety does not mean interrupting constantly**, so there are pressure valves:

- The primary button is "Don't create" and `Esc` also refuses — the default leans safe
- When creating files rapidly you can click "don't ask again for 10 minutes": current project only, 10 minutes only, cancellable from the panel at any time
- A refusal never leaves a half-written file: either the whole write happens, or not a single byte

---

## Compared with other approaches

| Approach | Difference |
|---|---|
| Manual copy-paste | EditBridge removes the transport, and every write is auditable (log plus result list) |
| Letting an AI drive the terminal or the filesystem | That has no guard rails. EditBridge asks on every creation and forbids whole-file overwrite |
| A generic bridge such as MCP | Usually needs a runtime, service configuration and an account. EditBridge is zero-config: install and go |
| An AI assistant plugin inside the IDE | Those mean "an AI inside the IDE"; EditBridge means "any AI can enter this IDE", with no vendor lock-in |

---

## What it cannot do

Stating the boundaries is more useful than listing strengths:

- **It cannot judge whether your code is correct.** It puts bytes in the right place; compiling and logic are up to you and the AI
- **It cannot police writes that bypass it.** Editing a file by hand, or an AI using another tool to touch the disk, never passes through its rules
- **It is not a test or build tool.** The job ends when the file is written; it does not compile for you
- **It cannot cross machines.** It listens on loopback only, so other devices on your LAN cannot reach it (deliberately)
- **It is not a collaboration tool.** One person, one machine

---

## Privacy

- The server binds `127.0.0.1` only; the outside network cannot reach it
- No data is sent to any server; the plugin itself does not use the network
- No account, no telemetry, no cloud sync
- Your code stays on your own disk; the AI only delivers content through your local endpoint
- For stricter isolation, enable "require access token" — every request then needs `X-EditBridge-Token`

---

## Current status

- Version: 0.1.7
- Target: CLion 2026.2 (build CL-262), macOS
- Blender, end to end on macOS 26.3 + Blender 4.5.17: 16 commands built a robot and rendered it in 23 s at 56 MB peak memory. The add-on is pure Python (standard library only), loopback-only, token-checked, whitelist-only
- Verified: new-file gate (allow / refuse / trust window), reveal animation, `/edit` precise replacement (unique match, not found, multiple matches, replace-all), `/write` whole-file rewrite rejection, `/context`, tree pruning, dialog rise animation (about 19ms per frame)

Known limitations:

- The dialog has no outer drop shadow (per-pixel transparency does not work with macOS + this JBR, and leaving a margin always shows a rectangle; the window is clipped to rounded corners instead)
- Only tested on macOS with CLion 2026.2
- Content preview and multi-file selection in the dialog are not implemented
- Blender: the add-on carries Windows and Linux font paths and no platform-specific calls, but only macOS has actually been run; there is no real-time two-way sync and no auto-reconnect
