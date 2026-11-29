#!/usr/bin/env node
/**
 * Hindi Jarvis AI backend.
 *
 * A small, dependency-free HTTP server that exposes an OpenAI-compatible chat endpoint:
 *   POST /v1/chat/completions   (body: { model, messages: [{role, content}] })
 *   GET  /health
 *
 * It forwards requests to an upstream OpenAI-compatible provider using a key that lives
 * ONLY in this server's environment (UPSTREAM_API_KEY / OPENAI_API_KEY). The Android app
 * never receives or stores that key.
 *
 * Requires Node.js 18+ (uses global fetch and AbortSignal.timeout).
 */
'use strict';

const http = require('http');
const crypto = require('crypto');

const PORT = Number(process.env.PORT) || 8080;
const UPSTREAM_BASE_URL = (process.env.UPSTREAM_BASE_URL || 'https://api.openai.com/v1').replace(/\/+$/, '');
const UPSTREAM_API_KEY = process.env.UPSTREAM_API_KEY || process.env.OPENAI_API_KEY || '';
const CLIENT_TOKEN = process.env.JARVIS_CLIENT_TOKEN || ''; // optional shared secret for the app
const DEFAULT_MODEL = process.env.DEFAULT_MODEL || 'gpt-4o-mini';
const ALLOWED_MODELS = (process.env.ALLOWED_MODELS || DEFAULT_MODEL)
  .split(',')
  .map((m) => m.trim())
  .filter(Boolean);

const MAX_BODY_BYTES = 32 * 1024;
const MAX_MESSAGES = 20;
const MAX_CHARS_PER_MESSAGE = 2000;
const MAX_OUTPUT_TOKENS = 500;
const UPSTREAM_TIMEOUT_MS = 30_000;
const RATE_LIMIT_PER_MINUTE = Number(process.env.RATE_LIMIT_PER_MINUTE) || 30;

const SYSTEM_PROMPT = [
  'You are Jarvis, a helpful, concise personal assistant.',
  'Reply in natural Hindi (Devanagari, or Hinglish if the user writes in Roman script).',
  'If the user writes in English, reply in English.',
  'Keep answers short and clear, suitable for being read aloud.',
  'If you are unsure about a fact, say so instead of guessing.',
  'Never ask for or reveal passwords, API keys, or other secrets.'
].join(' ');

// ---- Simple in-memory rate limiter (per client IP). Fine for one small instance. ----
const rateBuckets = new Map();

function isRateLimited(ip) {
  const now = Date.now();
  const bucket = rateBuckets.get(ip);
  if (!bucket || now > bucket.resetAt) {
    rateBuckets.set(ip, { count: 1, resetAt: now + 60_000 });
    return false;
  }
  bucket.count += 1;
  return bucket.count > RATE_LIMIT_PER_MINUTE;
}

function clientIp(req) {
  const forwarded = req.headers['x-forwarded-for'];
  if (typeof forwarded === 'string' && forwarded.length > 0) {
    return forwarded.split(',')[0].trim();
  }
  return req.socket.remoteAddress || 'unknown';
}

function sendJson(res, status, payload) {
  const body = JSON.stringify(payload);
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': Buffer.byteLength(body),
    'Cache-Control': 'no-store'
  });
  res.end(body);
}

function sendError(res, status, message) {
  sendJson(res, status, { error: { message } });
}

function readBody(req) {
  return new Promise((resolve, reject) => {
    let size = 0;
    const chunks = [];
    req.on('data', (chunk) => {
      size += chunk.length;
      if (size > MAX_BODY_BYTES) {
        reject(Object.assign(new Error('Payload too large'), { status: 413 }));
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });
    req.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')));
    req.on('error', reject);
  });
}

function tokenMatches(header) {
  if (!CLIENT_TOKEN) return true;
  const expected = Buffer.from(`Bearer ${CLIENT_TOKEN}`);
  const given = Buffer.from(typeof header === 'string' ? header : '');
  return given.length === expected.length && crypto.timingSafeEqual(given, expected);
}

function sanitizeMessages(input) {
  if (!Array.isArray(input) || input.length === 0) return null;
  const cleaned = [];
  for (const msg of input.slice(-MAX_MESSAGES)) {
    if (!msg || (msg.role !== 'user' && msg.role !== 'assistant') || typeof msg.content !== 'string') {
      return null;
    }
    cleaned.push({ role: msg.role, content: msg.content.slice(0, MAX_CHARS_PER_MESSAGE) });
  }
  return cleaned;
}

async function handleChat(req, res) {
  if (!UPSTREAM_API_KEY) {
    return sendError(res, 503, 'Backend is not configured: UPSTREAM_API_KEY is missing.');
  }
  if (!tokenMatches(req.headers.authorization)) {
    return sendError(res, 401, 'Unauthorized.');
  }
  if (isRateLimited(clientIp(req))) {
    return sendError(res, 429, 'Too many requests. Please wait a minute.');
  }

  let parsed;
  try {
    parsed = JSON.parse(await readBody(req));
  } catch (err) {
    if (err.status === 413) return sendError(res, 413, 'Request too large.');
    return sendError(res, 400, 'Invalid JSON body.');
  }

  const messages = sanitizeMessages(parsed.messages);
  if (!messages) {
    return sendError(res, 400, 'messages must be a non-empty array of {role: user|assistant, content: string}.');
  }

  const model = ALLOWED_MODELS.includes(parsed.model) ? parsed.model : DEFAULT_MODEL;
  const temperature = Math.min(Math.max(Number(parsed.temperature) || 0.6, 0), 1);

  let upstream;
  try {
    upstream = await fetch(`${UPSTREAM_BASE_URL}/chat/completions`, {
      method: 'POST',
      headers: {
        Authorization: `Bearer ${UPSTREAM_API_KEY}`,
        'Content-Type': 'application/json'
      },
      body: JSON.stringify({
        model,
        temperature,
        max_tokens: MAX_OUTPUT_TOKENS,
        messages: [{ role: 'system', content: SYSTEM_PROMPT }, ...messages]
      }),
      signal: AbortSignal.timeout(UPSTREAM_TIMEOUT_MS)
    });
  } catch (err) {
    const timedOut = err && (err.name === 'TimeoutError' || err.name === 'AbortError');
    console.error('upstream request failed:', err && err.name);
    return sendError(res, 504, timedOut ? 'AI provider timed out.' : 'AI provider is unreachable.');
  }

  if (upstream.status === 429) return sendError(res, 429, 'AI provider rate limit reached. Try later.');
  if (!upstream.ok) {
    // Log the status only. Never forward upstream bodies, which may echo request data.
    console.error('upstream returned status', upstream.status);
    return sendError(res, 502, 'AI provider returned an error.');
  }

  let data;
  try {
    data = await upstream.json();
  } catch {
    return sendError(res, 502, 'AI provider returned an unreadable response.');
  }

  const choice = data && Array.isArray(data.choices) ? data.choices[0] : null;
  const content = choice && choice.message && typeof choice.message.content === 'string'
    ? choice.message.content
    : '';

  // Return a minimal OpenAI-compatible response.
  sendJson(res, 200, {
    object: 'chat.completion',
    model,
    choices: [
      {
        index: 0,
        message: { role: 'assistant', content },
        finish_reason: (choice && choice.finish_reason) || 'stop'
      }
    ]
  });
}

const server = http.createServer(async (req, res) => {
  try {
    if (req.method === 'GET' && req.url === '/health') {
      return sendJson(res, 200, { ok: true, upstreamConfigured: Boolean(UPSTREAM_API_KEY) });
    }
    if (req.method === 'POST' && req.url === '/v1/chat/completions') {
      return await handleChat(req, res);
    }
    return sendError(res, 404, 'Not found.');
  } catch (err) {
    console.error('unhandled error:', err && err.message);
    if (!res.headersSent) sendError(res, 500, 'Internal server error.');
  }
});

server.listen(PORT, () => {
  console.log(`Hindi Jarvis backend listening on port ${PORT}`);
  if (!UPSTREAM_API_KEY) console.warn('WARNING: no UPSTREAM_API_KEY/OPENAI_API_KEY set; /v1/chat/completions will return 503.');
});
