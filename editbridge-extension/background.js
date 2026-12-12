/**
 * EditBridge 浏览器扩展的后台。
 *
 * 为什么真正的网络请求必须放在这里：网页里的 JS 受页面 CSP 的 connect-src 管着，
 * 连不到 127.0.0.1；扩展的 service worker 不受页面 CSP 约束，只受自己 manifest 里
 * host_permissions 的约束，所以这条路是浏览器规则内唯一合法的通道。
 */

const PORT_START = 7788;
// 插件在 7788 被占用时会自动往后试 10 个端口，这里跟着扫同一段
const PORT_COUNT = 10;

async function getSettings() {
  return chrome.storage.local.get({ token: '', port: 0, project: '' });
}

function timeoutSignal(ms) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), ms);
  return { signal: controller.signal, done: () => clearTimeout(timer) };
}

/** 探一个端口，返回 {ok, status, body} ；连不上返回 null */
async function probe(port, token) {
  const t = timeoutSignal(1500);
  try {
    const res = await fetch('http://127.0.0.1:' + port + '/ping', {
      headers: { 'X-EditBridge-Token': token },
      cache: 'no-store',
      signal: t.signal
    });
    let body = null;
    try {
      body = await res.json();
    } catch (e) {
      body = null;
    }
    return { ok: res.ok, status: res.status, body };
  } catch (e) {
    return null;
  } finally {
    t.done();
  }
}

/**
 * 找到在跑的服务。
 * 返回 {ok:true, port, version, token} 或 {ok:false, reason:'no-ide'|'bad-token'|'offline'}
 */
async function findService() {
  const s = await getSettings();
  const ports = [];
  if (s.port) {
    ports.push(s.port);
  }
  for (let i = 0; i < PORT_COUNT; i++) {
    const p = PORT_START + i;
    if (!ports.includes(p)) {
      ports.push(p);
    }
  }

  let sawUnauthorized = false;
  for (const port of ports) {
    const r = await probe(port, s.token);
    if (!r) {
      continue;
    }
    if (r.ok && r.body && r.body.ok) {
      return { ok: true, port, version: r.body.version, token: s.token, body: r.body };
    }
    if (r.status === 401) {
      sawUnauthorized = true;
    }
  }
  if (sawUnauthorized) {
    return { ok: false, reason: 'bad-token' };
  }
  return { ok: false, reason: 'no-ide' };
}

async function post(port, token, path, payload) {
  const t = timeoutSignal(12000);
  try {
    const res = await fetch('http://127.0.0.1:' + port + path, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'X-EditBridge-Token': token
      },
      body: JSON.stringify(payload),
      signal: t.signal
    });
    let body = null;
    try {
      body = await res.json();
    } catch (e) {
      body = null;
    }
    return { status: res.status, body };
  } catch (e) {
    return { status: 0, body: null };
  } finally {
    t.done();
  }
}

/** 把一段代码送进 IDE，返回给 content script 的提示文案 */
async function sendCode({ path, content, lang }) {
  if (!content || !content.trim()) {
    return { ok: false, message: '这段代码是空的，没发送' };
  }
  if (!path || !path.trim()) {
    return { ok: false, message: '没有文件路径，没发送' };
  }

  const svc = await findService();
  if (!svc.ok) {
    if (svc.reason === 'bad-token') {
      return { ok: false, message: '令牌不对：去扩展设置里填 IDE 里显示的那个令牌' };
    }
    return { ok: false, message: '没连上 IDE：CLion 开着吗？EditBridge 服务在跑吗？' };
  }

  const s = await getSettings();
  const r = await post(svc.port, svc.token, '/write', {
    project: s.project || '',
    path: path.trim(),
    content,
    open: true
  });

  if (r.status === 200 && r.body && r.body.ok) {
    return { ok: true, message: '已写入 ' + r.body.file, file: r.body.file };
  }
  if (r.status === 409) {
    return { ok: false, message: '这个文件已经存在，插件不会整篇覆盖（' + path + '）' };
  }
  if (r.status === 401) {
    return { ok: false, message: '令牌不对：去扩展设置里重新填' };
  }
  if (r.status === 0) {
    return { ok: false, message: '请求没发出去，IDE 可能刚关了' };
  }
  const err = (r.body && r.body.error) ? r.body.error : ('HTTP ' + r.status);
  return { ok: false, message: 'IDE 返回：' + err };
}

chrome.runtime.onMessage.addListener((msg, sender, sendResponse) => {
  if (!msg || msg.type !== 'editbridge:send') {
    return false;
  }
  sendCode(msg.payload || {})
    .then((res) => sendResponse(res))
    .catch((e) => sendResponse({ ok: false, message: '扩展内部错误：' + e.message }));
  return true; // 异步回复
});

chrome.runtime.onMessage.addListener((msg, sender, sendResponse) => {
  if (!msg || msg.type !== 'editbridge:status') {
    return false;
  }
  findService()
    .then((r) => sendResponse(r))
    .catch(() => sendResponse({ ok: false, reason: 'no-ide' }));
  return true;
});

chrome.runtime.onInstalled.addListener(() => {
  chrome.runtime.openOptionsPage();
});

chrome.action.onClicked.addListener(() => {
  chrome.runtime.openOptionsPage();
});
