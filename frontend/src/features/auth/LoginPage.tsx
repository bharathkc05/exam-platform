import { useState, type FormEvent } from 'react';
import { Navigate } from 'react-router';
import { Alert, Button, Card, Page } from '@/components/ui';
import { ApiError } from '@/lib/api/client';
import { useLogin, useMe } from './session';

export function LoginPage() {
  const me = useMe();
  const login = useLogin();
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');

  if (me.data) {
    return <Navigate to="/" replace />;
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
      <div className="mx-auto max-w-sm">
        <Card title="Sign in">
          <form onSubmit={submit} className="space-y-4">
            <label className="block text-sm font-medium text-slate-800">
              Email
              <input
                type="email"
                autoComplete="username"
                required
                value={email}
                onChange={(e) => setEmail(e.target.value)}
                className="mt-1 block w-full rounded-md border-slate-300 px-3 py-2 ring-1 ring-slate-300 focus:ring-2 focus:ring-indigo-600"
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
                className="mt-1 block w-full rounded-md px-3 py-2 ring-1 ring-slate-300 focus:ring-2 focus:ring-indigo-600"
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
