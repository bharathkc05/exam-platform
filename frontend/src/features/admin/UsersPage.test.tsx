import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { UsersPage } from './UsersPage';

function json(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

const VALID_ROW = { row: 2, name: 'Asha', email: 'asha@x.test', role: 'STUDENT', externalId: 'R1', cohortCodes: [] };

describe('UsersPage CSV import', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('USR-1: the file is validated first, problems are listed, and only the valid rows are imported on request', async () => {
    document.cookie = 'XSRF-TOKEN=t';
    const modes: string[] = [];
    vi.stubGlobal('fetch', vi.fn(async (url: string, init?: RequestInit) => {
      if (url === '/api/me') {
        return json({ id: 'admin', email: 'a@x', fullName: 'Admin', role: 'ADMIN' });
      }
      if (url.startsWith('/api/admin/users/import')) {
        const mode = new URL(url, 'http://h').searchParams.get('mode') ?? '';
        modes.push(mode);
        expect(init?.body).toBeInstanceOf(FormData);
        const report = { totalRows: 2, validRows: [VALID_ROW], issues: [{ row: 3, field: 'email', message: 'not a valid email' }] };
        return mode === 'validate'
          ? json({ report, committed: false, invites: [] })
          : json({ report, committed: true, invites: [{ row: 2, userId: 'u-1', email: 'asha@x.test', inviteUrl: 'https://exam.test/invite/abc', expiresAt: '2026-12-01T00:00:00Z' }] });
      }
      if (url.startsWith('/api/admin/users')) {
        return json({ items: [], nextCursor: null });
      }
      return json({});
    }));
    const router = createMemoryRouter([{ path: '/admin/users', element: <UsersPage /> }], { initialEntries: ['/admin/users'] });
    render(
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <RouterProvider router={router} />
      </QueryClientProvider>,
    );
    const user = userEvent.setup();

    await user.click(await screen.findByRole('button', { name: 'Import CSV' }));
    await user.upload(screen.getByLabelText('CSV file'), new File(['name,email\n'], 'users.csv', { type: 'text/csv' }));
    await user.click(screen.getByRole('button', { name: 'Check file' }));

    expect(await screen.findByText(/1 problem in 2 rows/)).toBeTruthy();
    expect(screen.getByText(/not a valid email/)).toBeTruthy();
    expect(screen.queryByRole('button', { name: /Import 2 users/ })).toBeNull();

    await user.click(screen.getByRole('button', { name: 'Import 1 valid rows' }));
    expect(await screen.findByText(/Imported 1 users/)).toBeTruthy();
    expect(screen.getByText('https://exam.test/invite/abc')).toBeTruthy();
    expect(modes).toEqual(['validate', 'commitValid']);
  });
});
