import { loginUrl, safeNext } from './redirect';

describe('sign-in redirect', () => {
  it('AUTH-2: after signing in the user returns to the page they opened', () => {
    expect(loginUrl('/attempts/a1/check', '')).toBe('/auth/login?next=%2Fattempts%2Fa1%2Fcheck');
    expect(loginUrl('/', '')).toBe('/auth/login');
    expect(safeNext('/attempts/a1/check')).toBe('/attempts/a1/check');
    expect(safeNext(null)).toBe('/');
  });

  it('NFR-6: only same-site paths are followed (no open redirect)', () => {
    for (const bad of ['https://evil.example', '//evil.example', '/\\evil.example', 'javascript:alert(1)', '/login?next=/x', '/auth/signup']) {
      expect(safeNext(bad)).toBe('/');
    }
  });
});
