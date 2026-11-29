import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { AuthRoute, LegacyAuthRedirect } from './AuthLayout';
import { LoginPage, SignUpPage } from './LoginPage';

function json(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

function renderAt(path: string, fetcher: (url: string, init?: RequestInit) => Promise<Response>) {
  document.cookie = 'XSRF-TOKEN=t';
  vi.stubGlobal('fetch', vi.fn(fetcher));
  const router = createMemoryRouter([
    {
      path: '/auth',
      element: <AuthRoute />,
      children: [{ path: 'login', element: <LoginPage /> }, { path: 'signup', element: <SignUpPage /> }],
    },
    { path: '/login', element: <LegacyAuthRedirect to="/auth/login" /> },
    { path: '/attempts/:id/check', element: <p>Check page</p> },
    { path: '/', element: <p>Home page</p> },
  ], { initialEntries: [path] });
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  );
  return userEvent.setup();
}

const signedOut = (providers: { google: boolean }) => async (url: string) =>
  url === '/api/me' ? json({ code: 'UNAUTHENTICATED' }, 401) : json({ password: true, ...providers });

describe('sign in and sign up', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('AUTH-9: Google is the only social option, shown only when configured, and keeps the page to return to', async () => {
    renderAt('/auth/login?next=%2Fattempts%2Fa1%2Fcheck', signedOut({ google: true }));
    const google = await screen.findByRole('link', { name: 'Continue with Google' });
    expect(google.getAttribute('href')).toBe('/api/auth/google/start?next=%2Fattempts%2Fa1%2Fcheck');
    expect(screen.queryByText(/LinkedIn|GitHub/)).toBeNull();
  });

  it('AUTH-9: without a Google client there is no Google button; a Google error code is explained', async () => {
    renderAt('/login?error=account_disabled', signedOut({ google: false }));
    expect(await screen.findByText(/This account is deactivated/)).toBeTruthy();
    expect(screen.queryByRole('link', { name: 'Continue with Google' })).toBeNull();
  });

  it('AUTH-8: switching to sign-up keeps next; sign-up validates, then creates the account and continues', async () => {
    const posts: { url: string; body: unknown }[] = [];
    let signedIn = false;
    const user = renderAt('/login?next=%2Fattempts%2Fa1%2Fcheck', async (url, init) => {
      if (init?.method === 'POST') {
        posts.push({ url, body: JSON.parse(String(init.body)) });
        signedIn = true;
        return json({ id: 'u1', email: 'asha@x.in', fullName: 'Asha Rao', role: 'STUDENT' }, 201);
      }
      if (url === '/api/me') {
        return signedIn ? json({ id: 'u1', email: 'asha@x.in', fullName: 'Asha Rao', role: 'STUDENT' }) : json({}, 401);
      }
      return json({ password: true, google: false });
    });

    const panel = (await screen.findByText('Welcome to')).closest('aside');
    await user.click(await screen.findByRole('link', { name: 'Sign up' }));
    expect(await screen.findByText('Create an ExamPlatform account', { exact: false })).toBeTruthy();
    // Only the form changed: the brand panel (and its running animation) is the very same element.
    expect(screen.getByText('Welcome to').closest('aside')).toBe(panel);
    const submit = screen.getByRole('button', { name: 'Sign up' }) as HTMLButtonElement;
    expect(submit.disabled).toBe(true);

    await user.type(screen.getByLabelText('Full Name'), 'Asha Rao');
    await user.type(screen.getByLabelText('Email'), 'not-an-email');
    await user.type(screen.getByLabelText('Your password'), 'short');
    await user.click(submit);
    expect(screen.getByText('Enter a valid email address.')).toBeTruthy();
    expect(screen.getByText('Use at least 12 characters.')).toBeTruthy();
    expect(posts).toHaveLength(0);

    await user.clear(screen.getByLabelText('Email'));
    await user.type(screen.getByLabelText('Email'), 'asha@x.in');
    await user.type(screen.getByLabelText('Your password'), '-long-enough');
    await user.click(submit);
    expect(await screen.findByText('Check page')).toBeTruthy();
    expect(posts).toEqual([{ url: '/api/auth/signup', body: { fullName: 'Asha Rao', email: 'asha@x.in', password: 'short-long-enough' } }]);
  });

  it('AUTH-8: an address that already has an account is reported on the email field', async () => {
    const user = renderAt('/auth/signup', async (url, init) => {
      if (init?.method === 'POST') {
        return json({ code: 'EMAIL_TAKEN', detail: 'An account with this email already exists. Sign in instead.' }, 409);
      }
      return url === '/api/me' ? json({}, 401) : json({ password: true, google: false });
    });
    await user.type(await screen.findByLabelText('Full Name'), 'Asha Rao');
    await user.type(screen.getByLabelText('Email'), 'asha@x.in');
    await user.type(screen.getByLabelText('Your password'), 'a-long-passphrase');
    await user.click(screen.getByRole('button', { name: 'Sign up' }));
    expect(await screen.findByText(/already exists/)).toBeTruthy();
  });
});
