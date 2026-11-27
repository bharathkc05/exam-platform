// Shared k6 client for the exam platform (PRD NFR-1/NFR-2, ARCHITECTURE §6.1-6.4).
// Cookie auth exactly like the browser: HttpOnly access/refresh cookies in the VU's jar, double-submit CSRF
// (XSRF-TOKEN cookie echoed in X-CSRF-Token), a desktop Chrome User-Agent (the System Check rejects others).
import http from 'k6/http';
import { sleep } from 'k6';

export const BASE = __ENV.BASE_URL || 'https://exam.localhost';
export const ORIGIN = __ENV.ORIGIN || BASE;
export const CHROME =
  'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36';

function csrf() {
  const cookies = http.cookieJar().cookiesForURL(BASE);
  return cookies['XSRF-TOKEN'] ? cookies['XSRF-TOKEN'][0] : '';
}

function headers(extra) {
  return Object.assign({ 'Content-Type': 'application/json', 'User-Agent': CHROME, Origin: ORIGIN, 'X-CSRF-Token': csrf() }, extra || {});
}

export function get(path, tags) {
  return http.get(`${BASE}${path}`, { headers: headers(), tags: tags || { name: path } });
}

export function post(path, body, tags, extra) {
  return http.post(`${BASE}${path}`, body === undefined ? null : JSON.stringify(body), { headers: headers(extra), tags: tags || { name: path } });
}

export function put(path, body, tags) {
  return http.put(`${BASE}${path}`, JSON.stringify(body), { headers: headers(), tags: tags || { name: path } });
}

export function postMultipart(path, fields, tags) {
  return http.post(`${BASE}${path}`, fields, {
    headers: { 'User-Agent': CHROME, Origin: ORIGIN, 'X-CSRF-Token': csrf() }, tags: tags || { name: path },
  });
}

/** Fetches a CSRF cookie (GET /api/auth/csrf) so the next state-changing request carries the token. */
export function primeCsrf() {
  http.get(`${BASE}/api/auth/csrf`, { headers: { 'User-Agent': CHROME }, tags: { name: '/api/auth/csrf' } });
}

/**
 * Retries a request on 429 honouring Retry-After (plus jitter, so throttled clients do not retry in lockstep), as a
 * well-behaved client does (ARCHITECTURE §6.4), until {@code budgetMs} has passed.
 * @returns the last response
 */
export function withRetry(send, budgetMs = 10 * 60_000) {
  const until = Date.now() + budgetMs;
  let res = send();
  while (res.status === 429 && Date.now() < until) {
    const wait = Number(res.headers['Retry-After'] || 2);
    sleep(Math.min(Math.max(wait, 1), 30) + Math.random() * 2);
    res = send();
  }
  return res;
}

/** ARCHITECTURE §6.4.3: rotates the refresh token and sets fresh access cookies. */
export function refresh() {
  return post('/api/auth/refresh', undefined, { name: '/api/auth/refresh' });
}

export function login(email, password) {
  primeCsrf();
  return withRetry(() => post('/api/auth/login', { email, password }, { name: '/api/auth/login' }));
}

export function json(res) {
  try {
    return res.json();
  } catch (e) {
    return null;
  }
}

export function cookieHeader() {
  const cookies = http.cookieJar().cookiesForURL(BASE);
  return Object.keys(cookies).map((k) => `${k}=${cookies[k][0]}`).join('; ');
}

/** Measurements that pass every step of a LOCKDOWN-only System Check (PRD §5.6). */
export function goodCheck() {
  return {
    clientSteps: { BROWSER: true, NETWORK: true, CLOCK: true, DISPLAYS: true, WEBCAM: true, SCREEN_SHARE: true, BASELINE: true, FULLSCREEN: true },
    bandwidthKbps: 25000, rttMs: 40, clockOffsetMs: -120, extendedDisplay: false, videoWidth: 1280, videoHeight: 720,
    displaySurface: 'monitor', fullscreen: true, os: 'Windows 11',
  };
}
