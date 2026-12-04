/** Admin test page (plain HTML/JS). Contains no secrets; the token is typed in and kept in page memory only. */
export const ADMIN_HTML = `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Hindi Jarvis Cloud - Admin</title>
<style>
  :root { color-scheme: dark; }
  body { margin: 0; font-family: system-ui, sans-serif; background: #040a12; color: #d7ecff; }
  main { max-width: 640px; margin: 0 auto; padding: 16px; }
  h1 { color: #7cd4ff; font-size: 20px; letter-spacing: 2px; margin: 8px 0 16px; }
  label { display: block; font-size: 13px; color: #7fa6c6; margin: 12px 0 4px; }
  input, textarea { width: 100%; box-sizing: border-box; padding: 10px; border-radius: 10px;
    border: 1px solid #1b4d7a; background: #0a1826; color: #d7ecff; font-size: 15px; }
  textarea { min-height: 70px; }
  .row { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 14px; }
  button { flex: 1 1 140px; padding: 12px; border-radius: 10px; border: 1px solid #2fa8ff;
    background: #1b4d7a; color: #d7ecff; font-size: 15px; cursor: pointer; }
  pre { white-space: pre-wrap; word-break: break-word; background: #0a1826; border: 1px solid #1b4d7a;
    border-radius: 10px; padding: 12px; min-height: 120px; font-size: 13px; }
  .hint { font-size: 12px; color: #7fa6c6; }
</style>
</head>
<body>
<main>
  <h1>HINDI JARVIS CLOUD</h1>
  <label for="token">Backend access token (kept in this page only)</label>
  <input id="token" type="password" autocomplete="off" placeholder="Paste JARVIS_ACCESS_TOKEN">
  <label for="model">Model (leave empty for default)</label>
  <input id="model" type="text" autocomplete="off" placeholder="gpt-4o-mini or gemini-2.5-flash">
  <label for="msg">Test message</label>
  <textarea id="msg">नमस्ते, आप कैसे हैं?</textarea>
  <div class="row">
    <button id="btnHealth">Health</button>
    <button id="btnModels">Models</button>
    <button id="btnChat">Test chat</button>
  </div>
  <p class="hint">Health needs no token. Models and chat need the token.</p>
  <pre id="out">Ready.</pre>
</main>
<script>
function $(id) { return document.getElementById(id); }
function authHeaders() {
  var t = $('token').value.trim();
  return t ? { 'Authorization': 'Bearer ' + t } : {};
}
function show(title, text) { $('out').textContent = title + '\\n' + text; }
function call(method, path, body) {
  var opts = { method: method, headers: authHeaders() };
  if (body) {
    opts.headers['Content-Type'] = 'application/json';
    opts.body = JSON.stringify(body);
  }
  show(method + ' ' + path, 'Working...');
  return fetch(path, opts)
    .then(function (r) { return r.text().then(function (t) { show(method + ' ' + path + ' -> HTTP ' + r.status, t); }); })
    .catch(function (e) { show(method + ' ' + path, 'Network error: ' + e.message); });
}
$('btnHealth').onclick = function () { call('GET', '/health'); };
$('btnModels').onclick = function () { call('GET', '/api/models'); };
$('btnChat').onclick = function () {
  var body = { messages: [{ role: 'user', content: $('msg').value }] };
  var m = $('model').value.trim();
  if (m) body.model = m;
  call('POST', '/api/chat', body);
};
</script>
</body>
</html>`;
