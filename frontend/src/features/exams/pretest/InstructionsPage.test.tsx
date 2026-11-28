import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { InstructionsPage } from './InstructionsPage';
import { instructionItems } from './usePreTest';

function json(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

const EXAM = {
  attemptId: 'a1', examId: 'e1', title: 'Fresher hiring test', instructions: null, examStatus: 'OPEN',
  attemptStatus: 'NOT_STARTED', entryOpensAt: '2026-11-17T12:00:00Z', entryClosesAt: '2026-11-17T14:00:00Z',
  hardCloseAt: '2026-11-17T16:00:00Z', durationMinutes: 90, effectiveDurationMinutes: 90, accessCodeRequired: false,
  requirements: [], spotlight: true, accessibilityMode: false,
};

function setup(sections: { ordinal: number; title: string; questions: number }[]) {
  vi.stubGlobal('fetch', vi.fn(async (url: string) => {
    if (url === '/api/me') {
      return json({ id: 'u1', email: 'a@x', fullName: 'Asha', role: 'STUDENT' });
    }
    if (url === '/api/me/exams') {
      return json([EXAM]);
    }
    return json({
      attemptId: 'a1', examTitle: 'Fresher hiring test', state: 'NOT_STARTED', examOwnerContact: 'exams@x',
      declaration: { version: 'honesty-v1', text: 'x' },
      instructions: '1. Use a calculator only if allowed.\n\n- Keep your ID card ready.', sections,
    });
  }));
  const router = createMemoryRouter([
    { path: '/attempts/:attemptId/instructions', element: <InstructionsPage /> },
    { path: '/attempts/:attemptId/details', element: <p>Details page</p> },
  ], { initialEntries: ['/attempts/a1/instructions'] });
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  );
  return userEvent.setup();
}

describe('InstructionsPage', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('SYS-5: numbered rules, then the section table with question counts that collapses from its header', async () => {
    const user = setup([{ ordinal: 0, title: 'Aptitude', questions: 5 }, { ordinal: 1, title: 'Databases', questions: 2 }]);

    const items = (await screen.findByRole('list')).querySelectorAll('li');
    expect([...items].map((li) => li.textContent)).toEqual([
      expect.stringMatching(/^This is a timed test/),
      'Please ensure you have a stable internet connection.',
      'Use a calculator only if allowed.',
      'Keep your ID card ready.',
    ]);
    const rows = screen.getAllByRole('row').map((row) => row.textContent);
    expect(rows).toEqual(['No.SectionQuestions', '1Aptitude5', '2Databases2']);

    const toggle = screen.getByRole('button', { name: 'Section Details' });
    expect(toggle.getAttribute('aria-expanded')).toBe('true');
    await user.click(toggle);
    expect(toggle.getAttribute('aria-expanded')).toBe('false');
    expect(screen.queryByRole('table')).toBeNull();
  });

  it('SYS-5: before the paper exists the table explains when it appears; Continue opens the details step', async () => {
    const user = setup([]);

    expect(await screen.findByText(/appears here once your question paper is ready/)).toBeTruthy();
    expect(screen.getByRole('img', { name: 'Step 1 of 3' }).querySelectorAll('[data-filled="true"]')).toHaveLength(1);
    await user.click(screen.getByRole('button', { name: 'Continue' }));
    expect(await screen.findByText('Details page')).toBeTruthy();
  });

  it('SYS-5: typed numbering and bullets are not doubled in the list', () => {
    expect(instructionItems('1) One\n2. Two\n* Three\n\n• Four\nFive')).toEqual(['One', 'Two', 'Three', 'Four', 'Five']);
    expect(instructionItems(null)).toEqual([]);
  });
});
