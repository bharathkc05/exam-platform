/**
 * HTTP client for the backend (ARCHITECTURE §6.1). Auth is cookie-only: tokens are HttpOnly cookies and never
 * touch JavaScript (CLAUDE.md §6). State-changing requests carry `X-CSRF-Token` copied from the `XSRF-TOKEN`
 * cookie. Errors are RFC 9457 problem+json with a stable `code` and, on 409, the attempt's `currentState`.
 */

/** One field-level problem of a VALIDATION_FAILED response, e.g. `payload.options[2].text`. */
export interface FieldError {
  field: string;
  message: string;
}

export class ApiError extends Error {
  readonly status: number;
  readonly code: string;
  readonly currentState: string | undefined;
  readonly errors: FieldError[];

  constructor(status: number, code: string, detail: string, currentState?: string, errors: FieldError[] = []) {
    super(detail);
    this.name = 'ApiError';
    this.status = status;
    this.code = code;
    this.currentState = currentState;
    this.errors = errors;
  }

  /** Network failures, timeouts and 5xx are worth retrying; 4xx are not. */
  get retryable(): boolean {
    return this.status === 0 || this.status >= 500 || this.status === 429;
  }
}

const CSRF_COOKIE = 'XSRF-TOKEN';
const CSRF_HEADER = 'X-CSRF-Token';
const UNSAFE = new Set(['POST', 'PUT', 'PATCH', 'DELETE']);

function readCookie(name: string): string | undefined {
  return document.cookie
    .split(';')
    .map((part) => part.trim())
    .find((part) => part.startsWith(`${name}=`))
    ?.slice(name.length + 1);
}

let csrfBootstrap: Promise<void> | null = null;

/** `GET /api/auth/csrf` issues the cookie before the first state-changing call (ARCHITECTURE §6.2). */
async function ensureCsrfCookie(): Promise<void> {
  if (readCookie(CSRF_COOKIE)) {
    return;
  }
  csrfBootstrap ??= fetch('/api/auth/csrf', { credentials: 'same-origin' }).then(() => undefined);
  try {
    await csrfBootstrap;
  } finally {
    csrfBootstrap = null;
  }
}

let refreshing: Promise<boolean> | null = null;
const refreshListeners = new Set<() => void>();

/**
 * Runs after every successful session refresh. The STOMP connection subscribes so it reconnects with the new access
 * token: a WebSocket session keeps the token from its handshake, and the server rejects frames once that expires.
 */
export function onSessionRefreshed(listener: () => void): () => void {
  refreshListeners.add(listener);
  return () => {
    refreshListeners.delete(listener);
  };
}

/** One refresh at a time; concurrent 401s wait for the same rotation (refresh tokens are single-use). */
async function refreshSession(): Promise<boolean> {
  refreshing ??= (async () => {
    await ensureCsrfCookie();
    const response = await fetch('/api/auth/refresh', {
      method: 'POST',
      credentials: 'same-origin',
      headers: { [CSRF_HEADER]: readCookie(CSRF_COOKIE) ?? '' },
    });
    if (response.ok) {
      refreshListeners.forEach((listener) => listener());
    }
    return response.ok;
  })();
  try {
    return await refreshing;
  } finally {
    refreshing = null;
  }
}

export interface RequestOptions {
  method?: string;
  body?: unknown;
  /** Multipart upload; the browser sets the boundary header. */
  form?: FormData;
  headers?: Record<string, string>;
  /** Aborts the request after this many milliseconds (ARCHITECTURE §4.2: 5 s for saves). */
  timeoutMs?: number;
  signal?: AbortSignal;
}

async function toApiError(response: Response): Promise<ApiError> {
  let code = `HTTP_${response.status}`;
  let detail = response.statusText;
  let currentState: string | undefined;
  let errors: FieldError[] = [];
  try {
    const problem = (await response.json()) as { code?: string; detail?: string; currentState?: string; errors?: FieldError[] };
    code = problem.code ?? code;
    detail = problem.detail ?? detail;
    currentState = problem.currentState;
    errors = Array.isArray(problem.errors) ? problem.errors : [];
  } catch {
    // not problem+json (e.g. a proxy error page)
  }
  return new ApiError(response.status, code, detail, currentState, errors);
}

async function send(path: string, options: RequestOptions): Promise<Response> {
  const method = options.method ?? 'GET';
  const headers: Record<string, string> = { Accept: 'application/json', ...options.headers };
  if (UNSAFE.has(method)) {
    await ensureCsrfCookie();
    headers[CSRF_HEADER] = readCookie(CSRF_COOKIE) ?? '';
  }
  let body: string | FormData | undefined;
  if (options.form) {
    body = options.form;
  } else if (options.body !== undefined) {
    headers['Content-Type'] = 'application/json';
    body = JSON.stringify(options.body);
  }
  const controller = new AbortController();
  const timer = options.timeoutMs ? setTimeout(() => controller.abort(), options.timeoutMs) : undefined;
  options.signal?.addEventListener('abort', () => controller.abort(), { once: true });
  try {
    return await fetch(path, { method, headers, body, credentials: 'same-origin', signal: controller.signal });
  } catch (cause) {
    throw new ApiError(0, 'NETWORK_ERROR', cause instanceof Error ? cause.message : 'Network error');
  } finally {
    if (timer) {
      clearTimeout(timer);
    }
  }
}

/** Access tokens live 15 minutes (ARCHITECTURE §6.2); a running exam renews well before that. */
export const SESSION_REFRESH_MS = 10 * 60_000;

/**
 * PRD ATT-4 / AUTH-2: while an attempt runs, refresh now and then every {@link SESSION_REFRESH_MS}, so the heartbeat
 * socket never carries an expired token (which would silence heartbeats long enough for a false HEARTBEAT_LOST).
 *
 * @returns stops the timer
 */
export function keepSessionFresh(): () => void {
  const renew = () => {
    void refreshSession().catch(() => false);
  };
  renew();
  const timer = setInterval(renew, SESSION_REFRESH_MS);
  return () => clearInterval(timer);
}

/** Sends a request; on an expired access token it refreshes once and retries. */
export async function api<T>(path: string, options: RequestOptions = {}): Promise<T> {
  let response = await send(path, options);
  if (response.status === 401 && !path.startsWith('/api/auth/')) {
    const error = await toApiError(response.clone());
    if (error.code === 'TOKEN_EXPIRED' && (await refreshSession())) {
      response = await send(path, options);
    }
  }
  if (!response.ok) {
    throw await toApiError(response);
  }
  if (response.status === 204 || response.headers.get('Content-Length') === '0') {
    return undefined as T;
  }
  return (await response.json()) as T;
}
