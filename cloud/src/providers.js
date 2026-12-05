/**
 * AI provider layer: Groq, OpenAI and Gemini.
 *
 * Routing
 *   - A specific model (e.g. "gpt-4o-mini") goes to its own provider only. No fallback,
 *     because the caller chose that model on purpose.
 *   - model "auto" (or no model, when DEFAULT_MODEL is "auto") tries the providers in order
 *     Groq -> OpenAI -> Gemini. Only providers with a key and an allowed default model are
 *     used. A provider is skipped to the next one only when it is unavailable (timeout,
 *     network, 429, 5xx, empty reply). Bad input and bad tokens never fall back.
 *
 * Streaming
 *   - Fallback happens only before the first text is sent to the client. Once text has
 *     reached the client, a failure is reported as an error event, never silently switched.
 *
 * Keys are read from Worker secrets only and are never placed in URLs or responses.
 */
import { HttpError } from './http.js';
import { upstreamFetch, checkUpstreamStatus, readUpstreamJson } from './upstream.js';

export const PROVIDER_ORDER = ['groq', 'openai', 'gemini'];
export const DEFAULT_TEMPERATURE = 0.6;
export const MAX_OUTPUT_TOKENS = 500;
export const UPSTREAM_TIMEOUT_MS = 25000;
export const STREAM_TIMEOUT_MS = 60000;

const KEY_VARS = { groq: 'GROQ_API_KEY', openai: 'OPENAI_API_KEY', gemini: 'GEMINI_API_KEY' };
const BASE_VARS = { groq: 'GROQ_BASE_URL', openai: 'OPENAI_BASE_URL', gemini: 'GEMINI_BASE_URL' };
const MODEL_VARS = { groq: 'GROQ_DEFAULT_MODEL', openai: 'OPENAI_DEFAULT_MODEL', gemini: 'GEMINI_DEFAULT_MODEL' };
const DEFAULT_MODELS = { groq: 'llama-3.3-70b-versatile', openai: 'gpt-4o-mini', gemini: 'gemini-2.5-flash' };
const DEFAULT_BASES = {
  groq: 'https://api.groq.com/openai/v1',
  openai: 'https://api.openai.com/v1',
  gemini: 'https://generativelanguage.googleapis.com/v1beta'
};
const DEFAULT_GROQ_MODELS = 'llama-3.3-70b-versatile,llama-3.1-8b-instant';

/** Error codes that mean "this provider is unavailable right now", so the next one may be tried. */
export const RETRIABLE_CODES = new Set([
  'provider_not_configured',
  'upstream_timeout',
  'upstream_unreachable',
  'provider_error',
  'provider_rate_limited',
  'provider_auth_error',
  'empty_reply'
]);

export function splitList(value) {
  return (value || '').split(',').map((s) => s.trim()).filter(Boolean);
}

export function allowedModels(env) {
  return splitList(env.ALLOWED_MODELS || 'gpt-4o-mini');
}

export function providerFor(model, env) {
  if (model.startsWith('gemini')) return 'gemini';
  if (splitList(env.GROQ_MODELS || DEFAULT_GROQ_MODELS).includes(model)) return 'groq';
  return 'openai';
}

export function hasKey(provider, env) {
  return Boolean(env[KEY_VARS[provider]]);
}

function requireKey(env, provider) {
  const key = env[KEY_VARS[provider]];
  if (!key) {
    throw new HttpError(503, 'provider_not_configured', `${KEY_VARS[provider]} is not set on the server.`);
  }
  return key;
}

function defaultModel(provider, env) {
  return env[MODEL_VARS[provider]] || DEFAULT_MODELS[provider];
}

function baseUrl(provider, env) {
  return (env[BASE_VARS[provider]] || DEFAULT_BASES[provider]).replace(/\/+$/, '');
}

/** Providers that can answer right now for an "auto" request, in fallback order. */
export function autoCandidates(env, { needsTools = false } = {}) {
  const allowed = allowedModels(env);
  return PROVIDER_ORDER
    .filter((p) => hasKey(p, env))
    .filter((p) => !(needsTools && p === 'gemini')) // Gemini's tool format is not supported here
    .map((p) => ({ provider: p, model: defaultModel(p, env) }))
    .filter((c) => allowed.includes(c.model));
}

/**
 * Decides where a request goes. Returns { mode: 'single' | 'auto', candidates }.
 * Throws HttpError for unknown models, tools on Gemini, or no provider at all.
 */
export function resolveRoute(env, requested, { needsTools = false } = {}) {
  const allowed = allowedModels(env);
  const wanted = typeof requested === 'string' && requested.trim()
    ? requested.trim()
    : (env.DEFAULT_MODEL || allowed[0] || 'auto');

  if (wanted === 'auto') {
    const candidates = autoCandidates(env, { needsTools });
    if (candidates.length === 0) {
      throw new HttpError(503, 'provider_not_configured', 'No AI provider key is set on the server.');
    }
    return { mode: 'auto', candidates };
  }

  if (!allowed.includes(wanted)) {
    throw new HttpError(400, 'model_not_allowed', 'This model is not enabled on the server. See GET /api/models.');
  }
  const provider = providerFor(wanted, env);
  if (needsTools && provider === 'gemini') {
    throw new HttpError(400, 'tools_not_supported', 'Tool calling is not supported for this model. Use "auto" or a Groq/OpenAI model.');
  }
  return { mode: 'single', candidates: [{ provider, model: wanted }] };
}

export function systemPrompt(language) {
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

/** Converts validated messages into the OpenAI-compatible format (with the server system prompt first). */
function toOpenAIMessages(messages, language) {
  return [
    { role: 'system', content: systemPrompt(language) },
    ...messages.map((m) => {
      if (m.role === 'tool') return { role: 'tool', tool_call_id: m.tool_call_id, content: m.content };
      const out = { role: m.role, content: m.content };
      if (m.tool_calls && m.tool_calls.length) {
        out.content = m.content || null;
        out.tool_calls = m.tool_calls.map((tc) => ({
          id: tc.id,
          type: 'function',
          function: { name: tc.name, arguments: tc.arguments }
        }));
      }
      return out;
    })
  ];
}

function normalizeOutgoingToolCalls(list) {
  if (!Array.isArray(list)) return [];
  return list
    .map((tc) => ({
      id: String(tc?.id || ''),
      name: String(tc?.function?.name || ''),
      arguments: typeof tc?.function?.arguments === 'string' ? tc.function.arguments : '{}'
    }))
    .filter((tc) => tc.name);
}

function openAIPayload(model, messages, language, opts, stream) {
  const payload = {
    model,
    temperature: opts.temperature ?? DEFAULT_TEMPERATURE,
    max_tokens: Math.min(opts.maxTokens || MAX_OUTPUT_TOKENS, MAX_OUTPUT_TOKENS),
    messages: toOpenAIMessages(messages, language)
  };
  if (opts.tools && opts.tools.length) payload.tools = opts.tools;
  if (stream) payload.stream = true;
  return payload;
}

// ---- Non-streaming ----

async function completeOpenAICompatible(env, provider, model, messages, language, opts) {
  const key = requireKey(env, provider);
  const res = await upstreamFetch(`${baseUrl(provider, env)}/chat/completions`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${key}`, 'Content-Type': 'application/json' },
    body: JSON.stringify(openAIPayload(model, messages, language, opts, false))
  }, provider, UPSTREAM_TIMEOUT_MS);
  checkUpstreamStatus(res, provider);
  const data = await readUpstreamJson(res, provider);
  const message = data?.choices?.[0]?.message ?? {};
  return {
    reply: typeof message.content === 'string' ? message.content.trim() : '',
    toolCalls: normalizeOutgoingToolCalls(message.tool_calls)
  };
}

async function completeGemini(env, model, messages, language, opts) {
  const key = requireKey(env, 'gemini');
  // The key goes in a header, not the URL, so it cannot end up in logs or error output.
  const res = await upstreamFetch(`${baseUrl('gemini', env)}/models/${encodeURIComponent(model)}:generateContent`, {
    method: 'POST',
    headers: { 'x-goog-api-key': key, 'Content-Type': 'application/json' },
    body: JSON.stringify(geminiPayload(messages, language, opts))
  }, 'gemini', UPSTREAM_TIMEOUT_MS);
  checkUpstreamStatus(res, 'gemini');
  const data = await readUpstreamJson(res, 'gemini');
  return { reply: geminiText(data).trim(), toolCalls: [] };
}

function geminiPayload(messages, language, opts) {
  return {
    systemInstruction: { parts: [{ text: systemPrompt(language) }] },
    contents: messages.map((m) => ({
      role: m.role === 'assistant' ? 'model' : 'user',
      parts: [{ text: m.content }]
    })),
    generationConfig: {
      temperature: opts.temperature ?? DEFAULT_TEMPERATURE,
      maxOutputTokens: Math.min(opts.maxTokens || MAX_OUTPUT_TOKENS, MAX_OUTPUT_TOKENS)
    }
  };
}

function geminiText(data) {
  const parts = data?.candidates?.[0]?.content?.parts;
  return Array.isArray(parts) ? parts.map((p) => (p && p.text) || '').join('') : '';
}

async function completeOne(env, candidate, messages, language, opts) {
  if (candidate.provider === 'gemini') {
    return completeGemini(env, candidate.model, messages, language, opts);
  }
  return completeOpenAICompatible(env, candidate.provider, candidate.model, messages, language, opts);
}

/**
 * Runs a non-streaming completion through the route. Falls through to the next candidate only
 * for retriable errors, and never after the last candidate.
 */
export async function runCompletion(env, route, messages, language, opts = {}) {
  let lastError = null;
  for (let i = 0; i < route.candidates.length; i++) {
    const candidate = route.candidates[i];
    try {
      const { reply, toolCalls } = await completeOne(env, candidate, messages, language, opts);
      if (!reply && toolCalls.length === 0) {
        throw new HttpError(502, 'empty_reply', 'The AI returned an empty reply. Try rephrasing.');
      }
      return { model: candidate.model, provider: candidate.provider, reply, toolCalls, fallbackUsed: i > 0 };
    } catch (err) {
      const last = i === route.candidates.length - 1;
      if (!(err instanceof HttpError) || !RETRIABLE_CODES.has(err.code) || last) throw err;
      lastError = err;
      console.warn(JSON.stringify({ event: 'fallback', from: candidate.provider, code: err.code }));
    }
  }
  throw lastError || new HttpError(503, 'provider_not_configured', 'No AI provider is available.');
}

// ---- Streaming ----

async function openStream(env, candidate, messages, language) {
  const { provider, model } = candidate;
  if (provider === 'gemini') {
    const key = requireKey(env, 'gemini');
    const res = await upstreamFetch(
      `${baseUrl('gemini', env)}/models/${encodeURIComponent(model)}:streamGenerateContent?alt=sse`,
      {
        method: 'POST',
        headers: { 'x-goog-api-key': key, 'Content-Type': 'application/json' },
        body: JSON.stringify(geminiPayload(messages, language, {}))
      },
      'gemini',
      STREAM_TIMEOUT_MS
    );
    checkUpstreamStatus(res, 'gemini');
    if (!res.body) throw new HttpError(502, 'provider_error', 'The AI provider returned no stream.');
    return res.body;
  }
  const key = requireKey(env, provider);
  const res = await upstreamFetch(`${baseUrl(provider, env)}/chat/completions`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${key}`, 'Content-Type': 'application/json' },
    body: JSON.stringify(openAIPayload(model, messages, language, {}, true))
  }, provider, STREAM_TIMEOUT_MS);
  checkUpstreamStatus(res, provider);
  if (!res.body) throw new HttpError(502, 'provider_error', 'The AI provider returned no stream.');
  return res.body;
}

/** Yields the "data:" payload of each Server-Sent Event line. */
async function* sseData(body) {
  const reader = body.getReader();
  const decoder = new TextDecoder();
  let buffer = '';
  while (true) {
    const { value, done } = await reader.read();
    if (done) break;
    buffer += decoder.decode(value, { stream: true });
    let newline;
    while ((newline = buffer.indexOf('\n')) >= 0) {
      const line = buffer.slice(0, newline).replace(/\r$/, '');
      buffer = buffer.slice(newline + 1);
      if (line.startsWith('data:')) yield line.slice(5).trim();
    }
  }
  buffer += decoder.decode();
  if (buffer.startsWith('data:')) yield buffer.slice(5).trim();
}

/** Yields text pieces from one provider stream. Network failures mid-stream become HttpErrors. */
async function* streamText(body, provider) {
  try {
    for await (const data of sseData(body)) {
      if (data === '[DONE]') return;
      let obj;
      try {
        obj = JSON.parse(data);
      } catch {
        continue; // skip a malformed chunk, keep the stream going
      }
      const text = provider === 'gemini'
        ? geminiText(obj)
        : obj?.choices?.[0]?.delta?.content;
      if (typeof text === 'string' && text.length > 0) yield text;
    }
  } catch (err) {
    if (err instanceof HttpError) throw err;
    const timedOut = err && (err.name === 'TimeoutError' || err.name === 'AbortError');
    throw timedOut
      ? new HttpError(504, 'upstream_timeout', 'The AI provider did not respond in time. Try again.')
      : new HttpError(502, 'upstream_unreachable', 'The AI provider connection was interrupted.');
  }
}

/**
 * Streams a completion. Yields { type: 'delta', text } items, then one { type: 'done', model,
 * provider, fallbackUsed }. Fallback to the next candidate is allowed only while nothing has
 * been yielded yet.
 */
export async function* streamCompletion(env, route, messages, language) {
  for (let i = 0; i < route.candidates.length; i++) {
    const candidate = route.candidates[i];
    const last = i === route.candidates.length - 1;
    let body;
    try {
      body = await openStream(env, candidate, messages, language);
    } catch (err) {
      if (!last && err instanceof HttpError && RETRIABLE_CODES.has(err.code)) {
        console.warn(JSON.stringify({ event: 'fallback', from: candidate.provider, code: err.code }));
        continue;
      }
      throw err;
    }

    let produced = false;
    try {
      for await (const text of streamText(body, candidate.provider)) {
        produced = true;
        yield { type: 'delta', text };
      }
    } catch (err) {
      const retriable = err instanceof HttpError && RETRIABLE_CODES.has(err.code);
      if (produced || last || !retriable) throw err;
      console.warn(JSON.stringify({ event: 'fallback', from: candidate.provider, code: err.code }));
      continue;
    }

    if (!produced) {
      if (!last) {
        console.warn(JSON.stringify({ event: 'fallback', from: candidate.provider, code: 'empty_reply' }));
        continue;
      }
      throw new HttpError(502, 'empty_reply', 'The AI returned an empty reply. Try rephrasing.');
    }
    yield { type: 'done', model: candidate.model, provider: candidate.provider, fallbackUsed: i > 0 };
    return;
  }
  throw new HttpError(503, 'provider_not_configured', 'No AI provider is available.');
}
