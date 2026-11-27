import { keepSessionFresh, onSessionRefreshed, SESSION_REFRESH_MS } from './client';

function ok() {
  return new Response(null, { status: 204 });
}

describe('session keeper', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    document.cookie = 'XSRF-TOKEN=t';
  });
  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  it('ATT-4 / AUTH-2: a running exam refreshes the session at once and then before the 15-minute access token expires', async () => {
    const calls: string[] = [];
    vi.stubGlobal('fetch', vi.fn(async (url: string) => {
      calls.push(url);
      return ok();
    }));
    const stop = keepSessionFresh();
    await vi.advanceTimersByTimeAsync(0);
    expect(calls).toEqual(['/api/auth/refresh']);
    expect(SESSION_REFRESH_MS).toBeLessThan(15 * 60_000);
    await vi.advanceTimersByTimeAsync(SESSION_REFRESH_MS);
    expect(calls).toHaveLength(2);
    stop();
    await vi.advanceTimersByTimeAsync(SESSION_REFRESH_MS * 3);
    expect(calls).toHaveLength(2);
  });

  it('ATT-4: every successful refresh tells listeners (the STOMP connection reconnects with the new token)', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => ok()));
    const listener = vi.fn();
    const off = onSessionRefreshed(listener);
    const stop = keepSessionFresh();
    await vi.advanceTimersByTimeAsync(0);
    expect(listener).toHaveBeenCalledTimes(1);
    off();
    stop();
  });

  it('ATT-4: a failed refresh does not reconnect anything', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => new Response(null, { status: 401 })));
    const listener = vi.fn();
    const off = onSessionRefreshed(listener);
    const stop = keepSessionFresh();
    await vi.advanceTimersByTimeAsync(0);
    expect(listener).not.toHaveBeenCalled();
    off();
    stop();
  });
});
