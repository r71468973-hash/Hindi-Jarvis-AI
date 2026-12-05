/**
 * Fish Audio text-to-speech proxy.
 *
 * The Fish Audio API key lives only in the Worker secret FISH_AUDIO_API_KEY. The app asks for
 * speech through POST /api/tts and gets back audio/mpeg, streamed through this Worker.
 * Only voices listed in FISH_AUDIO_VOICE_IDS can be used, so the app cannot pick arbitrary IDs.
 *
 * NOTE: the endpoint URL and the "model" header follow Fish Audio's public docs as known at
 * the time of writing. They are configurable (FISH_AUDIO_URL, FISH_AUDIO_MODEL) and must be
 * checked against the current docs before the first live call.
 */
import { HttpError } from './http.js';
import { upstreamFetch, checkUpstreamStatus } from './upstream.js';
import { splitList } from './providers.js';

export const TTS_MAX_CHARS = 1000;
const DEFAULT_FISH_URL = 'https://api.fish.audio/v1/tts';
const TTS_TIMEOUT_MS = 25000;

export function ttsConfigured(env) {
  return Boolean(env.FISH_AUDIO_API_KEY) && splitList(env.FISH_AUDIO_VOICE_IDS).length > 0;
}

export function validateTtsText(value) {
  if (typeof value !== 'string' || !value.trim()) {
    throw new HttpError(400, 'invalid_text', 'text must be a non-empty string.');
  }
  const text = value.trim();
  if (text.length > TTS_MAX_CHARS) {
    throw new HttpError(400, 'text_too_long', `text must be at most ${TTS_MAX_CHARS} characters.`);
  }
  return text;
}

/** Picks the voice to use: the requested one if it is allowed, otherwise the configured default. */
export function resolveVoice(env, requested) {
  if (!ttsConfigured(env)) {
    throw new HttpError(503, 'tts_not_configured', 'Text-to-speech is not configured on the server.');
  }
  const voices = splitList(env.FISH_AUDIO_VOICE_IDS);
  if (requested === undefined || requested === null || requested === '') {
    const preferred = env.FISH_AUDIO_DEFAULT_VOICE_ID;
    return preferred && voices.includes(preferred) ? preferred : voices[0];
  }
  if (typeof requested !== 'string' || !voices.includes(requested)) {
    throw new HttpError(400, 'voice_not_allowed', 'That voice is not enabled on the server. See GET /api/models.');
  }
  return requested;
}

/** Calls Fish Audio and returns a Response that streams the MP3 audio to the client. */
export async function synthesizeSpeech(env, { text, voiceId }) {
  const res = await upstreamFetch(env.FISH_AUDIO_URL || DEFAULT_FISH_URL, {
    method: 'POST',
    headers: {
      Authorization: `Bearer ${env.FISH_AUDIO_API_KEY}`,
      'Content-Type': 'application/json',
      model: env.FISH_AUDIO_MODEL || 's3-pro-free'
    },
    body: JSON.stringify({
      text,
      reference_id: voiceId,
      format: 'mp3',
      mp3_bitrate: 128,
      latency: 'balanced'
    })
  }, 'fish', TTS_TIMEOUT_MS);

  if (!res.ok && res.status === 429) {
    throw new HttpError(429, 'tts_rate_limited', 'The speech provider rate limit was reached. Try later.');
  }
  checkUpstreamStatus(res, 'fish');
  if (!res.body) throw new HttpError(502, 'tts_provider_error', 'The speech provider returned no audio.');

  // Only the audio is passed on. Upstream headers are not copied.
  return new Response(res.body, {
    status: 200,
    headers: { 'Content-Type': 'audio/mpeg', 'Cache-Control': 'no-store' }
  });
}
