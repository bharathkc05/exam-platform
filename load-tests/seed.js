// Seeds one load-test exam through the public APIs only (no SQL): an examiner, a cohort of N students who accept
// their invites, a published bank, a 3-section paper with POOL items, and a published LOCKDOWN exam whose entry
// opens LEAD_MINUTES from now (snapshots are pre-generated 10 minutes before T0, PRD F1).
//
//   docker compose -f docker-compose.yml -f deploy/compose.loadtest.yml run --rm k6 run /scripts/seed.js
//
// Writes /scripts/out/fixture.json, which t0-burst.js and autosave-steady.js read.
import http from 'k6/http';
import { check, fail } from 'k6';
import { BASE, get, json, login, post, postMultipart, withRetry } from './lib/client.js';

const STUDENTS = Number(__ENV.STUDENTS || 300);
const LEAD_MINUTES = Number(__ENV.LEAD_MINUTES || 12);
const DURATION_MINUTES = Number(__ENV.EXAM_MINUTES || 45);
const PASSWORD = __ENV.STUDENT_PASSWORD || 'Load-Test-Pass-2026!';
// Proctoring capabilities of the seeded exam, comma-separated (e.g. LOCKDOWN,WEBCAM_REQUIRED for a System Check run).
const CAPABILITIES = (__ENV.CAPABILITIES || 'LOCKDOWN').split(',').map((c) => c.trim()).filter(Boolean);
const ADMIN_EMAIL = __ENV.ADMIN_EMAIL;
const ADMIN_PASSWORD = __ENV.ADMIN_PASSWORD;

export const options = {
  insecureSkipTLSVerify: true,
  setupTimeout: '30m',
  vus: 1,
  iterations: 1,
};

function ok(res, what, status = 200) {
  if (res.status !== status && !(status === 200 && res.status === 201)) {
    fail(`${what}: HTTP ${res.status} ${String(res.body).slice(0, 300)}`);
  }
  return json(res);
}

function acceptInvite(url) {
  const token = url.split('#token=')[1];
  const res = withRetry(() => post('/api/auth/invite/accept', { token, password: PASSWORD }, { name: 'invite-accept' }));
  ok(res, 'accept invite', 204);
}

export function setup() {
  if (!ADMIN_EMAIL || !ADMIN_PASSWORD) {
    fail('ADMIN_EMAIL and ADMIN_PASSWORD are required (the bootstrap admin from .env)');
  }
  const run = Date.now().toString(36);
  const jar = http.cookieJar();

  ok(login(ADMIN_EMAIL, ADMIN_PASSWORD), 'admin login');
  const cohortCode = `LT-${run}`.toUpperCase();
  const cohort = ok(post('/api/admin/cohorts', { code: cohortCode, name: `Load test ${run}` }), 'create cohort', 201);

  const examinerEmail = `load.examiner.${run}@example.test`;
  const examiner = ok(post('/api/admin/users', {
    email: examinerEmail, fullName: `Load Examiner ${run}`, role: 'EXAMINER', externalId: null, cohortCodes: [],
  }), 'create examiner', 201);

  const rows = ['name,email,role,externalId,cohortCodes'];
  const students = [];
  for (let i = 0; i < STUDENTS; i++) {
    const email = `load.${run}.${i}@example.test`;
    rows.push(`Load Student ${i},${email},STUDENT,LT${run}${i},${cohortCode}`);
    students.push({ email, password: PASSWORD });
  }
  const imported = ok(postMultipart('/api/admin/users/import?mode=commit',
    { file: http.file(rows.join('\n'), 'students.csv', 'text/csv') }), 'import students');
  check(imported, { 'all students imported': (r) => r.committed && r.invites.length === STUDENTS });

  acceptInvite(examiner.invite.url);
  imported.invites.forEach((invite) => acceptInvite(invite.inviteUrl));

  jar.clear(BASE);
  ok(login(examinerEmail, PASSWORD), 'examiner login');
  const bank = ok(post('/api/banks', { name: `Load bank ${run}` }), 'create bank', 201);
  const publish = (question) => {
    const created = ok(post(`/api/banks/${bank.id}/questions`, question, { name: 'create question' }), 'create question', 201);
    ok(post(`/api/questions/${created.id}/publish`, undefined, { name: 'publish question' }), 'publish question');
    return created.id;
  };
  const fixed = [];
  for (let i = 0; i < 15; i++) {
    fixed.push(publish({ stem: `Fixed ${i}: is this statement true?`, difficulty: 'EASY', tags: ['fixed'], defaultMarks: 1,
      payload: { kind: 'TRUE_FALSE', correct: i % 2 === 0 } }));
  }
  for (let i = 0; i < 30; i++) {
    publish({ stem: `Pool question ${i}`, difficulty: 'MEDIUM', tags: [i < 20 ? 'pool-a' : 'pool-b'], defaultMarks: 2,
      payload: { kind: 'MCQ', mode: 'SINGLE', options: [
        { text: `right ${i}`, correct: true }, { text: `wrong ${i}`, correct: false },
        { text: `other ${i}`, correct: false }, { text: `none ${i}`, correct: false }] } });
  }
  const paper = ok(post('/api/papers', { title: `Load paper ${run}`, sections: [
    { title: 'Warm-up', shuffleItems: true, items: fixed.map((id) => ({ selection: { kind: 'FIXED', questionId: id }, marks: 1 })) },
    { title: 'Core', shuffleItems: true, items: [{ selection: { kind: 'POOL', bankId: bank.id, tagsAll: ['pool-a'], count: 10 }, marks: 2 }] },
    { title: 'Extra', shuffleItems: true, items: [{ selection: { kind: 'POOL', bankId: bank.id, tagsAll: ['pool-b'], count: 5 }, marks: 2 }] },
  ] }), 'create paper', 201);

  const t0 = new Date(Date.now() + LEAD_MINUTES * 60_000);
  t0.setUTCSeconds(0, 0);
  const iso = (offsetMinutes) => new Date(t0.getTime() + offsetMinutes * 60_000).toISOString();
  const exam = ok(post('/api/exams', {
    title: `Load test ${run}`, paperId: paper.id, cohortIds: [cohort.id], candidateIds: [],
    entryOpensAt: t0.toISOString(), entryClosesAt: iso(15), hardCloseAt: iso(DURATION_MINUTES + 60),
    durationMinutes: DURATION_MINUTES, preset: 'NONE', capabilities: CAPABILITIES, snapshotLeadMinutes: 10,
    resultReleaseMode: 'MANUAL', resultVisibility: 'SCORE_ONLY',
  }), 'create exam', 201);
  ok(post(`/api/exams/${exam.id}/publish`), 'publish exam');
  const published = ok(get(`/api/exams/${exam.id}`), 'read exam');
  check(published, { 'exam scheduled': (e) => e.status === 'SCHEDULED' });

  return { run, examId: exam.id, t0: t0.toISOString(), durationMinutes: DURATION_MINUTES, students };
}

export default function () {}

export function handleSummary(data) {
  const fixture = data.setup_data;
  return {
    stdout: fixture ? `Seeded exam ${fixture.examId}: ${fixture.students.length} students, T0 ${fixture.t0}\n` : 'Seeding failed\n',
    '/scripts/out/fixture.json': JSON.stringify(fixture || {}, null, 2),
  };
}
