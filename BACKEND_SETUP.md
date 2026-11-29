# Backend Setup

The Android app calls your own HTTPS backend. The backend holds the AI provider key and
forwards chat requests to an OpenAI-compatible API. **The key never goes into the APK.**

```
Android app  --HTTPS-->  Hindi Jarvis backend  --HTTPS-->  OpenAI-compatible provider
             (optional token)   (API key lives here)
```

Location: `backend/` (`server.js`, `package.json`, `.env.example`). It has **no npm
dependencies**. It needs Node.js 18 or newer (20.6+ for `--env-file`).

## Endpoints

| Method | Path | Purpose |
|---|---|---|
| GET | `/health` | Returns `{"ok":true,"upstreamConfigured":true}`. Use it to test deployment. |
| POST | `/v1/chat/completions` | OpenAI-compatible chat. Body: `{"model","messages":[{"role","content"}]}`. |

Safety features:
- Requests are capped at 32 KB, 20 messages, and 2,000 characters per message.
- Optional `JARVIS_CLIENT_TOKEN` is checked as `Authorization: Bearer <token>`.
- 30 requests per minute per client IP (configurable).
- The Hindi system prompt is set on the server, so the app cannot override it.
- Upstream error bodies are never forwarded to the app, so they cannot leak details.

## Step 1: Get a provider key

Create an API key at your provider's console (for example, OpenAI). Keep it private.
You are responsible for the provider's usage charges. Set a spending limit there.

## Step 2: Run locally (optional test)

```bash
cd backend
cp .env.example .env
# Edit .env: set UPSTREAM_API_KEY to your real key.
node --env-file=.env server.js
```

In another terminal:

```bash
curl http://localhost:8080/health

curl -X POST http://localhost:8080/v1/chat/completions \
  -H "Content-Type: application/json" \
  -d '{"model":"gpt-4o-mini","messages":[{"role":"user","content":"नमस्ते, आप कैसे हैं?"}]}'
```

Local `http://` cannot be used by the Android app (it accepts HTTPS only). For phone testing,
deploy the backend (Step 3) or use a tunnel that gives you HTTPS.

## Step 3: Deploy with HTTPS

Any Node.js host works. Two common options:

### Option 1: Render (web service)

1. Push this repository to GitHub.
2. In Render, choose **New > Web Service** and connect the repository.
3. Settings:
   - **Root Directory:** `backend`
   - **Build Command:** `npm install` (or leave empty)
   - **Start Command:** `npm start`
4. In **Environment**, add the secrets below. Do not write them in code.
5. Deploy. Render gives you an `https://<name>.onrender.com` URL.

### Option 2: Railway

1. Create a project from the GitHub repository.
2. Set **Root Directory** to `backend`.
3. Railway detects Node and runs `npm start`.
4. Add the variables below, then generate a public domain under **Networking**.

### Environment variables (set on the host, never in git)

| Variable | Required | Value |
|---|---|---|
| `UPSTREAM_API_KEY` | yes | Your provider key |
| `UPSTREAM_BASE_URL` | no | Default `https://api.openai.com/v1` |
| `JARVIS_CLIENT_TOKEN` | recommended | Long random string (see below) |
| `DEFAULT_MODEL` | no | Default `gpt-4o-mini` |
| `ALLOWED_MODELS` | no | Comma list the app may request, e.g. `gpt-4o-mini` |
| `RATE_LIMIT_PER_MINUTE` | no | Default `30` |

Generate the client token:

```bash
node -e "console.log(require('crypto').randomBytes(32).toString('hex'))"
```

## Step 4: Connect the app

1. Open **Hindi Jarvis AI** > Settings (gear icon).
2. **Backend URL:** `https://your-service.example.com` (HTTPS only, no trailing path).
3. **Model name:** `gpt-4o-mini` (must be in `ALLOWED_MODELS`).
4. **Backend access token:** the same value as `JARVIS_CLIENT_TOKEN`, if you set one.
5. Tap **Save**.

The token is stored only in the app's private storage on your phone. It is not in the APK.
It is still a shared secret, so keep it private and rotate it if it leaks.

## Step 5: Verify

- `https://your-service/health` should return `"ok": true` and `"upstreamConfigured": true`.
- In the app, send "नमस्ते" with internet on. You should get a Hindi reply, spoken aloud.
- With internet off, send "समय बताओ". The app answers locally.

## Troubleshooting

| Problem | Likely cause |
|---|---|
| App: "बैकएंड ऑथेंटिकेशन विफल" | Token mismatch between app Settings and `JARVIS_CLIENT_TOKEN`. |
| App: "अनुरोध विफल रहा (400)" | Model not in `ALLOWED_MODELS`, or the message is malformed. |
| App: "बैकएंड में त्रुटि (503)" | `UPSTREAM_API_KEY` missing on the server. Check the host logs. |
| App: "AI provider rate limit reached" | Provider quota or your per-minute limit. Wait or raise the limit. |
| Health check fails | Service not started or wrong port. Hosts set `PORT` automatically. |

## Security checklist

- [ ] `UPSTREAM_API_KEY` is set only on the host, never in the repo or APK.
- [ ] `backend/.env` is not committed (it is in `.gitignore`).
- [ ] `JARVIS_CLIENT_TOKEN` is set, so random internet users cannot use your key.
- [ ] A spending limit is set at your AI provider.
- [ ] The backend URL uses HTTPS.
