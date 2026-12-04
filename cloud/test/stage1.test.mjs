// Stage 1 tests: Groq, auto fallback, tool calling, streaming, Fish Audio proxy, models.
// Run with: node --test cloud/test/stage1.test.mjs
// Every upstream call goes through a mocked global fetch. No real provider or network calls.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import worker from '../src/worker.js';

const KEYS = {
  token: 'test-access-token-0123456789abcdef',
  groq: 'gsk-test-GROQ-KEY-value',
  openai: 'sk-test-OPENAI-KEY-value',
  gemini: 'gem-test-GEMINI-KEY-value',
  fish: 'fish-test-FISH-KEY-value'
};

const ENV = {
  JARVIS_ACCESS_TOKEN: KEYS.token,
  GROQ_API_KEY: KEYS.groq,
  OPENAI_API_KEY: KEYS.openai,
  GEMINI_API_KEY: KEYS.gemini,
  FISH_AUDIO_API_KEY: KEYS.fish,
  FISH_AUDIO_VOICE_IDS: 'voice-deep-male,voice-hindi-2',
  FISH_AUDIO_DEFAULT_VOICE_ID: 'voice-deep-male',
  ALLOWED_MODELS: 'llama-3.3-70b-versatile,gpt-4o-mini,gemini-2.5-flash',
  DEFAULT_MODEL: 'auto',
  RATE_LIMIT_PER_MINUTE: '1000'
};

let upstreamCalls = [];
// Handler receives (url, init) and returns a Response, or throws to simulate a network failure.
let upstreamHandler = () => new Response('{}', { status: 200 });
globalThis.fetch = async (url, init) => {
  upstreamCalls.push({ url: String(url), init });
  return upstreamHandler(String(url), init);
};

const jsonResponse = (data, status = 200) =>
  new Response(JSON.stringify(data), { status, headers: { 'content-type': 'application/json' } });

/** A Server-Sent Events response built from data payloads. Each payload becomes one "data:" line. */
const sseResponse = (payloads, status = 200) => {
  const encoder = new TextEncoder();
  const body = new ReadableStream({
    start(controller) {
      for (const p of payloads) controller.enqueue(encoder.encode(`data: ${p}\n\n`));
      controller.close();
    }
  });
  return new Response(body, { status, headers: { 'content-type': 'text/event-stream' } });
};

const openaiChunk = (content) => JSON.stringify({ choices: [{ index: 0, delta: { content } }] });
const geminiChunk = (text) => JSON.stringify({ candidates: [{ content: { parts: [{ text }] } }] });

const timeout = () => { throw new DOMException('timed out', 'TimeoutError'); };

let ipCounter = 0;
function request(path, { method = 'POST', token = KEYS.token, body, rawBody } = {}) {
  const headers = { 'cf-connecting-ip': `198.51.100.${++ipCounter}` };
  if (token !== null) headers.Authorization = `Bearer ${token}`;
  let payload;
  if (rawBody !== undefined) {
    payload = rawBody;
    headers['content-type'] = 'application/json';
  } else if (body !== undefined) {
    payload = JSON.stringify(body);
    headers['content-type'] = 'application/json';
  }
  return new Request(`https://worker.example${path}`, { method, headers, body: method === 'GET' ? undefined : payload });
}

async function call(req, env = ENV) {
  upstreamCalls = [];
  const res = await worker.fetch(req, env);
  const buffer = await res.arrayBuffer();
  const text = new TextDecoder().decode(buffer);
  let data;
  try { data = JSON.parse(text); } catch { data = text; }
  return { status: res.status, data, text, headers: res.headers, bytes: new Uint8Array(buffer) };
}

/** Parses an SSE text body into [{event, data}] items. */
function parseSse(text) {
  return text.split('\n\n').filter(Boolean).map((block) => {
    const lines = block.split('\n');
    const event = (lines.find((l) => l.startsWith('event: ')) || '').slice(7);
    const data = JSON.parse((lines.find((l) => l.startsWith('data: ')) || '').slice(6));
    return { event, data };
  });
}

const chatBody = (extra = {}) => ({ messages: [{ role: 'user', content: 'नमस्ते' }], ...extra });

function assertNoSecrets(text) {
  for (const secret of Object.values(KEYS)) {
    assert.ok(!text.includes(secret), 'a provider or TTS key leaked into a response');
  }
}

// ---------------- Groq ----------------

test('explicit Groq model calls Groq with the Groq key and reports provider groq', async () => {
  upstreamHandler = () => jsonResponse({ choices: [{ message: { content: ' नमस्ते, मैं Jarvis हूँ।' } }] });
  const r = await call(request('/api/chat', { body: chatBody({ model: 'llama-3.3-70b-versatile' }) }));
  assert.equal(r.status, 200);
  assert.deepEqual(r.data, { model: 'llama-3.3-70b-versatile', provider: 'groq', reply: 'नमस्ते, मैं Jarvis हूँ।' });
  assert.equal(upstreamCalls.length, 1);
  assert.equal(upstreamCalls[0].url, 'https://api.groq.com/openai/v1/chat/completions');
  assert.equal(upstreamCalls[0].init.headers.Authorization, `Bearer ${KEYS.groq}`);
  assertNoSecrets(r.text);
});

test('a missing Groq key gives 503 provider_not_configured and no upstream call', async () => {
  const env = { ...ENV, GROQ_API_KEY: undefined };
  const r = await call(request('/api/chat', { body: chatBody({ model: 'llama-3.3-70b-versatile' }) }), env);
  assert.equal(r.status, 503);
  assert.equal(r.data.error.code, 'provider_not_configured');
  assert.equal(upstreamCalls.length, 0);
});

// ---------------- Auto routing and fallback ----------------

test('auto uses Groq first and reports fallbackUsed=false when Groq answers', async () => {
  upstreamHandler = () => jsonResponse({ choices: [{ message: { content: 'ठीक हूँ।' } }] });
  const r = await call(request('/api/chat', { body: chatBody({ model: 'auto' }) }));
  assert.equal(r.status, 200);
  assert.equal(r.data.provider, 'groq');
  assert.equal(r.data.fallbackUsed, false);
  assert.equal(upstreamCalls.length, 1);
});

test('auto falls back from Groq to OpenAI when Groq returns a 500', async () => {
  upstreamHandler = (url) => {
    if (url.includes('groq.com')) return new Response('groq internals', { status: 500 });
    return jsonResponse({ choices: [{ message: { content: 'OpenAI ने जवाब दिया।' } }] });
  };
  const r = await call(request('/api/chat', { body: chatBody({ model: 'auto' }) }));
  assert.equal(r.status, 200);
  assert.equal(r.data.provider, 'openai');
  assert.equal(r.data.model, 'gpt-4o-mini');
  assert.equal(r.data.fallbackUsed, true);
  assert.deepEqual(upstreamCalls.map((c) => new URL(c.url).host), ['api.groq.com', 'api.openai.com']);
  assert.ok(!r.text.includes('groq internals'), 'provider error body is never forwarded');
  assertNoSecrets(r.text);
});

test('auto falls back past a Groq timeout to OpenAI', async () => {
  upstreamHandler = (url) => {
    if (url.includes('groq.com')) return timeout();
    return jsonResponse({ choices: [{ message: { content: 'ok' } }] });
  };
  const r = await call(request('/api/chat', { body: chatBody() }));
  assert.equal(r.status, 200);
  assert.equal(r.data.provider, 'openai');
  assert.equal(r.data.fallbackUsed, true);
});

test('auto tries Groq, OpenAI, then Gemini and returns the last error when all fail', async () => {
  upstreamHandler = () => new Response('down', { status: 500 });
  const r = await call(request('/api/chat', { body: chatBody() }));
  assert.equal(r.status, 502);
  assert.equal(r.data.error.code, 'provider_error');
  assert.deepEqual(upstreamCalls.map((c) => new URL(c.url).host), [
    'api.groq.com',
    'api.openai.com',
    'generativelanguage.googleapis.com'
  ]);
  assertNoSecrets(r.text);
});

test('auto skips a provider without a key and goes straight to the next one', async () => {
  const env = { ...ENV, GROQ_API_KEY: undefined };
  upstreamHandler = () => jsonResponse({ choices: [{ message: { content: 'ok' } }] });
  const r = await call(request('/api/chat', { body: chatBody() }), env);
  assert.equal(r.status, 200);
  assert.equal(r.data.provider, 'openai');
  assert.equal(upstreamCalls.length, 1);
});

test('an explicit model never falls back, even when it fails', async () => {
  upstreamHandler = () => new Response('down', { status: 500 });
  const r = await call(request('/api/chat', { body: chatBody({ model: 'gpt-4o-mini' }) }));
  assert.equal(r.status, 502);
  assert.equal(upstreamCalls.length, 1, 'only the requested provider is called');
});

test('a bad request is not retried on another provider', async () => {
  const r = await call(request('/api/chat', { body: { messages: [{ role: 'system', content: 'x' }] } }));
  assert.equal(r.status, 400);
  assert.equal(upstreamCalls.length, 0);
});

test('auto with no configured provider keys gives 503 provider_not_configured', async () => {
  const env = { ...ENV, GROQ_API_KEY: undefined, OPENAI_API_KEY: undefined, GEMINI_API_KEY: undefined };
  const r = await call(request('/api/chat', { body: chatBody() }), env);
  assert.equal(r.status, 503);
  assert.equal(r.data.error.code, 'provider_not_configured');
});

test('auto falls back when the first provider returns an empty reply', async () => {
  upstreamHandler = (url) => {
    if (url.includes('groq.com')) return jsonResponse({ choices: [{ message: { content: '   ' } }] });
    return jsonResponse({ choices: [{ message: { content: 'दूसरा जवाब' } }] });
  };
  const r = await call(request('/api/chat', { body: chatBody() }));
  assert.equal(r.status, 200);
  assert.equal(r.data.provider, 'openai');
});

// ---------------- Tool calling ----------------

const weatherTool = {
  type: 'function',
  function: {
    name: 'open_app',
    description: 'Open an allowed app on the phone',
    parameters: { type: 'object', properties: { app: { type: 'string' } }, required: ['app'] }
  }
};

test('tools are forwarded to Groq and tool_calls come back in the reply', async () => {
  upstreamHandler = () => jsonResponse({
    choices: [{
      message: {
        role: 'assistant',
        content: null,
        tool_calls: [{ id: 'call_1', type: 'function', function: { name: 'open_app', arguments: '{"app":"youtube"}' } }]
      }
    }]
  });
  const r = await call(request('/api/chat', { body: chatBody({ model: 'auto', tools: [weatherTool] }) }));
  assert.equal(r.status, 200);
  assert.equal(r.data.provider, 'groq', 'Groq supports tools, so it is first');
  assert.deepEqual(r.data.tool_calls, [{ id: 'call_1', name: 'open_app', arguments: '{"app":"youtube"}' }]);
  const sent = JSON.parse(upstreamCalls[0].init.body);
  assert.equal(sent.tools[0].function.name, 'open_app');
  assert.equal(sent.stream, undefined, 'tool requests are not streamed');
});

test('auto with tools never uses Gemini, even when Groq and OpenAI fail', async () => {
  upstreamHandler = () => new Response('down', { status: 500 });
  const r = await call(request('/api/chat', { body: chatBody({ model: 'auto', tools: [weatherTool] }) }));
  assert.equal(r.status, 502);
  assert.ok(!upstreamCalls.some((c) => c.url.includes('generativelanguage')), 'Gemini is never called for tool requests');
});

test('an explicit Gemini model with tools is rejected with tools_not_supported', async () => {
  const r = await call(request('/api/chat', { body: chatBody({ model: 'gemini-2.5-flash', tools: [weatherTool] }) }));
  assert.equal(r.status, 400);
  assert.equal(r.data.error.code, 'tools_not_supported');
  assert.equal(upstreamCalls.length, 0);
});

test('invalid tool definitions are rejected before any provider call', async () => {
  const bad = [
    { type: 'code_interpreter' },
    { type: 'function', function: { name: 'bad name!', parameters: { type: 'object' } } },
    { type: 'function', function: { name: 'ok', parameters: 'not-an-object' } },
    { type: 'function', function: { name: 'ok', parameters: { type: 'object' }, description: 'x'.repeat(501) } }
  ];
  for (const tools of bad) {
    const r = await call(request('/api/chat', { body: chatBody({ tools: [tools] }) }));
    assert.equal(r.status, 400, JSON.stringify(tools));
    assert.equal(r.data.error.code, 'invalid_tools');
  }
  assert.equal(upstreamCalls.length, 0);
});

test('a full tool round trip (assistant tool_calls + tool result) is sent in OpenAI format', async () => {
  upstreamHandler = () => jsonResponse({ choices: [{ message: { content: 'YouTube खोल दिया।' } }] });
  const r = await call(request('/api/chat', {
    body: {
      model: 'auto',
      messages: [
        { role: 'user', content: 'YouTube खोलो' },
        { role: 'assistant', tool_calls: [{ id: 'call_1', name: 'open_app', arguments: '{"app":"youtube"}' }] },
        { role: 'tool', tool_call_id: 'call_1', content: '{"ok":true}' }
      ],
      tools: [weatherTool]
    }
  }));
  assert.equal(r.status, 200);
  assert.equal(r.data.reply, 'YouTube खोल दिया।');
  const sent = JSON.parse(upstreamCalls[0].init.body).messages;
  const assistant = sent[2];
  assert.equal(assistant.role, 'assistant');
  assert.equal(assistant.content, null);
  assert.deepEqual(assistant.tool_calls[0], {
    id: 'call_1',
    type: 'function',
    function: { name: 'open_app', arguments: '{"app":"youtube"}' }
  });
  assert.deepEqual(sent[3], { role: 'tool', tool_call_id: 'call_1', content: '{"ok":true}' });
});

test('a tool message without tool_call_id is rejected', async () => {
  const r = await call(request('/api/chat', { body: { messages: [{ role: 'user', content: 'x' }, { role: 'tool', content: 'y' }] } }));
  assert.equal(r.status, 400);
  assert.equal(r.data.error.code, 'invalid_messages');
});

// ---------------- Streaming ----------------

test('/api/chat/stream streams Groq deltas and ends with a done event', async () => {
  upstreamHandler = () => sseResponse([openaiChunk('नम'), openaiChunk('स्ते!'), '[DONE]']);
  const r = await call(request('/api/chat/stream', { body: chatBody({ model: 'auto' }) }));
  assert.equal(r.status, 200);
  assert.match(r.headers.get('content-type'), /text\/event-stream/);
  const events = parseSse(r.text);
  assert.deepEqual(events.filter((e) => e.event === 'delta').map((e) => e.data.text), ['नम', 'स्ते!']);
  assert.deepEqual(events.at(-1), {
    event: 'done',
    data: { model: 'llama-3.3-70b-versatile', provider: 'groq', fallbackUsed: false }
  });
  assert.equal(JSON.parse(upstreamCalls[0].init.body).stream, true);
  assertNoSecrets(r.text);
});

test('a stream falls back to OpenAI when Groq fails before any text is sent', async () => {
  upstreamHandler = (url) => {
    if (url.includes('groq.com')) return new Response('down', { status: 503 });
    return sseResponse([openaiChunk('hi'), '[DONE]']);
  };
  const r = await call(request('/api/chat/stream', { body: chatBody() }));
  assert.equal(r.status, 200);
  const events = parseSse(r.text);
  assert.equal(events.find((e) => e.event === 'done').data.provider, 'openai');
  assert.equal(events.find((e) => e.event === 'done').data.fallbackUsed, true);
});

test('a stream whose provider returns no text falls back to the next provider', async () => {
  upstreamHandler = (url) => {
    if (url.includes('groq.com')) return sseResponse(['[DONE]']);
    return sseResponse([openaiChunk('अब ठीक है'), '[DONE]']);
  };
  const r = await call(request('/api/chat/stream', { body: chatBody() }));
  const events = parseSse(r.text);
  assert.equal(events.find((e) => e.event === 'done').data.provider, 'openai');
  assert.equal(events.filter((e) => e.event === 'delta')[0].data.text, 'अब ठीक है');
});

test('Gemini streaming is parsed and reported as a normal delta stream', async () => {
  upstreamHandler = () => sseResponse([geminiChunk('Hello '), geminiChunk('there')]);
  const r = await call(request('/api/chat/stream', { body: { model: 'gemini-2.5-flash', messages: [{ role: 'user', content: 'hi' }] } }));
  assert.equal(r.status, 200);
  const events = parseSse(r.text);
  assert.deepEqual(events.filter((e) => e.event === 'delta').map((e) => e.data.text), ['Hello ', 'there']);
  assert.equal(events.at(-1).data.provider, 'gemini');
  assert.ok(upstreamCalls[0].url.includes(':streamGenerateContent?alt=sse'));
  assert.equal(upstreamCalls[0].init.headers['x-goog-api-key'], KEYS.gemini);
  assert.ok(!upstreamCalls[0].url.includes(KEYS.gemini), 'Gemini key is never in the URL');
});

test('when every provider fails before any text, the stream returns a normal JSON error', async () => {
  upstreamHandler = () => new Response('down', { status: 500 });
  const r = await call(request('/api/chat/stream', { body: chatBody() }));
  assert.equal(r.status, 502);
  assert.equal(r.data.error.code, 'provider_error');
  assert.match(r.headers.get('content-type'), /application\/json/);
});

test('a connection that breaks after text was sent ends with an error event and does not fall back', async () => {
  upstreamHandler = (url) => {
    if (url.includes('groq.com')) {
      const encoder = new TextEncoder();
      // Send one chunk, then fail on the next read (controller.error() in start() would drop the chunk).
      let sent = false;
      const body = new ReadableStream({
        pull(controller) {
          if (!sent) {
            sent = true;
            controller.enqueue(encoder.encode(`data: ${openaiChunk('आधा ')}\n\n`));
          } else {
            controller.error(new TypeError('connection reset'));
          }
        }
      });
      return new Response(body, { status: 200 });
    }
    return sseResponse([openaiChunk('should not appear'), '[DONE]']);
  };
  const r = await call(request('/api/chat/stream', { body: chatBody() }));
  assert.equal(r.status, 200);
  const events = parseSse(r.text);
  assert.equal(events[0].data.text, 'आधा ');
  assert.equal(events.at(-1).event, 'error');
  assert.equal(events.at(-1).data.error.code, 'upstream_unreachable');
  assert.ok(!r.text.includes('should not appear'), 'no fallback once text was sent');
  assert.equal(upstreamCalls.filter((c) => new URL(c.url).host === 'api.openai.com').length, 0);
});

test('tool calling is refused on the stream endpoint', async () => {
  const r = await call(request('/api/chat/stream', { body: chatBody({ tools: [weatherTool] }) }));
  assert.equal(r.status, 400);
  assert.equal(r.data.error.code, 'tools_not_supported_in_stream');
  assert.equal(upstreamCalls.length, 0);
});

// ---------------- Fish Audio TTS proxy ----------------

test('/api/tts returns MP3 audio from Fish Audio with the server key and the allowed voice', async () => {
  const audio = new Uint8Array([0xff, 0xfb, 0x90, 0x00, 1, 2, 3]);
  upstreamHandler = () => new Response(audio, { status: 200, headers: { 'content-type': 'audio/mpeg', 'x-upstream': 'leak-me' } });
  const r = await call(request('/api/tts', { body: { text: 'नमस्ते, मैं Jarvis हूँ।' } }));
  assert.equal(r.status, 200);
  assert.equal(r.headers.get('content-type'), 'audio/mpeg');
  assert.equal(r.headers.get('x-upstream'), null, 'upstream headers are not copied');
  assert.deepEqual([...r.bytes], [...audio]);
  const sent = upstreamCalls[0];
  assert.equal(sent.url, 'https://api.fish.audio/v1/tts');
  assert.equal(sent.init.headers.Authorization, `Bearer ${KEYS.fish}`);
  const body = JSON.parse(sent.init.body);
  assert.equal(body.text, 'नमस्ते, मैं Jarvis हूँ।');
  assert.equal(body.reference_id, 'voice-deep-male');
  assert.equal(body.format, 'mp3');
  assertNoSecrets(r.text);
});

test('/api/tts accepts an allowed voice and rejects any other voice ID', async () => {
  upstreamHandler = () => new Response(new Uint8Array([1]), { status: 200 });
  const ok = await call(request('/api/tts', { body: { text: 'hi', voice_id: 'voice-hindi-2' } }));
  assert.equal(ok.status, 200);
  assert.equal(JSON.parse(upstreamCalls[0].init.body).reference_id, 'voice-hindi-2');

  const bad = await call(request('/api/tts', { body: { text: 'hi', voice_id: 'someone-elses-voice' } }));
  assert.equal(bad.status, 400);
  assert.equal(bad.data.error.code, 'voice_not_allowed');
  assert.equal(upstreamCalls.length, 0);
});

test('/api/tts without a configured key or voice list gives 503 and makes no call', async () => {
  const noKey = { ...ENV, FISH_AUDIO_API_KEY: undefined };
  const a = await call(request('/api/tts', { body: { text: 'hi' } }), noKey);
  assert.equal(a.status, 503);
  assert.equal(a.data.error.code, 'tts_not_configured');

  const noVoices = { ...ENV, FISH_AUDIO_VOICE_IDS: '' };
  const b = await call(request('/api/tts', { body: { text: 'hi' } }), noVoices);
  assert.equal(b.status, 503);
  assert.equal(b.data.error.code, 'tts_not_configured');
  assert.equal(upstreamCalls.length, 0);
});

test('/api/tts validates the text and format before calling the provider', async () => {
  assert.equal((await call(request('/api/tts', { body: { text: '   ' } }))).data.error.code, 'invalid_text');
  assert.equal((await call(request('/api/tts', { body: {} }))).data.error.code, 'invalid_text');
  const long = await call(request('/api/tts', { body: { text: 'a'.repeat(1001) } }));
  assert.equal(long.status, 400);
  assert.equal(long.data.error.code, 'text_too_long');
  const wav = await call(request('/api/tts', { body: { text: 'hi', format: 'wav' } }));
  assert.equal(wav.data.error.code, 'unsupported_format');
  assert.equal(upstreamCalls.length, 0);
});

test('/api/tts maps a Fish Audio 429 and a 500 to safe errors without leaking the body', async () => {
  upstreamHandler = () => new Response('quota exceeded for account 123', { status: 429 });
  const limited = await call(request('/api/tts', { body: { text: 'hi' } }));
  assert.equal(limited.status, 429);
  assert.equal(limited.data.error.code, 'tts_rate_limited');
  assert.ok(!limited.text.includes('account 123'));

  upstreamHandler = () => new Response('internal SECRET-ECHO', { status: 500 });
  const broken = await call(request('/api/tts', { body: { text: 'hi' } }));
  assert.equal(broken.status, 502);
  assert.ok(!broken.text.includes('SECRET-ECHO'));
  assertNoSecrets(broken.text);
});

test('/api/tts requires the access token', async () => {
  const r = await call(request('/api/tts', { token: null, body: { text: 'hi' } }));
  assert.equal(r.status, 401);
  assert.equal(upstreamCalls.length, 0);
});

// ---------------- Models endpoint and compatibility ----------------

test('GET /api/models reports auto routing, provider status and TTS status without keys', async () => {
  const r = await call(request('/api/models', { method: 'GET' }));
  assert.equal(r.status, 200);
  assert.equal(r.data.default, 'auto');
  assert.deepEqual(r.data.models.map((m) => m.id), ['llama-3.3-70b-versatile', 'gpt-4o-mini', 'gemini-2.5-flash']);
  assert.equal(r.data.models[0].provider, 'groq');
  assert.deepEqual(r.data.auto, { id: 'auto', available: true, order: ['groq', 'openai', 'gemini'] });
  assert.deepEqual(r.data.providers, { groq: true, openai: true, gemini: true });
  assert.deepEqual(r.data.tts, { configured: true, voices: ['voice-deep-male', 'voice-hindi-2'] });
  assertNoSecrets(r.text);
});

test('the admin page and health stay public and free of secrets after the refactor', async () => {
  const health = await call(request('/health', { method: 'GET', token: null }));
  assert.equal(health.status, 200);
  assertNoSecrets(health.text);
  const admin = await call(request('/admin', { method: 'GET', token: null }));
  assert.equal(admin.status, 200);
  assertNoSecrets(admin.text);
});

test('/v1/chat/completions can use auto routing and still returns the OpenAI shape', async () => {
  upstreamHandler = (url) => (url.includes('groq.com')
    ? new Response('down', { status: 500 })
    : jsonResponse({ choices: [{ message: { content: 'ठीक हूँ।' } }] }));
  const r = await call(request('/v1/chat/completions', { body: { model: 'auto', messages: [{ role: 'user', content: 'कैसे हो?' }] } }));
  assert.equal(r.status, 200);
  assert.equal(r.data.object, 'chat.completion');
  assert.equal(r.data.model, 'gpt-4o-mini');
  assert.equal(r.data.choices[0].message.content, 'ठीक हूँ।');
});

// ---------------- Invalid key, rate limits, language ----------------

test('an invalid Groq key (401) is reported as provider_auth_error and falls back to OpenAI', async () => {
  upstreamHandler = (url) => (url.includes('groq.com')
    ? new Response('invalid api key', { status: 401 })
    : jsonResponse({ choices: [{ message: { content: 'fallback ok' } }] }));
  const r = await call(request('/api/chat', { body: chatBody() }));
  assert.equal(r.status, 200);
  assert.equal(r.data.provider, 'openai');
  assert.equal(r.data.fallbackUsed, true);
  assert.ok(!r.text.includes('invalid api key'), 'provider error text is never forwarded');
  assertNoSecrets(r.text);
});

test('an explicit Groq model with an invalid key returns provider_auth_error without fallback', async () => {
  upstreamHandler = () => new Response('invalid api key', { status: 403 });
  const r = await call(request('/api/chat', { body: chatBody({ model: 'llama-3.3-70b-versatile' }) }));
  assert.equal(r.status, 502);
  assert.equal(r.data.error.code, 'provider_auth_error');
  assert.equal(upstreamCalls.length, 1);
  assertNoSecrets(r.text);
});

test('a Groq rate limit (429) falls back, and an explicit Groq rate limit returns 429', async () => {
  upstreamHandler = (url) => (url.includes('groq.com')
    ? new Response('rate limit', { status: 429 })
    : jsonResponse({ choices: [{ message: { content: 'ok' } }] }));
  const auto = await call(request('/api/chat', { body: chatBody() }));
  assert.equal(auto.status, 200);
  assert.equal(auto.data.provider, 'openai');

  upstreamHandler = () => new Response('rate limit', { status: 429 });
  const explicit = await call(request('/api/chat', { body: chatBody({ model: 'llama-3.3-70b-versatile' }) }));
  assert.equal(explicit.status, 429);
  assert.equal(explicit.data.error.code, 'provider_rate_limited');
});

test('the system prompt follows the requested language (Hindi and English)', async () => {
  upstreamHandler = () => jsonResponse({ choices: [{ message: { content: 'ok' } }] });
  await call(request('/api/chat', { body: chatBody({ model: 'llama-3.3-70b-versatile', language: 'hi' }) }));
  const hiPrompt = JSON.parse(upstreamCalls[0].init.body).messages[0].content;
  assert.match(hiPrompt, /Hindi/);

  await call(request('/api/chat', { body: chatBody({ model: 'llama-3.3-70b-versatile', language: 'en' }) }));
  const enPrompt = JSON.parse(upstreamCalls[0].init.body).messages[0].content;
  assert.match(enPrompt, /Reply in English/);
});

test('Hindi input is passed through unchanged to Groq and Hinglish is accepted', async () => {
  upstreamHandler = () => jsonResponse({ choices: [{ message: { content: 'Bilkul, aaj ka weather accha hai.' } }] });
  const r = await call(request('/api/chat', {
    body: { model: 'llama-3.3-70b-versatile', messages: [
      { role: 'user', content: 'आज मौसम कैसा है?' },
      { role: 'assistant', content: 'बताइए, कहाँ का मौसम चाहिए?' },
      { role: 'user', content: 'Delhi ka weather batao' }
    ] }
  }));
  assert.equal(r.status, 200);
  const sent = JSON.parse(upstreamCalls[0].init.body).messages;
  assert.equal(sent[1].content, 'आज मौसम कैसा है?');
  assert.equal(sent.at(-1).content, 'Delhi ka weather batao');
  assert.equal(sent.length, 4, 'system prompt plus 3 turns (multi-turn context)');
});
