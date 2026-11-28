/**
 * Where to go after signing in: the page that asked for the sign-in (`/login?next=...`). Only a path on this site is
 * accepted, so the parameter cannot send someone to another origin (open redirect): it must start with a single "/".
 */
export function safeNext(next: string | null): string {
  if (!next || !next.startsWith('/') || next.startsWith('//') || next.startsWith('/\\') || next.startsWith('/login')) {
    return '/';
  }
  return next;
}

/** The login URL for the current page. */
export function loginUrl(pathname: string, search: string): string {
  const here = `${pathname}${search}`;
  return here === '/' ? '/login' : `/login?next=${encodeURIComponent(here)}`;
}
