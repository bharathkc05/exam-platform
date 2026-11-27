import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { CaseDetailPage } from './CaseDetailPage';

function json(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

const DETAIL = {
  summary: {
    caseId: 'c-1', attemptId: 'a-1', examId: 'e-1', examTitle: 'Java midterm', candidateName: 'Asha', candidateExternalId: 'R1',
    status: 'IN_REVIEW', band: 'HIGH', flagCount: 1, score: 40, submittedAt: '2026-11-20T10:00:00Z', claimedBy: 'proctor-1',
    escalated: false, outcome: null,
  },
  attemptState: 'SUBMITTED', resolvedAt: null, outcomeNote: null,
  flags: [{ id: 'f-1', code: 'TAB_SWITCH', severity: 'MEDIUM', weight: 10, source: 'CLIENT', clientTime: null, receivedAt: '2026-11-20T09:30:00Z',
    durationMs: 12000, occurrences: 3, details: {}, evidenceMissing: false, dismissed: false, dismissedReason: null }],
  notes: [],
};

describe('CaseDetailPage', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('REV-5/FLG-4: a proctor can only recommend invalidation, and the outcome needs a note', async () => {
    document.cookie = 'XSRF-TOKEN=t';
    const posted: unknown[] = [];
    vi.stubGlobal('fetch', vi.fn(async (url: string, init?: RequestInit) => {
      if (url === '/api/me') {
        return json({ id: 'proctor-1', email: 'p@x', fullName: 'Proctor', role: 'PROCTOR' });
      }
      if (url === '/api/review/attempts/a-1/evidence') {
        return json([]);
      }
      if (url === '/api/review/cases/c-1/resolve') {
        posted.push(JSON.parse(String(init?.body)));
        return json(DETAIL);
      }
      return json(DETAIL);
    }));
    const router = createMemoryRouter([{ path: '/review/cases/:caseId', element: <CaseDetailPage /> }], { initialEntries: ['/review/cases/c-1'] });
    render(
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <RouterProvider router={router} />
      </QueryClientProvider>,
    );
    const user = userEvent.setup();

    expect(await screen.findByText('tab switch')).toBeTruthy();
    await user.click(await screen.findByRole('button', { name: 'Record outcome' }));
    await user.click(screen.getByRole('radio', { name: /Recommend invalidation/ }));
    const confirm = screen.getByRole('button', { name: 'Confirm' });
    expect((confirm as HTMLButtonElement).disabled).toBe(true);

    await user.type(screen.getByLabelText('Note'), 'Repeated tab switching during section 2');
    await user.click(confirm);

    await vi.waitFor(() => expect(posted).toEqual([{ outcome: 'INVALIDATED', note: 'Repeated tab switching during section 2' }]));
  });
});
