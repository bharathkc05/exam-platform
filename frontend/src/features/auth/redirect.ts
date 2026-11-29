/**
 * Where to go after signing in: the page that asked for the sign-in (`/login?next=...`). Only a path on this site is
 * accepted, so the parameter cannot send someone to another origin (open redirect): it must start with a single "/".
 */
export function safeNext(next: string | null): string {
  if (!next || !next.startsWith('/') || next.startsWith('//') || next.startsWith('/\\') || next.startsWith('/login')
    || next.startsWith('/signup') || next.startsWith('/auth')) {
    return '/';
  }
  return next;
}

/** Sign-in and sign-up share one layout route, so switching between them keeps the brand panel (and its animation). */
export const AUTH_LOGIN = '/auth/login';
export const AUTH_SIGNUP = '/auth/signup';

/** The login URL for the current page. */
export function loginUrl(pathname: string, search: string): string {
  const here = `${pathname}${search}`;
  return here === '/' ? AUTH_LOGIN : `${AUTH_LOGIN}?next=${encodeURIComponent(here)}`;
}
