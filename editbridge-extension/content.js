/**
 * 网页侧的按钮注入。
 *
 * 它只做三件事：找到 AI 回复里的代码块、加一个「Send to IDE」按钮、
 * 把代码 + 路径交给后台去发请求。真正的网络请求在 background.js 里，
 * 因为页面自己的 fetch 会被 CSP 拦掉。
 *
 * 安全：这里拿不到任何写文件的权限，最终还是要 IDE 里弹窗由用户点 Allow。
 */

const BOUND = 'ebBound';
const BTN_CLASS = 'eb-send-btn';

// ---------- 路径识别 ----------

/** 看起来像项目内相对路径 */
function looksLikePath(s) {
  if (!s) {
    return false;
  }
  const p = s.trim();
  if (!p || p.length > 200) {
    return false;
  }
  if (p.includes('://') || p.startsWith('/') || p.startsWith('~')) {
    return false;
  }
  if (p.includes('..') || p.includes(' ')) {
    return false;
  }
  if (!/^[A-Za-z0-9_\-./+]+$/.test(p)) {
    return false;
  }
  return /\.[A-Za-z0-9]{1,8}$/.test(p);
}

/** 把 "**src/main.cpp**"、"File: src/main.cpp"、"文件：src/main.cpp" 洗成 "src/main.cpp" */
function cleanCandidate(raw) {
  let s = (raw || '').trim();
  s = s.replace(/^[#>*\-+\s]+/, '');
  s = s.replace(/^\/\/+\s*/, '');
  s = s.replace(/^\/\*+\s*/, '');
  s = s.replace(/\*+\/\s*$/, '');
  s = s.replace(/^(文件名|文件|路径|代码|filename|file|path|name)\s*[:：]\s*/i, '');
  s = s.replace(/[`*"'<>]/g, '').trim();
  s = s.replace(/[:：,，;；]+$/, '').trim();
  const sp = s.indexOf(' ');
  if (sp > 0 && looksLikePath(s.substring(0, sp))) {
    return s.substring(0, sp);
  }
  return s;
}

/** 从一段文字里找最后一行“像文件名的” */
function pathFromText(text) {
  if (!text) {
    return null;
  }
  const lines = text.split('\n').map((l) => l.trim()).filter(Boolean);
  for (let i = lines.length - 1; i >= 0 && i >= lines.length - 3; i--) {
    const p = cleanCandidate(lines[i]);
    if (looksLikePath(p)) {
      return p;
    }
  }
  return null;
}

/**
 * 在代码块附近找文件名。
 * AI 习惯把文件名单独写在代码块上面一行，但 DOM 里那一行常常是另一个元素，
 * 所以从 pre 往上走几层，每层都看看前面的兄弟节点。
 */
function findPathNear(pre) {
  let node = pre;
  for (let level = 0; level < 4 && node; level++) {
    let sib = node.previousElementSibling;
    let checked = 0;
    while (sib && checked < 3) {
      const t = (sib.innerText || '').trim();
      if (t) {
        const p = pathFromText(t);
        if (p) {
          return p;
        }
        checked++;
      }
      sib = sib.previousElementSibling;
    }
    node = node.parentElement;
  }
  return null;
}

/** 代码第一行是 // path: xxx 这种注释时直接用它，并从正文里摘掉 */
function pathFromFirstLine(code) {
  const lines = code.split('\n');
  let idx = -1;
  for (let i = 0; i < lines.length && i < 3; i++) {
    if (lines[i].trim()) {
      idx = i;
      break;
    }
  }
  if (idx < 0) {
    return null;
  }
  const m = lines[idx].match(/^(?:\/\/+|#+|\/\*+|<!--)\s*(?:path|file|filename|文件|路径)\s*[:：]\s*(.+?)\s*(?:-->|\*\/)?$/i);
  if (!m) {
    return null;
  }
  const p = cleanCandidate(m[1]);
  if (!looksLikePath(p)) {
    return null;
  }
  lines.splice(idx, 1);
  return { path: p, code: lines.join('\n') };
}

// ---------- 语言 ----------

const LANG_ALIASES = {
  'c++': 'cpp',
  cplusplus: 'cpp',
  'c#': 'csharp',
  cs: 'csharp',
  golang: 'go',
  py: 'python',
  js: 'javascript',
  ts: 'typescript',
  sh: 'bash',
  shell: 'bash',
  yml: 'yaml'
};

function normalizeLang(raw) {
  if (!raw) {
    return '';
  }
  const l = raw.trim().toLowerCase().replace(/^language-/, '');
  return LANG_ALIASES[l] || l;
}

function detectLang(pre, codeEl) {
  const cls = (codeEl && codeEl.className) || '';
  const m = String(cls).match(/language-([\w+#.-]+)/);
  if (m) {
    return normalizeLang(m[1]);
  }
  // 代码块顶部的语言标签，例如 ChatGPT 的 "C++"、Claude 的 "Python"
  const host = pre.parentElement;
  if (host) {
    const texts = Array.from(host.querySelectorAll('div,span,button'))
      .map((n) => (n.childElementCount === 0 ? (n.textContent || '').trim() : ''))
      .filter((t) => t && t.length <= 12);
    for (const t of texts) {
      const l = normalizeLang(t);
      if (['cpp', 'c', 'python', 'java', 'javascript', 'typescript', 'rust', 'go', 'html', 'css', 'json', 'bash', 'yaml', 'xml', 'csharp'].includes(l)) {
        return l;
      }
    }
  }
  return '';
}

function guessDefaultPath(lang) {
  switch (lang) {
    case 'python': return 'src/snippet.py';
    case 'java': return 'src/Main.java';
    case 'javascript': return 'src/snippet.js';
    case 'typescript': return 'src/snippet.ts';
    case 'html': return 'index.html';
    case 'css': return 'style.css';
    case 'json': return 'data.json';
    case 'bash': return 'script.sh';
    case 'c': return 'src/snippet.c';
    case 'csharp': return 'src/Snippet.cs';
    case 'rust': return 'src/main.rs';
    case 'go': return 'main.go';
    case 'yaml': return 'data.yaml';
    case 'xml': return 'data.xml';
    default: return 'src/snippet.cpp';
  }
}

// ---------- 提示条 ----------

let toastTimer = null;
function toast(text, kind) {
  let el = document.getElementById('eb-toast');
  if (!el) {
    el = document.createElement('div');
    el.id = 'eb-toast';
    document.body.appendChild(el);
  }
  el.textContent = text;
  el.className = 'eb-toast eb-toast-' + (kind || 'info');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => {
    el.className = 'eb-toast eb-toast-hide';
  }, 4200);
}

// ---------- 按钮 ----------

function extractCode(pre, codeEl) {
  const raw = (codeEl && codeEl.innerText) || pre.innerText || '';
  // 有些站点会把行号渲染进来，去掉纯数字行首
  return raw.replace(/\r\n/g, '\n').replace(/\n+$/, '');
}

function sendFromButton(btn, pre, codeEl) {
  if (btn.dataset.busy === '1') {
    return;
  }
  const lang = detectLang(pre, codeEl);
  const codeWithNoPath = extractCode(pre, codeEl);
  if (!codeWithNoPath.trim()) {
    toast('这段代码是空的', 'warn');
    return;
  }

  let path = pathFromFirstLine(codeWithNoPath) ? pathFromFirstLine(codeWithNoPath).path : findPathNear(pre);
  let content = codeWithNoPath;
  const firstLine = pathFromFirstLine(codeWithNoPath);
  if (firstLine) {
    path = firstLine.path;
    content = firstLine.code;
  }
  if (!path) {
    path = window.prompt('这段代码存成哪个文件？（相对项目根目录）', guessDefaultPath(lang));
    if (!path) {
      toast('没有填路径，没发送', 'warn');
      return;
    }
    if (!looksLikePath(cleanCandidate(path))) {
      toast('这个路径不能用：要相对路径、不能有空格和 ..', 'warn');
      return;
    }
    path = cleanCandidate(path);
  }

  btn.dataset.busy = '1';
  btn.classList.add('eb-btn-busy');
  const label = btn.textContent;
  btn.textContent = '发送中…';

  chrome.runtime.sendMessage(
    { type: 'editbridge:send', payload: { path, content, lang } },
    (res) => {
      btn.dataset.busy = '0';
      btn.classList.remove('eb-btn-busy');
      btn.textContent = label;
      if (chrome.runtime.lastError) {
        toast('扩展和后台断开了，刷新页面再试', 'error');
        return;
      }
      if (res && res.ok) {
        toast(res.message, 'ok');
      } else {
        toast((res && res.message) || '发送失败', 'error');
      }
    }
  );
}

function makeButton(pre, codeEl) {
  const btn = document.createElement('button');
  btn.className = BTN_CLASS;
  btn.type = 'button';
  btn.textContent = 'Send to IDE';
  btn.title = '把这段代码送进本机 IDE（落盘前 IDE 里还会再问你一次）';
  btn.addEventListener('click', (e) => {
    e.preventDefault();
    e.stopPropagation();
    sendFromButton(btn, pre, codeEl);
  });
  return btn;
}

function scan() {
  const pres = document.querySelectorAll('pre');
  pres.forEach((pre) => {
    if (pre.dataset[BOUND] === '1') {
      return;
    }
    const text = (pre.innerText || '').trim();
    if (!text || text.length < 8) {
      return;
    }
    const codeEl = pre.querySelector('code');
    const host = pre.parentElement;
    if (!host) {
      return;
    }
    pre.dataset[BOUND] = '1';
    if (window.getComputedStyle(host).position === 'static') {
      host.style.position = 'relative';
    }
    host.appendChild(makeButton(pre, codeEl));
  });
}

// 流式输出会不断加新块，所以轻量轮询 + DOM 变化都触发一次扫描
let scheduled = false;
function scheduleScan() {
  if (scheduled) {
    return;
  }
  scheduled = true;
  setTimeout(() => {
    scheduled = false;
    scan();
  }, 400);
}

scan();
setInterval(scan, 1500);
const observer = new MutationObserver(scheduleScan);
observer.observe(document.body, { childList: true, subtree: true });
