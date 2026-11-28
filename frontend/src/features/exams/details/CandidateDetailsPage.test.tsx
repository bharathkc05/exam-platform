import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { CandidateDetailsPage } from './CandidateDetailsPage';

function json(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

const ME = { id: 'u1', email: 'asha@college.edu', fullName: 'Asha Rao', externalId: 'PES1UG23CS001', role: 'STUDENT' };
const EXAM = {
  attemptId: 'a1', examId: 'e1', title: 'Fresher hiring test', instructions: null, examStatus: 'OPEN',
  attemptStatus: 'NOT_STARTED', entryOpensAt: '2026-11-17T12:00:00Z', entryClosesAt: '2026-11-17T14:00:00Z',
  hardCloseAt: '2026-11-17T16:00:00Z', durationMinutes: 90, effectiveDurationMinutes: 90, accessCodeRequired: false,
  requirements: [], spotlight: true, accessibilityMode: false,
};
const CONFIG = {
  attemptId: 'a1', examTitle: 'Fresher hiring test', state: 'NOT_STARTED', examOwnerContact: 'exams@college.edu',
  declaration: { version: 'honesty-v1', text: 'I will take this test on my own.' },
};

function setup(declarationStatus = 200) {
  document.cookie = 'XSRF-TOKEN=t';
  const posts: { url: string; body: unknown }[] = [];
  vi.stubGlobal('fetch', vi.fn(async (url: string, init?: RequestInit) => {
    if (init?.method === 'POST') {
      posts.push({ url, body: JSON.parse(String(init.body)) });
      return declarationStatus === 200
        ? json({ version: 'honesty-v1', sha256: 'abc' })
        : json({ code: 'DECLARATION_VERSION_MISMATCH', detail: 'changed' }, declarationStatus);
    }
    if (url === '/api/me') {
      return json(ME);
    }
    if (url === '/api/me/exams') {
      return json([EXAM]);
    }
    return json(CONFIG);
  }));
  const router = createMemoryRouter([
    { path: '/attempts/:attemptId/details', element: <CandidateDetailsPage /> },
    { path: '/attempts/:attemptId/check', element: <p>System check page</p> },
  ], { initialEntries: ['/attempts/a1/details'] });
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  );
  return { posts, user: userEvent.setup() };
}

describe('CandidateDetailsPage', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('SYS-4: shows the registered details read-only, with nothing to type into', async () => {
    setup();

    expect(await screen.findByText('Asha Rao')).toBeTruthy();
    expect(screen.getByText('asha@college.edu')).toBeTruthy();
    expect(screen.getByText('PES1UG23CS001')).toBeTruthy();
    expect(screen.getByRole('heading', { name: 'Fresher hiring test' })).toBeTruthy();
    expect(screen.getByText('Test duration: 90 minutes')).toBeTruthy();
    expect(screen.queryAllByRole('textbox')).toHaveLength(0);
    expect(screen.queryAllByRole('combobox')).toHaveLength(0);
  });

  it('SYS-4: Continue needs the declaration, records its version, then opens the system check', async () => {
    const { posts, user } = setup();
    const continueButton = await screen.findByRole('button', { name: 'Continue' });

    expect((continueButton as HTMLButtonElement).disabled).toBe(true);
    await user.click(screen.getByRole('checkbox', { name: /on my own/ }));
    expect((continueButton as HTMLButtonElement).disabled).toBe(false);
    await user.click(continueButton);

    expect(await screen.findByText('System check page')).toBeTruthy();
    expect(posts).toEqual([{ url: '/api/attempts/a1/declaration', body: { version: 'honesty-v1' } }]);
  });

  it('SYS-4: a changed declaration keeps the candidate on the page with a reload hint', async () => {
    const { user } = setup(409);

    await user.click(await screen.findByRole('checkbox', { name: /on my own/ }));
    await user.click(screen.getByRole('button', { name: 'Continue' }));

    expect(await screen.findByText(/declaration was updated/)).toBeTruthy();
    expect(screen.queryByText('System check page')).toBeNull();
  });
});
