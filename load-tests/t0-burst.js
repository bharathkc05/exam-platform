// PRD F1 / NFR-2: all seeded candidates sign in and pass the System Check, then click Start within 60 s of T0.
// Start p95 ≤ 2 s and the first section fetch p95 ≤ 800 ms. Each candidate then saves a few answers and checks
// they were kept (NFR-3). A quick check (≈ 3 minutes after T0); autosave-steady.js is the full 30-minute run.
//
//   docker compose -f docker-compose.yml -f deploy/compose.loadtest.yml run --rm k6 run /scripts/t0-burst.js
import exec from 'k6/execution';
import { sleep } from 'k6';
import { prepare, save, sleepUntil, start, verify } from './lib/candidate.js';

const fixture = JSON.parse(open('./out/fixture.json'));
const T0 = Date.parse(fixture.t0);

export const options = {
  insecureSkipTLSVerify: true,
  scenarios: {
    candidates: {
      executor: 'per-vu-iterations', exec: 'candidate', vus: fixture.students.length, iterations: 1,
      maxDuration: `${Math.ceil((T0 - Date.now()) / 60_000) + 10}m`,
    },
  },
  thresholds: {
    'http_req_duration{name:start}': ['p(95)<2000'],
    'http_req_duration{name:section}': ['p(95)<800'],
    'http_req_duration{name:save}': ['p(95)<300'],
    lost_acked_saves: ['count==0'],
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
  const acked = {};
  for (let seq = 1; seq <= 3; seq++) {
    save(attemptId, items[seq % items.length], seq, acked);
    sleep(10);
  }
  verify(attemptId, acked);
}
