// P1 acceptance 14 / NFR-1 / NFR-2: all seeded candidates (300) sign in and pass the System Check before T0, start
// within 60 s of T0 (F1), then autosave every 10 s with STOMP heartbeats for STEADY_MINUTES (default 30). One admin
// extends random attempts every 20 s, so the proctor-push latency across both app instances is measured (P1
// acceptance 18). At the end every candidate checks that each acknowledged save is on the server (NFR-3).
//
//   docker compose -f docker-compose.yml -f deploy/compose.loadtest.yml run --rm k6 run /scripts/autosave-steady.js
import exec from 'k6/execution';
import { sleep } from 'k6';
import { json, login, get, post, refresh } from './lib/client.js';
import { prepare, sleepUntil, start, steadyState, verify } from './lib/candidate.js';

const fixture = JSON.parse(open('./out/fixture.json'));
const STEADY_MINUTES = Number(__ENV.STEADY_MINUTES || 30);
const SAVE_EVERY_MS = Number(__ENV.SAVE_EVERY_MS || 10_000);
const CHAOS = __ENV.CHAOS === '1';
const T0 = Date.parse(fixture.t0);
const END = T0 + 60_000 + STEADY_MINUTES * 60_000;
const maxDuration = `${Math.ceil((END - Date.now()) / 60_000) + 10}m`;

export const options = {
  insecureSkipTLSVerify: true,
  scenarios: {
    candidates: { executor: 'per-vu-iterations', exec: 'candidate', vus: fixture.students.length, iterations: 1, maxDuration },
    proctor: { executor: 'per-vu-iterations', exec: 'proctor', vus: 1, iterations: 1, maxDuration },
  },
  thresholds: {
    'http_req_duration{name:save}': ['p(95)<300'],
    'http_req_duration{name:start}': ['p(95)<2000'],
    'http_req_duration{name:section}': ['p(95)<800'],
    // NFR-2 is a steady-state target. Under chaos, pushes issued while Kafka is down wait for the broker (outbox), and
    // the candidate's deadline still arrives within 15 s through the heartbeat ack; only the bulk must stay fast.
    proctor_push_ms: CHAOS ? ['p(90)<2000'] : ['p(95)<2000'],
    // The proctor starts at T0 + 3 min; on runs long enough for it, pushes must actually have been measured.
    proctor_push_samples: STEADY_MINUTES >= 5 ? ['count>0'] : ['count>=0'],
    lost_acked_saves: ['count==0'],
    // Under chaos some saves fail and are retried by the browser buffer; without chaos none may fail.
    save_errors: CHAOS ? ['count>=0'] : ['count==0'],
    start_errors: ['count==0'],
  },
};

export function candidate() {
  const student = fixture.students[exec.scenario.iterationInTest];
  const attemptId = prepare(student, fixture.examId);
  if (!attemptId) {
    return;
  }
  sleepUntil(T0 + Math.random() * 60_000);
  const items = start(attemptId);
  if (!items || items.length === 0) {
    return;
  }
  steadyState(attemptId, items, END, SAVE_EVERY_MS, (acked) => verify(attemptId, acked));
}

export function proctor() {
  login(__ENV.ADMIN_EMAIL, __ENV.ADMIN_PASSWORD);
  sleepUntil(T0 + 3 * 60_000);
  const attempts = (json(get(`/api/exams/${fixture.examId}/candidates`, { name: 'candidates' })) || [])
    .map((c) => c.attemptId).filter(Boolean);
  let refreshedAt = 0;
  while (Date.now() < END - 60_000 && attempts.length > 0) {
    // Like the browser's session keeper: renew the 15-minute access token every 10 minutes.
    if (Date.now() - refreshedAt > 10 * 60_000 && refresh().status === 204) {
      refreshedAt = Date.now();
    }
    const attemptId = attempts[Math.floor(Math.random() * attempts.length)];
    const extend = () => post(`/api/proctor/attempts/${attemptId}/extend`, { minutes: 1, reason: 'load test' }, { name: 'extend' },
      { 'Idempotency-Key': `k6-${Date.now()}-${Math.floor(Math.random() * 1e9)}` });
    if (extend().status === 401 && refresh().status === 204) {
      refreshedAt = Date.now();
      extend();
    }
    sleep(20);
  }
}
