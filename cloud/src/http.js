/**
 * Shared HTTP helpers for the Hindi Jarvis Worker: error type, JSON/HTML responses.
 * Error bodies never include provider details or secrets.
 */

export class HttpError extends Error {
  constructor(status, code, message) {
    super(message);
    this.status = status;
    this.code = code;
  }
}

export function json(body, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      'Content-Type': 'application/json; charset=utf-8',
      'Cache-Control': 'no-store'
    }
  });
}

export function fail(status, code, message) {
  return json({ error: { code, message } }, status);
}

export function html(body) {
  return new Response(body, {
    status: 200,
    headers: {
      'Content-Type': 'text/html; charset=utf-8',
      'Cache-Control': 'no-store',
      'Content-Security-Policy': "default-src 'self'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'self'"
    }
  });
}

export function methodNotAllowed() {
  return fail(405, 'method_not_allowed', 'Method not allowed for this endpoint.');
}
