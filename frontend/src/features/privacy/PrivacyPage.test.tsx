import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { daysLeft } from './api';
import { PrivacyPage } from './PrivacyPage';

function json(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

const DEFERRED = {
  id: 'r1', userId: 'u1', userName: null, kind: 'ERASURE', status: 'DEFERRED', exportReady: false,
  deferralReason: 'A result of yours has not been released yet. Your data is erased once it is.',
  requestedAt: '2026-11-27T10:00:00Z', dueAt: '2026-12-27T10:00:00Z', completedAt: null, overdue: false,
};

describe('PrivacyPage', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('PRV-3: erasure needs an explicit confirmation, and a deferred request shows why it waits', async () => {
    document.cookie = 'XSRF-TOKEN=t';
    const posts: unknown[] = [];
    vi.stubGlobal('fetch', vi.fn(async (url: string, init?: RequestInit) => {
      if (url === '/api/me') {
        return json({ id: 'u1', email: 'a@x', fullName: 'Asha', role: 'STUDENT' });
      }
      if (init?.method === 'POST') {
        posts.push(JSON.parse(String(init.body)));
        return json({ ...DEFERRED, status: 'IN_PROGRESS', deferralReason: null }, 201);
      }
      return json([DEFERRED]);
    }));
    const router = createMemoryRouter([{ path: '/me/privacy', element: <PrivacyPage /> }], { initialEntries: ['/me/privacy'] });
    render(
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <RouterProvider router={router} />
      </QueryClientProvider>,
    );
    const user = userEvent.setup();

    expect(await screen.findByText(/has not been released yet/)).toBeTruthy();
    await user.click(screen.getByRole('button', { name: 'Request erasure' }));
    expect(posts).toEqual([]);
    await user.click(screen.getByRole('button', { name: 'Yes, erase my data' }));
    await vi.waitFor(() => expect(posts).toEqual([{ kind: 'ERASURE' }]));
  });

  it('PRV-3: the SLA counts whole days to the due date', () => {
    const now = new Date('2026-11-27T10:00:00Z').getTime();
    expect(daysLeft('2026-12-27T10:00:00Z', now)).toBe(30);
    expect(daysLeft('2026-11-26T10:00:00Z', now)).toBe(-1);
  });
});
