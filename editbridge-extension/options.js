const els = {
  token: document.getElementById('token'),
  port: document.getElementById('port'),
  project: document.getElementById('project'),
  save: document.getElementById('save'),
  test: document.getElementById('test'),
  status: document.getElementById('status')
};

function setStatus(text, cls) {
  els.status.textContent = text;
  els.status.className = cls || '';
}

async function load() {
  const s = await chrome.storage.local.get({ token: '', port: 0, project: '' });
  els.token.value = s.token || '';
  els.port.value = s.port || 0;
  els.project.value = s.project || '';
}

async function save() {
  const port = Number(els.port.value) || 0;
  await chrome.storage.local.set({
    token: els.token.value.trim(),
    port: port,
    project: els.project.value.trim()
  });
  setStatus('已保存', 'ok');
}

async function test() {
  setStatus('正在连…', '');
  const res = await chrome.runtime.sendMessage({ type: 'editbridge:status' });
  if (res && res.ok) {
    setStatus('连上了：EditBridge ' + res.version + '（端口 ' + res.port + '）', 'ok');
    return;
  }
  const reason = res && res.reason;
  if (reason === 'bad-token') {
    setStatus('连到服务了，但令牌不对。去 IDE 设置里重新复制一次。', 'bad');
  } else {
    setStatus('没连上。检查：CLion 开着吗？EditBridge 服务在跑吗？', 'bad');
  }
}

els.save.addEventListener('click', save);
els.test.addEventListener('click', test);
load();
