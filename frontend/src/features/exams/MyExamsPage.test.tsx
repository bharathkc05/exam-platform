import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen } from '@testing-library/react';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { MyExamsPage } from './MyExamsPage';

function json(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

const iso = (minutes: number) => new Date(Date.now() + minutes * 60_000).toISOString();
const exam = (over: object) => ({
  examId: 'e', instructions: null, examStatus: 'OPEN', attemptStatus: 'NOT_STARTED', hardCloseAt: iso(600),
  durationMinutes: 60, effectiveDurationMinutes: 60, accessCodeRequired: false, requirements: ['LOCKDOWN'],
  spotlight: false, accessibilityMode: false, ...over,
});

describe('MyExamsPage', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('§6.1: upcoming tests are cards with duration and the next step; a closed, unstarted test is listed as missed', async () => {
    vi.stubGlobal('fetch', vi.fn(async (url: string) => {
      if (url === '/api/me') {
        return json({ id: 'u1', email: 'a@x', fullName: 'Asha Rao', role: 'STUDENT' });
      }
      return json([
        exam({ attemptId: 'a1', title: 'Aptitude', entryOpensAt: iso(30), entryClosesAt: iso(45) }),
        exam({ attemptId: 'a2', title: 'Later test', entryOpensAt: iso(600), entryClosesAt: iso(615) }),
        exam({ attemptId: 'a3', title: 'Old test', entryOpensAt: iso(-120), entryClosesAt: iso(-100) }),
      ]);
    }));
    const router = createMemoryRouter([{ path: '/', element: <MyExamsPage /> }], { initialEntries: ['/'] });
    render(
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <RouterProvider router={router} />
      </QueryClientProvider>,
    );

    expect(await screen.findByText('2 upcoming')).toBeTruthy();
    expect(screen.getByRole('link', { name: 'Get ready' }).getAttribute('href')).toBe('/attempts/a1/instructions');
    expect(screen.getAllByText('60 mins')).toHaveLength(2);
    expect(screen.getByText('Locked')).toBeTruthy(); // the later test: check not open yet
    expect(screen.getByText('Missed')).toBeTruthy();
    expect(screen.getByText('Old test')).toBeTruthy();
  });
});
