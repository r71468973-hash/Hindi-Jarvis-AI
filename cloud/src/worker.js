/**
 * Hindi Jarvis AI - Cloudflare Worker backend.
 *
 * Dependency-free ES modules. All secrets come from Worker secrets/bindings:
 *   JARVIS_ACCESS_TOKEN  (required)  shared secret the Android app sends as Bearer token
 *   GROQ_API_KEY         (optional)  enables Groq models (free tier)
 *   OPENAI_API_KEY       (optional)  enables OpenAI models
 *   GEMINI_API_KEY       (optional)  enables Gemini models
 *   FISH_AUDIO_API_KEY   (optional)  enables /api/tts (Fish Audio voices)
 *
 * Endpoints
 *   GET  /health                  public liveness check (no secrets, no provider details)
 *   GET  /api/models              enabled models, auto-routing and TTS status   (auth)
 *   POST /api/chat                text chat, optional tools                     (auth)
 *   POST /api/chat/stream         text chat, streamed as Server-Sent Events     (auth)
 *   POST /api/voice               voice request (transcript)                    (auth)
 *   POST /api/tts                 speech audio (audio/mpeg) via Fish Audio      (auth)
 *   POST /v1/chat/completions     OpenAI-compatible; used by the current Android app (auth)
 *   GET  /admin                   mobile admin/test page (contains no secrets)
 */
import { HttpError, json, fail, html, methodNotAllowed } from './http.js';
import {
  PROVIDER_ORDER,
  allowedModels,
  providerFor,
  hasKey,
  autoCandidates,
  resolveRoute,
  runCompletion,
  streamCompletion,
  DEFAULT_TEMPERATURE,
  MAX_OUTPUT_TOKENS
} from './providers.js';
import { ttsConfigured, validateTtsText, resolveVoice, synthesizeSpeech } from './tts.js';
import { splitList } from './providers.js';
import { ADMIN_HTML } from './admin.js';

const MAX_BODY_BYTES = 32 * 1024;
const MAX_MESSAGES = 20;
const MAX_MESSAGE_CHARS = 2000;
const MAX_TRANSCRIPT_CHARS = 1000;
const MAX_TOOLS = 16;
const MAX_TOOL_CALLS_PER_MESSAGE = 16;
const MAX_TOOL_SCHEMA_CHARS = 4000;
const TOOL_NAME_PATTERN = /^[a-zA-Z0-9_-]{1,64}$/;
const DEFAULT_RATE_LIMIT_PER_MINUTE = 30;

const encoder = new TextEncoder();

// Best-effort per-isolate rate limiter. Workers run many isolates, so this is a
// first line of defence only. For strict limits, bind a Cloudflare Rate Limiting
// binding or a Durable Object (see cloud/README.md).
const rateBuckets = new Map();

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

const invalidMessage = () =>
  new HttpError(400, 'invalid_messages', 'Each message needs a valid role, text content, and tool fields.');

/** Validates one tool call that an assistant message is replaying (from an earlier model turn). */
function normalizeToolCalls(list) {
  if (!Array.isArray(list) || list.length > MAX_TOOL_CALLS_PER_MESSAGE) throw invalidMessage();
  return list.map((tc) => {
    if (!tc || typeof tc !== 'object') throw invalidMessage();
    if (typeof tc.id !== 'string' || !tc.id || tc.id.length > 100) throw invalidMessage();
    if (typeof tc.name !== 'string' || !TOOL_NAME_PATTERN.test(tc.name)) throw invalidMessage();
    if (typeof tc.arguments !== 'string' || tc.arguments.length > MAX_TOOL_SCHEMA_CHARS) throw invalidMessage();
    return { id: tc.id, name: tc.name, arguments: tc.arguments };
  });
}

function normalizeMessage(m) {
  if (!m || typeof m !== 'object') throw invalidMessage();

  if (m.role === 'tool') {
    if (typeof m.tool_call_id !== 'string' || !m.tool_call_id || m.tool_call_id.length > 100) throw invalidMessage();
    if (typeof m.content !== 'string') throw invalidMessage();
    return { role: 'tool', tool_call_id: m.tool_call_id, content: m.content.slice(0, MAX_MESSAGE_CHARS) };
  }

  // "system" is rejected on purpose: the server owns the system prompt.
  if (m.role !== 'user' && m.role !== 'assistant') throw invalidMessage();
  if (m.content !== undefined && m.content !== null && typeof m.content !== 'string') throw invalidMessage();

  const content = typeof m.content === 'string' ? m.content : '';
  const toolCalls = m.role === 'assistant' && m.tool_calls !== undefined ? normalizeToolCalls(m.tool_calls) : [];
  if (!content.trim() && toolCalls.length === 0) throw invalidMessage();

  const out = { role: m.role, content: content.slice(0, MAX_MESSAGE_CHARS) };
  if (toolCalls.length) out.tool_calls = toolCalls;
  return out;
}

/** Strict validation for the messages sent to the model. */
function normalizeMessages(list) {
  if (!Array.isArray(list) || list.length === 0) {
    throw new HttpError(400, 'invalid_messages', 'messages must be a non-empty array.');
  }
  const cleaned = list.slice(-MAX_MESSAGES).map(normalizeMessage);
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

/** Validates OpenAI-style function tools. Only "function" tools are accepted. */
function normalizeTools(list) {
  if (list === undefined || list === null) return [];
  const bad = () => new HttpError(400, 'invalid_tools', 'tools must be an array of at most 16 function definitions.');
  if (!Array.isArray(list) || list.length > MAX_TOOLS) throw bad();
  return list.map((t) => {
    const fn = t && t.type === 'function' ? t.function : null;
    if (!fn || typeof fn.name !== 'string' || !TOOL_NAME_PATTERN.test(fn.name)) throw bad();
    if (fn.description !== undefined && (typeof fn.description !== 'string' || fn.description.length > 500)) throw bad();
    if (!fn.parameters || typeof fn.parameters !== 'object' || Array.isArray(fn.parameters)) throw bad();
    if (JSON.stringify(fn.parameters).length > MAX_TOOL_SCHEMA_CHARS) throw bad();
    const out = { name: fn.name, parameters: fn.parameters };
    if (fn.description) out.description = fn.description;
    return { type: 'function', function: out };
  });
}

function messagesNeedTools(messages) {
  return messages.some((m) => m.role === 'tool' || (m.tool_calls && m.tool_calls.length > 0));
}

function languageOf(value) {
  return value === 'en' || value === 'hi' ? value : undefined;
}

/** Response body for the Jarvis chat endpoints. Extra fields appear only when they apply. */
function chatResult(route, result) {
  const out = { model: result.model, provider: result.provider, reply: result.reply };
  if (result.toolCalls.length) out.tool_calls = result.toolCalls;
  if (route.mode === 'auto') out.fallbackUsed = result.fallbackUsed;
  return out;
}

async function handleModels(request, env) {
  const models = allowedModels(env).map((id) => ({ id, provider: providerFor(id, env) }));
  const providers = Object.fromEntries(PROVIDER_ORDER.map((p) => [p, hasKey(p, env)]));
  const chain = autoCandidates(env).map((c) => c.provider);
  return json({
    default: env.DEFAULT_MODEL || models[0]?.id || 'auto',
    models,
    auto: { id: 'auto', available: chain.length > 0, order: chain },
    providers,
    tts: { configured: ttsConfigured(env), voices: splitList(env.FISH_AUDIO_VOICE_IDS) }
  });
}

async function handleChat(request, env) {
  const body = await readJson(request);
  const messages = normalizeMessages(body.messages);
  const tools = normalizeTools(body.tools);
  const needsTools = tools.length > 0 || messagesNeedTools(messages);
  const route = resolveRoute(env, body.model, { needsTools });
  const t = Number(body.temperature);
  const result = await runCompletion(env, route, messages, languageOf(body.language), {
    temperature: Number.isFinite(t) ? Math.min(Math.max(t, 0), 1) : DEFAULT_TEMPERATURE,
    tools
  });
  return json(chatResult(route, result));
}

async function handleChatStream(request, env) {
  const body = await readJson(request);
  const messages = normalizeMessages(body.messages);
  const tools = normalizeTools(body.tools);
  if (tools.length || messagesNeedTools(messages)) {
    throw new HttpError(400, 'tools_not_supported_in_stream', 'Tool calling is available on /api/chat only.');
  }
  const route = resolveRoute(env, body.model, { needsTools: false });
  const iterator = streamCompletion(env, route, messages, languageOf(body.language))[Symbol.asyncIterator]();

  // Wait for the first item before answering. Setup errors (bad key, unreachable provider)
  // then get a normal JSON error response instead of a broken stream.
  const first = await iterator.next();

  const frame = (event, data) => encoder.encode(`event: ${event}\ndata: ${JSON.stringify(data)}\n\n`);
  const encodeItem = (item) => (item.type === 'delta'
    ? frame('delta', { text: item.text })
    : frame('done', { model: item.model, provider: item.provider, fallbackUsed: item.fallbackUsed }));

  let buffered = first;
  const stream = new ReadableStream({
    async pull(controller) {
      try {
        let step;
        if (buffered) {
          step = buffered;
          buffered = null;
        } else {
          step = await iterator.next();
        }
        if (step.done) {
          controller.close();
        } else {
          controller.enqueue(encodeItem(step.value));
        }
      } catch (err) {
        // The stream has already started, so the error is sent as an event, not as an HTTP status.
        const code = err instanceof HttpError ? err.code : 'internal_error';
        const message = err instanceof HttpError ? err.message : 'Internal server error.';
        controller.enqueue(frame('error', { error: { code, message } }));
        controller.close();
      }
    },
    cancel() {
      return iterator.return ? iterator.return() : undefined;
    }
  });

  return new Response(stream, {
    status: 200,
    headers: {
      'Content-Type': 'text/event-stream; charset=utf-8',
      'Cache-Control': 'no-store',
      'X-Accel-Buffering': 'no'
    }
  });
}

async function handleVoice(request, env) {
  const body = await readJson(request);
  const transcript = typeof body.transcript === 'string' ? body.transcript.trim().slice(0, MAX_TRANSCRIPT_CHARS) : '';
  if (!transcript) {
    throw new HttpError(400, 'invalid_transcript', 'transcript must be non-empty text from on-device speech recognition.');
  }
  const route = resolveRoute(env, body.model, { needsTools: false });
  const history = normalizeHistory(body.history);
  const messages = [...history, { role: 'user', content: transcript }];
  const result = await runCompletion(env, route, messages, languageOf(body.language));
  // "reply" is plain text meant to be spoken by Android TextToSpeech.
  return json(chatResult(route, result));
}

async function handleOpenAICompatible(request, env) {
  const body = await readJson(request);
  const messages = normalizeMessages(body.messages);
  const route = resolveRoute(env, body.model, { needsTools: messagesNeedTools(messages) });
  const t = Number(body.temperature);
  const temperature = Number.isFinite(t) ? Math.min(Math.max(t, 0), 1) : DEFAULT_TEMPERATURE;
  const maxTokens = Number(body.max_tokens) || MAX_OUTPUT_TOKENS;
  const result = await runCompletion(env, route, messages, languageOf(body.language), { temperature, maxTokens });
  return json({
    id: `jarvis-${crypto.randomUUID()}`,
    object: 'chat.completion',
    created: Math.floor(Date.now() / 1000),
    model: result.model,
    choices: [{ index: 0, message: { role: 'assistant', content: result.reply }, finish_reason: 'stop' }]
  });
}

async function handleTts(request, env) {
  const body = await readJson(request);
  const text = validateTtsText(body.text);
  if (body.format !== undefined && body.format !== 'mp3') {
    throw new HttpError(400, 'unsupported_format', 'Only format "mp3" is supported.');
  }
  const voiceId = resolveVoice(env, body.voice_id);
  return synthesizeSpeech(env, { text, voiceId });
}

const API_ROUTES = {
  '/api/models': { method: 'GET', handler: handleModels },
  '/api/chat': { method: 'POST', handler: handleChat },
  '/api/chat/stream': { method: 'POST', handler: handleChatStream },
  '/api/voice': { method: 'POST', handler: handleVoice },
  '/api/tts': { method: 'POST', handler: handleTts },
  '/v1/chat/completions': { method: 'POST', handler: handleOpenAICompatible }
};

async function route(request, env, url) {
  const path = url.pathname;

  if (path === '/health') {
    if (request.method !== 'GET') return methodNotAllowed();
    return json({ ok: true, service: 'hindi-jarvis-cloud', time: new Date().toISOString() });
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
