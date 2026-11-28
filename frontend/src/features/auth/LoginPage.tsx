import { useState, type FormEvent } from 'react';
import { Navigate, useSearchParams } from 'react-router';
import { Alert, Button, Card, Page } from '@/components/ui';
import { ApiError } from '@/lib/api/client';
import { safeNext } from './redirect';
import { useLogin, useMe } from './session';

export function LoginPage() {
  const me = useMe();
  const login = useLogin();
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [params] = useSearchParams();

  if (me.data) {
    // Back to the page that asked for the sign-in, e.g. a test's System Check link.
    return <Navigate to={safeNext(params.get('next'))} replace />;
  }

  const submit = (event: FormEvent) => {
    event.preventDefault();
    login.mutate({ email, password });
  };

  const error = login.error instanceof ApiError
    ? login.error.code === 'INVALID_CREDENTIALS' ? 'Email or password is incorrect.' : login.error.message
    : login.error ? 'Could not sign in. Check your connection.' : null;

  return (
    <Page>
      <div className="mx-auto mt-8 max-w-sm">
        <h1 className="mb-6 text-center text-2xl font-bold text-slate-900">Sign in to your tests</h1>
        <Card>
          <form onSubmit={submit} className="space-y-4">
            <label className="block text-sm font-medium text-slate-800">
              Email
              <input
                type="email"
                autoComplete="username"
                required
                value={email}
                onChange={(e) => setEmail(e.target.value)}
                className="mt-1 block w-full rounded border border-slate-300 px-3 py-2 focus:border-emerald-500 focus:outline-none focus:ring-2 focus:ring-emerald-200"
              />
            </label>
            <label className="block text-sm font-medium text-slate-800">
              Password
              <input
                type="password"
                autoComplete="current-password"
                required
                value={password}
                onChange={(e) => setPassword(e.target.value)}
                className="mt-1 block w-full rounded border border-slate-300 px-3 py-2 focus:border-emerald-500 focus:outline-none focus:ring-2 focus:ring-emerald-200"
              />
            </label>
            {error ? <Alert>{error}</Alert> : null}
            <Button type="submit" className="w-full" disabled={login.isPending}>
              {login.isPending ? 'Signing in…' : 'Sign in'}
            </Button>
          </form>
        </Card>
      </div>
    </Page>
  );
}
