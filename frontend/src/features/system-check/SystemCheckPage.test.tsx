import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createMemoryRouter, RouterProvider } from 'react-router';
import type * as Checks from './checks';
import { SystemCheckPage } from './SystemCheckPage';

vi.mock('./checks', async (original) => ({
  ...(await original<typeof Checks>()),
  detectBrowser: () => ({ ok: true, name: 'Chrome', major: 150, reason: null }),
  missingApis: () => [],
}));

function json(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

const EXAM = {
  attemptId: 'a1', examId: 'e1', title: 'Fresher hiring test', instructions: null, examStatus: 'OPEN',
  attemptStatus: 'NOT_STARTED', entryOpensAt: '2026-01-01T12:00:00Z', entryClosesAt: '2099-01-01T14:00:00Z',
  hardCloseAt: '2099-01-01T16:00:00Z', durationMinutes: 90, effectiveDurationMinutes: 90, accessCodeRequired: false,
  requirements: [], spotlight: true, accessibilityMode: false,
};
const CONFIG = {
  attemptId: 'a1', examTitle: 'Fresher hiring test', state: 'NOT_STARTED', serverTime: '2026-11-28T10:00:00Z',
  checkOpensAt: '2026-01-01T11:00:00Z', checkClosesAt: '2099-01-01T14:00:00Z', checkValidUntil: null,
  requiredSteps: ['BROWSER', 'CONSENT', 'FULLSCREEN'],
  thresholds: { maxRttMs: 500, minDownlinkKbps: 1000, minVideoWidth: 640, minVideoHeight: 480, minBrowserMajor: 140 },
  consent: { version: 'dpdp-notice-v1', text: 'Privacy notice text', sha256: 'x', latestDecision: null },
  examOwnerContact: 'exams@x', declaration: { version: 'honesty-v1', text: 'x' }, instructions: null, sections: [],
};

describe('SystemCheckPage', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('§5.6 / 3.i-3.ii: one row open at a time, each pass opens the next, and Start Test unlocks after the server check', async () => {
    document.cookie = 'XSRF-TOKEN=t';
    const posts: string[] = [];
    vi.stubGlobal('fetch', vi.fn(async (url: string, init?: RequestInit) => {
      if (init?.method === 'POST') {
        posts.push(url);
        return url.endsWith('/consent')
          ? json({ version: 'dpdp-notice-v1', decision: 'ACCEPTED', examOwnerContact: 'exams@x' })
          : json({ passed: true, steps: {}, state: 'READY', checkValidUntil: '2099-01-01T14:00:00Z' });
      }
      if (url === '/api/me') {
        return json({ id: 'u1', email: 'a@x', fullName: 'Asha', role: 'STUDENT' });
      }
      return url === '/api/me/exams' ? json([EXAM]) : json(CONFIG);
    }));
    document.documentElement.requestFullscreen = vi.fn().mockResolvedValue(undefined);
    const router = createMemoryRouter([
      { path: '/attempts/:attemptId/check', element: <SystemCheckPage /> },
      { path: '/attempts/:attemptId', element: <p>Exam page</p> },
    ], { initialEntries: ['/attempts/a1/check'] });
    render(
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <RouterProvider router={router} />
      </QueryClientProvider>,
    );
    const user = userEvent.setup();
    const header = (name: RegExp) => screen.getByRole('button', { name });
    const expanded = () => screen.getAllByRole('button').filter((b) => b.getAttribute('aria-expanded') === 'true');

    // The browser row runs by itself, passes and hands over to the privacy notice.
    await screen.findByText('Chrome 150');
    expect(header(/Review the Privacy Notice/).hasAttribute('disabled')).toBe(false);
    expect(header(/Enter Fullscreen Mode/).hasAttribute('disabled')).toBe(true);
    await vi.waitFor(() => expect(header(/Review the Privacy Notice/).getAttribute('aria-expanded')).toBe('true'));
    expect(expanded()).toHaveLength(1);

    await user.click(screen.getByRole('button', { name: 'I Accept' }));
    await vi.waitFor(() => expect(header(/Enter Fullscreen Mode/).getAttribute('aria-expanded')).toBe('true'));
    expect(expanded()).toHaveLength(1);
    expect((screen.getByRole('button', { name: 'Start Test' }) as HTMLButtonElement).disabled).toBe(true);

    await user.click(screen.getByRole('button', { name: 'Enter Fullscreen' }));
    await screen.findByText('All checks passed. You can start the test.');
    expect(posts).toEqual(['/api/attempts/a1/consent', '/api/attempts/a1/system-check']);
    expect(screen.getAllByRole('img', { name: 'Done' })).toHaveLength(3);
    await user.click(screen.getByRole('button', { name: 'Start Test' }));
    expect(await screen.findByText('Exam page')).toBeTruthy();
  });
});
