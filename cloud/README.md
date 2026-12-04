# Hindi Jarvis AI - Cloud Backend (Cloudflare Workers)

A serverless HTTPS backend for the Hindi Jarvis Android app. It routes requests to
OpenAI and Google Gemini models. **All provider keys and the access token live in
Cloudflare Worker secrets. None of them go into the Android app or this repository.**

Source: `src/worker.js` (no npm dependencies). Tests: `test/worker.test.mjs`.

## Endpoints

| Method | Path | Auth | Purpose |
|---|---|---|---|
| GET | `/health` | none | Liveness check. Returns `{ok, service, time}`. |
| GET | `/api/models` | token | Enabled models and the default. |
| POST | `/api/chat` | token | Text chat. Body: `{model?, messages[], language?}`. Returns `{model, provider, reply}`. |
| POST | `/api/voice` | token | Voice request. The phone transcribes speech on-device and sends `{transcript, language?, model?, history?}`. Returns `{model, provider, reply}`, where `reply` is plain text for TextToSpeech. |
| POST | `/v1/chat/completions` | token | OpenAI-compatible. This is the format the current Android app already uses. |
| GET | `/admin` | none (page only) | Mobile test page. It calls the API with a token you type in. Nothing is stored. |

`language` is `"hi"`, `"en"`, or omitted (the reply follows the user's language).
`messages` roles are `user` and `assistant` only. Up to 20 messages, 2,000 characters each.

### Error format

Every error returns `{"error": {"code": "...", "message": "..."}}`. Common codes:
`unauthorized` (401), `model_not_allowed` (400), `invalid_messages` (400),
`rate_limited` / `provider_rate_limited` (429), `provider_not_configured` (503),
`upstream_timeout` (504), `provider_error` / `empty_reply` (502).

## Security

- Access token checked with a constant-time comparison.
- **Fails closed:** if `JARVIS_ACCESS_TOKEN` is missing, every protected route returns 503.
- Provider keys are only read from Worker bindings. Gemini's key is sent in the
  `x-goog-api-key` header, never in a URL.
- Provider error bodies are never returned to the client (they can echo input).
- The client cannot send `system` messages, so the server's Hindi/English system prompt cannot be overridden.
- Logs record method, path, status and duration only. No bodies, tokens or IPs.
- Rate limiting is **best-effort per isolate**. For strict limits, add a Cloudflare
  Rate Limiting binding in the dashboard (Security > WAF > Rate limiting rules on
  `/api/*` and `/v1/*`).

## Prerequisites

- A Cloudflare account (the free plan is enough for a personal backend).
- Node.js 18+ on your computer, for the Wrangler CLI.
- An OpenAI API key and/or a Gemini API key, created in each provider's console.
  Set a spending limit in each console.

## Deploy

```bash
cd cloud

# 1. Run the tests first (no network or keys needed)
node --test test/worker.test.mjs

# 2. Log in to Cloudflare (opens a browser)
npx wrangler@latest login

# 3. Generate a strong access token. Save the output; you will enter it in the app.
node -e "console.log(require('crypto').randomBytes(32).toString('hex'))"

# 4. Store secrets in Cloudflare. Each command prompts you to paste the value.
npx wrangler@latest secret put JARVIS_ACCESS_TOKEN
npx wrangler@latest secret put OPENAI_API_KEY
npx wrangler@latest secret put GEMINI_API_KEY      # skip if you only use OpenAI

# 5. Deploy
npx wrangler@latest deploy
```

After `deploy`, Wrangler prints your URL, for example
`https://hindi-jarvis-cloud.<your-subdomain>.workers.dev`. That is your **Backend URL**.

Automatic deploys: connect the repository in Cloudflare (Workers & Pages > Create >
Connect to Git), set the root directory to `cloud`, and keep the secrets in the dashboard.

## Test the deployed server

Replace the URL and token with your values.

```bash
BASE="https://hindi-jarvis-cloud.<your-subdomain>.workers.dev"
TOKEN="<your access token>"

curl -s "$BASE/health"
curl -s -H "Authorization: Bearer $TOKEN" "$BASE/api/models"
curl -s -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"model":"gpt-4o-mini","messages":[{"role":"user","content":"नमस्ते, आप कैसे हैं?"}]}' \
  "$BASE/api/chat"
curl -s -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"model":"gemini-2.5-flash","transcript":"समय क्या है?"}' \
  "$BASE/api/voice"
```

Expected: `/health` returns `"ok":true`. `/api/models` lists your models. The chat and
voice calls return a `reply` in Hindi. A `provider_not_configured` error means you have
not set that provider's key.

## Local development

```bash
cd cloud
cp .dev.vars.example .dev.vars     # then fill in values (never commit this file)
npx wrangler@latest dev            # http://localhost:8787
```

## Fill in the Jarvis Android app

Open the app, then Settings:

| Field in the app | What to enter |
|---|---|
| Backend URL | Your `https://...workers.dev` URL, with no trailing slash and no path |
| Model name | `gpt-4o-mini` (OpenAI) or `gemini-2.5-flash` (Gemini). It must be in `ALLOWED_MODELS`. |
| Backend access token | The token from step 3. Leave empty only if you deliberately removed the token check (not recommended). |

Tap **Save**. The app sends the token as `Authorization: Bearer <token>`, which the
backend accepts. The app's existing `/v1/chat/completions` request and response format
is supported unchanged, so no app code changes are needed.

## Updating the model list

Change `ALLOWED_MODELS` and `DEFAULT_MODEL` in `wrangler.toml`, then run `npx wrangler@latest deploy`.
Model IDs change over time. Check the provider docs before you deploy.

## Troubleshooting

| Symptom | Fix |
|---|---|
| `503 server_misconfigured` | `JARVIS_ACCESS_TOKEN` was not set. Run step 4 and deploy again. |
| `401 unauthorized` | The app token differs from the secret. Re-enter it exactly. |
| `400 model_not_allowed` | Use a model listed by `GET /api/models`. |
| `503 provider_not_configured` | Set that provider's key with `wrangler secret put`. |
| `429 provider_rate_limited` | The provider quota is used up. Check its billing and limits. |
| `502 provider_error` | Check the Worker logs in the Cloudflare dashboard (Workers > your Worker > Logs). |

## Groq, fallback, streaming and TTS (Stage 1)

**Secrets (never in git or the app).** Run these in `cloud/`. Each command asks for the value
at the prompt, so the key is not typed into chat or saved in a file:

```bash
npx wrangler secret put GROQ_API_KEY          # Groq free tier key
npx wrangler secret put OPENAI_API_KEY        # optional
npx wrangler secret put GEMINI_API_KEY        # optional
npx wrangler secret put FISH_AUDIO_API_KEY    # optional; /api/tts only
```

**Routing.** `model: "auto"` (the default) tries Groq, then OpenAI, then Gemini. Only providers
with a key are used. Fallback happens only for provider failures (timeout, network, 429,
5xx, rejected key, empty reply). Bad input never falls back. A specific model never falls back.

**New endpoints.**

| Method | Path | Purpose |
|---|---|---|
| POST | `/api/chat/stream` | Streams the reply as SSE: `delta` events `{text}`, then `done` `{model, provider, fallbackUsed}`, or an `error` event. |
| POST | `/api/tts` | Returns `audio/mpeg` from Fish Audio. Body `{text, voice_id?, format?}`. Voices come from `FISH_AUDIO_VOICE_IDS`. |

`/api/chat` also accepts `tools` (function definitions) and returns `tool_calls`. Tools are
not supported on Gemini or on the stream endpoint.

**Tests.** No real calls are made. Every upstream call is mocked.

```bash
node --test test/worker.test.mjs test/stage1.test.mjs
```
