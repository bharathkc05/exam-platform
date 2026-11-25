import { act, renderHook } from '@testing-library/react';
import { useLockdown } from './useLockdown';

function setVisibility(state: 'visible' | 'hidden') {
  Object.defineProperty(document, 'visibilityState', { configurable: true, get: () => state });
  document.dispatchEvent(new Event('visibilitychange'));
}

describe('useLockdown', () => {
  let bodies: string[];

  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'setInterval', 'clearTimeout', 'clearInterval', 'Date'] });
    bodies = [];
    document.cookie = 'XSRF-TOKEN=t';
    vi.stubGlobal('fetch', vi.fn(async (_url: string, init?: RequestInit) => {
      if (typeof init?.body === 'string') {
        bodies.push(init.body);
      }
      return new Response(JSON.stringify({ stored: 1 }), { status: 202, headers: { 'Content-Type': 'application/json' } });
    }));
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
    setVisibility('visible');
  });

  it('LCK-1: outside fullscreen the content is blocked by the fullscreen overlay', () => {
    const { result } = renderHook(() => useLockdown('a1', ['LOCKDOWN'], true));
    expect(result.current.overlays).toContain('FULLSCREEN');
  });

  it('LCK-2 / LCK-8: a tab switch longer than 2 s is flagged with its duration; shorter ones are not', async () => {
    renderHook(() => useLockdown('a1', ['LOCKDOWN'], true));
    act(() => { vi.advanceTimersByTime(4_000); }); // past the start grace

    act(() => setVisibility('hidden'));
    act(() => { vi.advanceTimersByTime(1_000); });
    act(() => setVisibility('visible')); // 1 s: ignored
    act(() => setVisibility('hidden'));
    act(() => { vi.advanceTimersByTime(3_500); });
    act(() => setVisibility('visible'));

    await act(async () => { await vi.advanceTimersByTimeAsync(16_000); });
    const flags = bodies.flatMap((b) => (JSON.parse(b) as { flags: { code: string; durationMs: number }[] }).flags);
    expect(flags).toHaveLength(1);
    expect(flags[0]).toMatchObject({ code: 'TAB_SWITCH', durationMs: 3_500 });
  });

  it('LCK-3: copy, paste and the context menu are blocked and recorded', async () => {
    renderHook(() => useLockdown('a1', ['LOCKDOWN'], true));
    const copy = new Event('copy', { cancelable: true });
    act(() => { document.dispatchEvent(copy); });
    expect(copy.defaultPrevented).toBe(true);

    await act(async () => { await vi.advanceTimersByTimeAsync(16_000); });
    expect(bodies.join()).toContain('CLIPBOARD_ATTEMPT');
  });

  it('LCK-2: events in the first 3 s after start are suppressed as benign', async () => {
    renderHook(() => useLockdown('a1', ['LOCKDOWN'], true));
    act(() => setVisibility('hidden'));
    act(() => { vi.advanceTimersByTime(2_500); });
    act(() => setVisibility('visible'));
    await act(async () => { await vi.advanceTimersByTimeAsync(16_000); });
    expect(bodies.join()).not.toContain('TAB_SWITCH');
  });
});
