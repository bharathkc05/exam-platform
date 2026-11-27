import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { PayloadEditor } from './PayloadEditor';
import { QuestionEditorPage } from './QuestionEditorPage';
import type { Payload } from './model';

const BANK = { id: 'bank-1', name: 'Java basics', description: null, ownerId: 'me', createdAt: '2026-11-01T00:00:00Z' };

function json(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

function renderEditor(fetchImpl: (url: string, init?: RequestInit) => Response) {
  document.cookie = 'XSRF-TOKEN=t';
  const calls: { url: string; init?: RequestInit }[] = [];
  vi.stubGlobal('fetch', vi.fn(async (url: string, init?: RequestInit) => {
    calls.push({ url, init });
    if (url === '/api/me') {
      return json({ id: 'me', email: 'e@x', fullName: 'Examiner', role: 'EXAMINER' });
    }
    if (url === '/api/banks/bank-1') {
      return json(BANK);
    }
    return fetchImpl(url, init);
  }));
  const router = createMemoryRouter([
    { path: '/author/questions/new', element: <QuestionEditorPage /> },
    { path: '/author/questions/:questionId', element: <p>saved page</p> },
  ], { initialEntries: ['/author/questions/new?bank=bank-1'] });
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  );
  return calls;
}

describe('QuestionEditorPage', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('QB-1/QB-4: a new MCQ is saved as a draft with its options and correct answer, then opens the saved version', async () => {
    const user = userEvent.setup();
    const calls = renderEditor((url, init) => {
      if (url === '/api/banks/bank-1/questions' && init?.method === 'POST') {
        return json({ id: 'q-1', lineageId: 'l-1', versionNo: 1, bankId: 'bank-1', status: 'DRAFT' }, 201);
      }
      return json({});
    });

    await user.type(await screen.findByLabelText('Question text'), 'Which is a primitive type?');
    await user.type(screen.getByLabelText('Option 1'), 'int');
    await user.type(screen.getByLabelText('Option 2'), 'String');
    await user.type(screen.getByLabelText('Option 3'), 'List');
    await user.type(screen.getByLabelText('Option 4'), 'Object');
    await user.type(screen.getByLabelText('Tags'), 'java, types');
    await user.click(screen.getByRole('button', { name: 'Save draft' }));

    await screen.findByText('saved page');
    const post = calls.find((c) => c.url === '/api/banks/bank-1/questions');
    const body = JSON.parse(String(post?.init?.body)) as { stem: string; tags: string[]; payload: Payload };
    expect(body.stem).toBe('Which is a primitive type?');
    expect(body.tags).toEqual(['java', 'types']);
    expect(body.payload).toMatchObject({ kind: 'MCQ', mode: 'SINGLE' });
    expect(body.payload.kind === 'MCQ' && body.payload.options.map((o) => [o.text, o.correct])).toEqual([
      ['int', true], ['String', false], ['List', false], ['Object', false]]);
  });

  it('QB-3: server validation errors are shown next to the field they belong to', async () => {
    const user = userEvent.setup();
    renderEditor(() => json({
      code: 'VALIDATION_FAILED', detail: 'Question is invalid',
      errors: [{ field: 'payload.options[1].text', message: 'Options must be distinct' }],
    }, 400));

    await user.type(await screen.findByLabelText('Question text'), 'Q');
    for (const n of [1, 2, 3, 4]) {
      await user.type(screen.getByLabelText(`Option ${n}`), 'same');
    }
    await user.click(screen.getByRole('button', { name: 'Save draft' }));

    expect(await screen.findByText('Options must be distinct')).toBeTruthy();
  });

  it('QB-3: obvious mistakes are caught before calling the server', async () => {
    const user = userEvent.setup();
    const calls = renderEditor(() => json({}));
    await user.click(await screen.findByRole('button', { name: 'Save draft' }));
    expect(await screen.findByText('Write the question text.')).toBeTruthy();
    expect(calls.some((c) => c.url.endsWith('/questions'))).toBe(false);
  });
});

describe('PayloadEditor', () => {
  it('QB-2: single-answer options act as one choice; at least two options always remain', async () => {
    const user = userEvent.setup();
    let payload: Payload = { kind: 'MCQ', mode: 'SINGLE', options: [
      { id: 'a', text: 'A', correct: true }, { id: 'b', text: 'B', correct: false }] };
    const onChange = vi.fn((next: Payload) => { payload = next; });
    render(<PayloadEditor payload={payload} onChange={onChange} readOnly={false} errorFor={() => null} />);

    await user.click(screen.getByLabelText('Option 2 is correct'));
    expect(payload.kind === 'MCQ' && payload.options.map((o) => o.correct)).toEqual([false, true]);
    expect(screen.getByLabelText('Remove option 1').matches(':disabled')).toBe(true);
  });

  it('QB-2: fill-in-the-blank takes one accepted answer per line', async () => {
    const onChange = vi.fn();
    render(<PayloadEditor payload={{ kind: 'FILL_BLANK', blanks: [{ accepted: [], mode: 'EXACT', trimWhitespace: true, collapseWhitespace: true }] }}
      onChange={onChange} readOnly={false} errorFor={() => null} />);
    await userEvent.setup().type(screen.getByLabelText('Accepted answers'), 'Paris');
    await waitFor(() => expect(onChange).toHaveBeenLastCalledWith({
      kind: 'FILL_BLANK', blanks: [{ accepted: ['s'], mode: 'EXACT', trimWhitespace: true, collapseWhitespace: true }] }));
  });
});
