/**
 * Hindi Jarvis AI - Cloudflare Worker backend.
 *
 * Dependency-free ES module. All secrets come from Worker secrets/bindings:
 *   JARVIS_ACCESS_TOKEN  (required)  shared secret the Android app sends as Bearer token
 *   OPENAI_API_KEY       (optional)  enables OpenAI models
 *   GEMINI_API_KEY       (optional)  enables Gemini models
 *
 * Endpoints
 *   GET  /health                  public liveness check (no secrets, no provider details)
 *   GET  /api/models              list enabled models           (auth)
 *   POST /api/chat                text chat                     (auth)
 *   POST /api/voice               voice request (transcript)    (auth)
 *   POST /v1/chat/completions     OpenAI-compatible; used by the current Android app (auth)
 *   GET  /admin                   mobile admin/test page (contains no secrets)
 */

const MAX_BODY_BYTES = 32 * 1024;
const MAX_MESSAGES = 20;
const MAX_MESSAGE_CHARS = 2000;
const MAX_TRANSCRIPT_CHARS = 1000;
const MAX_OUTPUT_TOKENS = 500;
const DEFAULT_TEMPERATURE = 0.6;
const UPSTREAM_TIMEOUT_MS = 25000;
const DEFAULT_RATE_LIMIT_PER_MINUTE = 30;

const encoder = new TextEncoder();

// Best-effort per-isolate rate limiter. Workers run many isolates, so this is a
// first line of defence only. For strict limits, bind a Cloudflare Rate Limiting
// binding or a Durable Object (see cloud/README.md).
const rateBuckets = new Map();

class HttpError extends Error {
  constructor(status, code, message) {
    super(message);
    this.status = status;
    this.code = code;
  }
}

function json(body, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      'Content-Type': 'application/json; charset=utf-8',
      'Cache-Control': 'no-store'
    }
  });
}

function fail(status, code, message) {
  return json({ error: { code, message } }, status);
}

function html(body) {
  return new Response(body, {
    status: 200,
    headers: {
      'Content-Type': 'text/html; charset=utf-8',
      'Cache-Control': 'no-store',
      'Content-Security-Policy': "default-src 'self'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'self'"
    }
  });
}

function methodNotAllowed() {
  return fail(405, 'method_not_allowed', 'Method not allowed for this endpoint.');
}

/** Constant-time string comparison so the token cannot be guessed by timing. */
function safeEqual(a, b) {
  const x = encoder.encode(a);
  const y = encoder.encode(b);
  let diff = x.length ^ y.length;
  const len = Math.max(x.length, y.length);
  for (let i = 0; i < len; i++) {
    diff |= (x[i] || 0) ^ (y[i] || 0);
  }
  return diff === 0;
}

function authorize(request, env) {
  const expected = env.JARVIS_ACCESS_TOKEN;
  // Fail closed: if the token is not configured, nothing is served.
  if (!expected) {
    throw new HttpError(503, 'server_misconfigured', 'JARVIS_ACCESS_TOKEN is not set on the server.');
  }
  const header = request.headers.get('Authorization') || '';
  const given = header.startsWith('Bearer ') ? header.slice(7).trim() : '';
  if (!given || !safeEqual(given, expected)) {
    throw new HttpError(401, 'unauthorized', 'Invalid or missing access token.');
  }
}

function rateLimit(request, env) {
  const limit = Number(env.RATE_LIMIT_PER_MINUTE) || DEFAULT_RATE_LIMIT_PER_MINUTE;
  const ip = request.headers.get('cf-connecting-ip') || 'unknown';
  const now = Date.now();
  if (rateBuckets.size > 10000) rateBuckets.clear(); // crude memory guard
  let bucket = rateBuckets.get(ip);
  if (!bucket || now >= bucket.resetAt) {
    bucket = { count: 0, resetAt: now + 60000 };
    rateBuckets.set(ip, bucket);
  }
  bucket.count += 1;
  if (bucket.count > limit) {
    throw new HttpError(429, 'rate_limited', 'Too many requests. Please wait a minute.');
  }
}

async function readJson(request) {
  const text = await request.text();
  if (encoder.encode(text).length > MAX_BODY_BYTES) {
    throw new HttpError(413, 'payload_too_large', 'Request body is too large.');
  }
  let data;
  try {
    data = JSON.parse(text);
  } catch {
    throw new HttpError(400, 'invalid_json', 'Request body must be valid JSON.');
  }
  if (!data || typeof data !== 'object' || Array.isArray(data)) {
    throw new HttpError(400, 'invalid_body', 'Request body must be a JSON object.');
  }
  return data;
}

/** Strict validation for the messages sent to the model. */
function normalizeMessages(list) {
  if (!Array.isArray(list) || list.length === 0) {
    throw new HttpError(400, 'invalid_messages', 'messages must be a non-empty array.');
  }
  const cleaned = list.slice(-MAX_MESSAGES).map((m) => {
    // "system" is rejected on purpose: the server owns the system prompt.
    if (!m || (m.role !== 'user' && m.role !== 'assistant') || typeof m.content !== 'string' || !m.content.trim()) {
      throw new HttpError(400, 'invalid_messages', 'Each message needs role "user" or "assistant" and non-empty text content.');
    }
    return { role: m.role, content: m.content.slice(0, MAX_MESSAGE_CHARS) };
  });
  if (!cleaned.some((m) => m.role === 'user')) {
    throw new HttpError(400, 'invalid_messages', 'messages must include at least one user message.');
  }
  return cleaned;
}

/** Lenient history for voice requests: invalid entries are dropped, not rejected. */
function normalizeHistory(list) {
  if (!Array.isArray(list)) return [];
  return list
    .filter((m) => m && (m.role === 'user' || m.role === 'assistant') && typeof m.content === 'string' && m.content.trim())
    .slice(-(MAX_MESSAGES - 1))
    .map((m) => ({ role: m.role, content: m.content.slice(0, MAX_MESSAGE_CHARS) }));
}

function allowedModels(env) {
  return (env.ALLOWED_MODELS || 'gpt-4o-mini')
    .split(',')
    .map((s) => s.trim())
    .filter(Boolean);
}

function providerFor(model) {
  return model.startsWith('gemini') ? 'gemini' : 'openai';
}

function resolveModel(env, requested) {
  const allowed = allowedModels(env);
  const model = typeof requested === 'string' && requested.trim() ? requested.trim() : env.DEFAULT_MODEL || allowed[0];
  if (!allowed.includes(model)) {
    throw new HttpError(400, 'model_not_allowed', 'This model is not enabled on the server. See GET /api/models.');
  }
  return { model, provider: providerFor(model) };
}

function systemPrompt(language) {
  const langRule = language === 'en'
    ? 'Reply in English.'
    : language === 'hi'
      ? 'Reply in Hindi (Devanagari script).'
      : 'Reply in the same language the user writes in (Hindi or English).';
  return [
    'You are Jarvis, a helpful, concise personal assistant.',
    langRule,
    'Keep answers short and clear so they can be read aloud.',
    'If you are unsure about a fact, say so instead of guessing.',
    'Never ask for or reveal passwords, API keys or other secrets.'
  ].join(' ');
}

async function upstreamJson(url, init, provider) {
  let res;
  try {
    res = await fetch(url, { ...init, signal: AbortSignal.timeout(UPSTREAM_TIMEOUT_MS) });
  } catch (err) {
    const timedOut = err && (err.name === 'TimeoutError' || err.name === 'AbortError');
    console.error(JSON.stringify({ event: 'upstream_error', provider, reason: timedOut ? 'timeout' : 'network' }));
    throw timedOut
      ? new HttpError(504, 'upstream_timeout', 'The AI provider did not respond in time. Try again.')
      : new HttpError(502, 'upstream_unreachable', 'Could not reach the AI provider. Try again.');
  }
  if (!res.ok) {
    // Log only the status. Never forward the provider's body: it can echo request data.
    console.error(JSON.stringify({ event: 'upstream_status', provider, status: res.status }));
    if (res.status === 429) {
      throw new HttpError(429, 'provider_rate_limited', 'The AI provider rate limit was reached. Try later.');
    }
    throw new HttpError(502, 'provider_error', 'The AI provider returned an error.');
  }
  try {
    return await res.json();
  } catch {
    throw new HttpError(502, 'provider_error', 'The AI provider returned an unreadable response.');
  }
}

async function callOpenAI(env, model, messages, language, opts) {
  if (!env.OPENAI_API_KEY) {
    throw new HttpError(503, 'provider_not_configured', 'OPENAI_API_KEY is not set on the server.');
  }
  const base = (env.OPENAI_BASE_URL || 'https://api.openai.com/v1').replace(/\/+$/, '');
  const data = await upstreamJson(`${base}/chat/completions`, {
    method: 'POST',
    headers: {
      Authorization: `Bearer ${env.OPENAI_API_KEY}`,
      'Content-Type': 'application/json'
    },
    body: JSON.stringify({
      model,
      temperature: opts.temperature,
      max_tokens: opts.maxTokens,
      messages: [{ role: 'system', content: systemPrompt(language) }, ...messages]
    })
  }, 'openai');
  const reply = data && data.choices && data.choices[0] && data.choices[0].message && data.choices[0].message.content;
  return typeof reply === 'string' ? reply.trim() : '';
}

async function callGemini(env, model, messages, language, opts) {
  if (!env.GEMINI_API_KEY) {
    throw new HttpError(503, 'provider_not_configured', 'GEMINI_API_KEY is not set on the server.');
  }
  const base = (env.GEMINI_BASE_URL || 'https://generativelanguage.googleapis.com/v1beta').replace(/\/+$/, '');
  // The key goes in a header, not the URL, so it cannot end up in logs or error output.
  const data = await upstreamJson(`${base}/models/${encodeURIComponent(model)}:generateContent`, {
    method: 'POST',
    headers: {
      'x-goog-api-key': env.GEMINI_API_KEY,
      'Content-Type': 'application/json'
    },
    body: JSON.stringify({
      systemInstruction: { parts: [{ text: systemPrompt(language) }] },
      contents: messages.map((m) => ({
        role: m.role === 'assistant' ? 'model' : 'user',
        parts: [{ text: m.content }]
      })),
      generationConfig: {
        temperature: opts.temperature,
        maxOutputTokens: opts.maxTokens
      }
    })
  }, 'gemini');
  const parts = data && data.candidates && data.candidates[0] && data.candidates[0].content && data.candidates[0].content.parts;
  const reply = Array.isArray(parts) ? parts.map((p) => (p && p.text) || '').join('') : '';
  return reply.trim();
}

async function generateReply(env, model, provider, messages, language, opts = {}) {
  const options = {
    temperature: opts.temperature ?? DEFAULT_TEMPERATURE,
    maxTokens: Math.min(opts.maxTokens || MAX_OUTPUT_TOKENS, MAX_OUTPUT_TOKENS)
  };
  const reply = provider === 'gemini'
    ? await callGemini(env, model, messages, language, options)
    : await callOpenAI(env, model, messages, language, options);
  if (!reply) {
    throw new HttpError(502, 'empty_reply', 'The AI returned an empty reply. Try rephrasing.');
  }
  return reply;
}

function languageOf(value) {
  return value === 'en' || value === 'hi' ? value : undefined;
}

async function handleModels(request, env) {
  const models = allowedModels(env).map((id) => ({ id, provider: providerFor(id) }));
  return json({ default: env.DEFAULT_MODEL || models[0].id, models });
}

async function handleChat(request, env) {
  const body = await readJson(request);
  const { model, provider } = resolveModel(env, body.model);
  const messages = normalizeMessages(body.messages);
  const reply = await generateReply(env, model, provider, messages, languageOf(body.language));
  return json({ model, provider, reply });
}

async function handleVoice(request, env) {
  const body = await readJson(request);
  const transcript = typeof body.transcript === 'string' ? body.transcript.trim().slice(0, MAX_TRANSCRIPT_CHARS) : '';
  if (!transcript) {
    throw new HttpError(400, 'invalid_transcript', 'transcript must be non-empty text from on-device speech recognition.');
  }
  const { model, provider } = resolveModel(env, body.model);
  const history = normalizeHistory(body.history);
  const messages = [...history, { role: 'user', content: transcript }];
  const reply = await generateReply(env, model, provider, messages, languageOf(body.language));
  // "reply" is plain text meant to be spoken by Android TextToSpeech.
  return json({ model, provider, reply });
}

async function handleOpenAICompatible(request, env) {
  const body = await readJson(request);
  const { model, provider } = resolveModel(env, body.model);
  const messages = normalizeMessages(body.messages);
  const t = Number(body.temperature);
  const temperature = Number.isFinite(t) ? Math.min(Math.max(t, 0), 1) : DEFAULT_TEMPERATURE;
  const maxTokens = Number(body.max_tokens) || MAX_OUTPUT_TOKENS;
  const reply = await generateReply(env, model, provider, messages, languageOf(body.language), { temperature, maxTokens });
  return json({
    id: `jarvis-${crypto.randomUUID()}`,
    object: 'chat.completion',
    created: Math.floor(Date.now() / 1000),
    model,
    choices: [{ index: 0, message: { role: 'assistant', content: reply }, finish_reason: 'stop' }]
  });
}

const API_ROUTES = {
  '/api/models': { method: 'GET', handler: handleModels },
  '/api/chat': { method: 'POST', handler: handleChat },
  '/api/voice': { method: 'POST', handler: handleVoice },
  '/v1/chat/completions': { method: 'POST', handler: handleOpenAICompatible }
};

async function route(request, env, url) {
  const path = url.pathname;

  // Root: a small index so opening the bare URL shows the service instead of a 404.
  if (path === '/') {
    if (request.method !== 'GET') return methodNotAllowed();
    return json({
      ok: true,
      service: 'hindi-jarvis-ai',
      endpoints: ['GET /health', 'GET /api/models', 'POST /api/chat', 'POST /api/voice', 'POST /v1/chat/completions', 'GET /admin']
    });
  }
  if (path === '/health') {
    if (request.method !== 'GET') return methodNotAllowed();
    return json({ ok: true, service: 'hindi-jarvis-ai', time: new Date().toISOString() });
  }
  if (path === '/admin') {
    if (request.method !== 'GET') return methodNotAllowed();
    return html(ADMIN_HTML);
  }

  const entry = API_ROUTES[path];
  if (!entry) return fail(404, 'not_found', 'Not found.');
  if (request.method !== entry.method) return methodNotAllowed();

  authorize(request, env);
  rateLimit(request, env);
  return entry.handler(request, env);
}

export default {
  async fetch(request, env) {
    const started = Date.now();
    const url = new URL(request.url);
    let response;
    try {
      response = await route(request, env, url);
    } catch (err) {
      if (err instanceof HttpError) {
        response = fail(err.status, err.code, err.message);
      } else {
        console.error(JSON.stringify({ event: 'unhandled', message: String(err && err.message).slice(0, 200) }));
        response = fail(500, 'internal_error', 'Internal server error.');
      }
    }
    // Request log line: no bodies, no tokens, no client IPs.
    console.log(JSON.stringify({
      event: 'request',
      method: request.method,
      path: url.pathname,
      status: response.status,
      ms: Date.now() - started
    }));
    return response;
  }
};

// Admin page: plain HTML/JS, no secrets. The access token is typed in by the operator,
// kept only in the page's memory, and never stored or embedded.
const ADMIN_HTML = `<!doctype html>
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
