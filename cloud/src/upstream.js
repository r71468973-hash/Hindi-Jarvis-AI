/**
 * Calls to upstream AI / speech providers. Every failure is turned into an HttpError with a
 * stable code. The provider's response body is never forwarded (it can echo request data),
 * and only the status code is logged.
 */
import { HttpError } from './http.js';

/** fetch() with a timeout. Maps timeouts and network failures to HttpError codes. */
export async function upstreamFetch(url, init, provider, timeoutMs) {
  try {
    return await fetch(url, { ...init, signal: AbortSignal.timeout(timeoutMs) });
  } catch (err) {
    const timedOut = err && (err.name === 'TimeoutError' || err.name === 'AbortError');
    console.error(JSON.stringify({ event: 'upstream_error', provider, reason: timedOut ? 'timeout' : 'network' }));
    throw timedOut
      ? new HttpError(504, 'upstream_timeout', 'The AI provider did not respond in time. Try again.')
      : new HttpError(502, 'upstream_unreachable', 'Could not reach the AI provider. Try again.');
  }
}

/** Throws a clean HttpError when the provider answered with an error status. */
export function checkUpstreamStatus(res, provider) {
  if (res.ok) return;
  console.error(JSON.stringify({ event: 'upstream_status', provider, status: res.status }));
  if (res.status === 429) {
    throw new HttpError(429, 'provider_rate_limited', 'The AI provider rate limit was reached. Try later.');
  }
  if (res.status === 401 || res.status === 403) {
    // The server's provider key was rejected. This is a server setup problem, not a client error.
    throw new HttpError(502, 'provider_auth_error', 'The AI provider rejected the server key. Check the Worker secret.');
  }
  throw new HttpError(502, 'provider_error', 'The AI provider returned an error.');
}

/** Parses a provider JSON body. An unreadable body is a provider error. */
export async function readUpstreamJson(res, provider) {
  try {
    return await res.json();
  } catch {
    console.error(JSON.stringify({ event: 'upstream_unreadable', provider }));
    throw new HttpError(502, 'provider_error', 'The AI provider returned an unreadable response.');
  }
}
