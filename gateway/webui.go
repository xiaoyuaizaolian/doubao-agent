package main

import (
	"net/http"
)

const webConsoleHTML = `<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>豆包 Agent 控制台</title>
<style>
:root{--bg:#f4f5f8;--sf:#fff;--ln:#e2e5ec;--ink:#0c0e14;--ink2:#545c6e;--ac:#3d5fe0}
*{box-sizing:border-box}
body{margin:0;font-family:system-ui,-apple-system,"PingFang SC",sans-serif;background:var(--bg);color:var(--ink)}
header{padding:12px 16px;background:var(--sf);border-bottom:1px solid var(--ln);display:flex;gap:8px;align-items:center;flex-wrap:wrap}
h1{font-size:16px;margin:0 8px 0 0}
input,select,textarea,button{font:inherit;border:1px solid var(--ln);border-radius:10px;padding:8px 10px;background:var(--sf);color:var(--ink)}
button{background:var(--ac);color:#fff;border:0;cursor:pointer}
button:disabled{opacity:.5}
#key{width:220px}
#model{max-width:260px}
main{max-width:860px;margin:0 auto;padding:10px}
#msgs{background:var(--sf);border:1px solid var(--ln);border-radius:14px;padding:12px;min-height:45vh;max-height:60vh;overflow:auto;white-space:pre-wrap}
.msg{margin:8px 0;padding:8px 10px;border-radius:12px;line-height:1.5}
.user{background:#eef1ff;margin-left:15%}
.assistant{background:#f7f8fb;margin-right:15%}
.think{color:#8b93a5}
footer{position:sticky;bottom:0;background:var(--bg);padding:8px 0;display:flex;gap:8px}
#input{flex:1;resize:vertical;min-height:44px;max-height:160px}
small{color:var(--ink2)}
</style>
</head>
<body>
<header>
<h1>豆包 Agent 控制台</h1>
<label>API Key <input id="key" type="password" placeholder="sk-..."></label>
<select id="model" title="模型"></select>
<button id="btnLoad">刷新模型</button>
<button id="btnClear">清空对话</button>
<span id="status"><small>本机网关 127.0.0.1:7865</small></span>
</header>
<main>
<div id="msgs"></div>
<footer>
<textarea id="input" placeholder="输入消息，Enter 发送，Shift+Enter 换行"></textarea>
<button id="btnSend">发送</button>
</footer>
<small>提示：也可以在本机用 adb forward tcp:7865 tcp:7865 后从电脑浏览器打开此页。</small>
</main>
<script>
var key = localStorage.getItem('doubao_agent_key') || '';
var messages = [];
var busy = false;
var elKey = document.getElementById('key');
var elModel = document.getElementById('model');
var elMsgs = document.getElementById('msgs');
var elInput = document.getElementById('input');
var elSend = document.getElementById('btnSend');
elKey.value = key;

function headers() {
  return { 'Content-Type': 'application/json', 'Authorization': 'Bearer ' + key };
}
function append(role, text) {
  var d = document.createElement('div');
  d.className = 'msg ' + role;
  d.textContent = text;
  elMsgs.appendChild(d);
  elMsgs.scrollTop = elMsgs.scrollHeight;
  return d;
}
function loadModels() {
  if (!key) { return; }
  fetch('/v1/models', { headers: headers() }).then(function (r) {
    if (!r.ok) { throw new Error('HTTP ' + r.status); }
    return r.json();
  }).then(function (j) {
    var cur = elModel.value;
    elModel.innerHTML = '';
    (j.data || []).forEach(function (m) {
      var o = document.createElement('option');
      o.value = m.id;
      o.textContent = (m.name || m.id) + (m.owned_by ? ' · ' + m.owned_by : '');
      elModel.appendChild(o);
    });
    if (cur) { elModel.value = cur; }
  }).catch(function (e) {
    document.getElementById('status').textContent = '模型加载失败：' + e.message;
  });
}
elKey.addEventListener('change', function () {
  key = elKey.value.trim();
  localStorage.setItem('doubao_agent_key', key);
  loadModels();
});
document.getElementById('btnLoad').addEventListener('click', loadModels);
document.getElementById('btnClear').addEventListener('click', function () {
  messages = [];
  elMsgs.innerHTML = '';
});
elSend.addEventListener('click', send);
elInput.addEventListener('keydown', function (e) {
  if (e.key === 'Enter' && !e.shiftKey) {
    e.preventDefault();
    send();
  }
});

function send() {
  var text = elInput.value.trim();
  if (!text || busy) { return; }
  if (!key) { alert('请先填写 API Key'); return; }
  var model = elModel.value;
  if (!model) { alert('请先刷新模型并选择一个模型'); return; }
  busy = true;
  elSend.disabled = true;
  messages.push({ role: 'user', content: text });
  append('user', text);
  elInput.value = '';
  var target = append('assistant', '');
  var answer = '';
  var reasoning = '';
  fetch('/v1/chat/completions', {
    method: 'POST',
    headers: headers(),
    body: JSON.stringify({ model: model, stream: true, messages: messages })
  }).then(function (r) {
    if (!r.ok) {
      return r.text().then(function (t) { throw new Error('HTTP ' + r.status + ' ' + t); });
    }
    var reader = r.body.getReader();
    var dec = new TextDecoder();
    var buf = '';
    function pump() {
      return reader.read().then(function (res) {
        if (res.done) {
          target.textContent = answer;
          messages.push({ role: 'assistant', content: answer });
          return;
        }
        buf += dec.decode(res.value, { stream: true });
        var parts = buf.split('\n\n');
        buf = parts.pop();
        parts.forEach(function (p) {
          var data = '';
          p.split('\n').forEach(function (line) {
            if (line.indexOf('data:') === 0) { data += line.slice(5).trim(); }
          });
          if (!data || data === '[DONE]') { return; }
          try {
            var j = JSON.parse(data);
            var d = j.choices && j.choices[0] && j.choices[0].delta;
            if (d && d.reasoning_content) { reasoning += d.reasoning_content; }
            if (d && d.content) { answer += d.content; }
            target.textContent = answer;
          } catch (e) {}
        });
        return pump();
      });
    }
    return pump();
  }).catch(function (e) {
    target.textContent = '错误：' + e.message;
  }).then(function () {
    busy = false;
    elSend.disabled = false;
  });
}
if (key) { loadModels(); }
</script>
</body>
</html>
`

func handleWebUI(w http.ResponseWriter, r *http.Request) {
	if r.URL.Path != "/" {
		http.NotFound(w, r)
		return
	}
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	_, _ = w.Write([]byte(webConsoleHTML))
}
