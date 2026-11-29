import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { contactError, localDigits, ProfilePage } from './ProfilePage';

function json(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

const ME = {
  id: 'u1', email: 'asha@x.in', fullName: 'Asha Rao', role: 'STUDENT', externalId: 'R-17',
  gender: null, genderSelfDescribed: null, contactNumber: null, college: null, googleLinked: false, hasPassword: true,
};

describe('ProfilePage', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('USR-6: contact numbers are ten digits starting with 6-9; empty is allowed', () => {
    expect(contactError('')).toBeNull();
    expect(contactError('9876543210')).toBeNull();
    expect(contactError('98765')).toMatch(/10-digit/);
    expect(contactError('5876543210')).toMatch(/start with 6/);
    expect(localDigits('+919876543210')).toBe('9876543210');
  });

  it('USR-6: account fields are read-only; gender, contact and college save and confirm', async () => {
    document.cookie = 'XSRF-TOKEN=t';
    const puts: unknown[] = [];
    vi.stubGlobal('fetch', vi.fn(async (_url: string, init?: RequestInit) => {
      if (init?.method === 'PUT') {
        const body = JSON.parse(String(init.body)) as Record<string, unknown>;
        puts.push(body);
        return json({ ...ME, ...body });
      }
      return json(ME);
    }));
    const router = createMemoryRouter([{ path: '/me/profile', element: <ProfilePage /> }], { initialEntries: ['/me/profile'] });
    render(
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <RouterProvider router={router} />
      </QueryClientProvider>,
    );
    const user = userEvent.setup();

    expect(await screen.findByText('R-17')).toBeTruthy();
    expect(screen.queryByRole('textbox', { name: /Full name/ })).toBeNull();
    const save = screen.getByRole('button', { name: 'Save changes' }) as HTMLButtonElement;
    expect(save.disabled).toBe(true);

    await user.selectOptions(screen.getByLabelText('Gender'), 'SELF_DESCRIBED');
    await user.type(screen.getByLabelText('Contact number', { exact: false }), '98765-4321');
    await user.click(save);
    expect(screen.getByText('Describe your gender, or pick another option.')).toBeTruthy();
    expect(screen.getByText('Enter the 10-digit mobile number.')).toBeTruthy();
    expect(puts).toHaveLength(0);

    await user.type(screen.getByLabelText('Your gender', { exact: false }), 'Agender');
    await user.type(screen.getByLabelText('Contact number', { exact: false }), '1');
    await user.type(screen.getByLabelText('College', { exact: false }), 'Anna University');
    await user.click(save);

    expect(await screen.findByText('Saved')).toBeTruthy();
    expect(puts).toEqual([{ gender: 'SELF_DESCRIBED', genderSelfDescribed: 'Agender', contactNumber: '+919876543211', college: 'Anna University' }]);
  });
});
