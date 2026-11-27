import { act, renderHook, waitFor } from '@testing-library/react';
import { useProctorMessages } from './useProctorMessages';

vi.mock('@/lib/ws/stomp', () => ({ subscribe: () => () => undefined }));

function json(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

describe('useProctorMessages', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('LIV-3: an unacknowledged warning comes back after a reload, ahead of messages, until acknowledged', async () => {
    document.cookie = 'XSRF-TOKEN=t';
    const posts: string[] = [];
    vi.stubGlobal('fetch', vi.fn(async (url: string, init?: RequestInit) => {
      if (init?.method === 'POST') {
        posts.push(url);
        return json({});
      }
      return json([
        { id: 'm1', attemptId: 'a1', kind: 'MESSAGE', body: 'Hello', at: '2026-11-27T10:00:00Z' },
        { id: 'w1', attemptId: 'a1', kind: 'WARN', body: 'Eyes on screen', at: '2026-11-27T10:01:00Z' },
      ]);
    }));
    const { result } = renderHook(() => useProctorMessages('a1', true));
    await waitFor(() => expect(result.current.current?.id).toBe('w1'));
    await act(() => result.current.acknowledge('w1'));
    expect(result.current.current?.id).toBe('m1');
    expect(posts).toEqual(['/api/attempts/a1/messages/w1/ack']);
  });

  it('LIV-5: raising a hand that is already raised counts as raised, not as an error', async () => {
    document.cookie = 'XSRF-TOKEN=t';
    vi.stubGlobal('fetch', vi.fn(async (_url: string, init?: RequestInit) => (init?.method === 'POST'
      ? new Response(JSON.stringify({ status: 409, code: 'INVALID_STATE_TRANSITION', detail: 'Your hand is already raised', currentState: 'RAISED' }),
        { status: 409, headers: { 'Content-Type': 'application/problem+json' } })
      : json([]))));
    const { result } = renderHook(() => useProctorMessages('a1', true));
    let problem: string | null = 'unset';
    await act(async () => { problem = await result.current.raiseHand('Help'); });
    expect(problem).toBeNull();
    expect(result.current.handRaised).toBe(true);
  });
});
