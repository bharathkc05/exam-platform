import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { ActionDialog } from './ProctorActions';
import type { Tile } from './model';

const TILE: Tile = {
  candidateId: 'u1', name: 'Asha', externalId: 'R1', attemptId: 'a1', state: 'IN_PROGRESS', band: 'LOW', score: 0,
  lastFlagCode: null, lastFlagAt: null, connected: true, camera: true, screen: true, proctorIds: ['p1'],
};

function json(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

function renderDialog(action: 'warn' | 'pause', onDone = vi.fn()) {
  render(
    <QueryClientProvider client={new QueryClient()}>
      <ActionDialog action={action} tile={TILE} onClose={vi.fn()} onDone={onDone} />
    </QueryClientProvider>,
  );
  return onDone;
}

describe('ActionDialog', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('LIV-3 / AD-8: a warning is sent once with its text and a stable Idempotency-Key per dialog', async () => {
    document.cookie = 'XSRF-TOKEN=t';
    const calls: RequestInit[] = [];
    vi.stubGlobal('fetch', vi.fn(async (_url: string, init?: RequestInit) => {
      calls.push(init ?? {});
      return json({ id: 'm1', attemptId: 'a1', kind: 'WARN', direction: 'PROCTOR_TO_CANDIDATE', body: 'x', at: '', ackedAt: null });
    }));
    const user = userEvent.setup();
    const onDone = renderDialog('warn');
    const send = screen.getByRole('button', { name: 'Send warning' });
    expect((send as HTMLButtonElement).disabled).toBe(true);
    await user.type(screen.getByLabelText(/Warning shown to the candidate/), 'Eyes on your screen');
    await user.click(send);

    await vi.waitFor(() => expect(onDone).toHaveBeenCalledWith('Eyes on your screen'));
    expect(JSON.parse(String(calls[0]?.body))).toEqual({ text: 'Eyes on your screen' });
    expect(new Headers(calls[0]?.headers).get('Idempotency-Key')).toMatch(/^[0-9a-f-]{36}$/);
  });

  it('LIV-3: a conflicting concurrent action shows the current state instead of failing silently', async () => {
    document.cookie = 'XSRF-TOKEN=t';
    vi.stubGlobal('fetch', vi.fn(async () => new Response(JSON.stringify({
      type: 'about:blank', title: 'Conflict', status: 409, code: 'INVALID_STATE_TRANSITION',
      detail: 'The attempt changed meanwhile', currentState: 'SUBMITTED',
    }), { status: 409, headers: { 'Content-Type': 'application/problem+json' } })));
    const user = userEvent.setup();
    const onDone = renderDialog('pause');
    await user.type(screen.getByLabelText(/Reason/), 'Phone visible');
    await user.click(screen.getByRole('button', { name: 'Pause' }));
    expect(await screen.findByText(/now submitted/)).toBeTruthy();
    expect(onDone).not.toHaveBeenCalled();
  });
});
