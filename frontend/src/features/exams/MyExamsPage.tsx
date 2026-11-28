import { useQuery } from '@tanstack/react-query';
import { useEffect, useState } from 'react';
import { Link } from 'react-router';
import { Alert, AppHeader, Button, LinkButton, Page, Spinner, Tag } from '@/components/ui';
import { useLogout, useMe } from '@/features/auth/session';
import { api } from '@/lib/api/client';
import { isEnded, type Capability, type MyExam } from '@/lib/api/types';
import { formatRemaining } from '@/lib/time/serverClock';

const CHECK_LEAD_MS = 60 * 60_000;

const REQUIREMENT_LABELS: Record<Capability, string> = {
  LOCKDOWN: 'Fullscreen',
  SCREEN_SHARE_REQUIRED: 'Screen share',
  WEBCAM_REQUIRED: 'Webcam',
  AI_FACE_MONITORING: 'Face monitoring',
  EVIDENCE_SNAPSHOTS: 'Snapshots',
  LIVE_PROCTORING: 'Live proctor',
};

function useNow(intervalMs = 1_000): number {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const id = setInterval(() => setNow(Date.now()), intervalMs);
    return () => clearInterval(id);
  }, [intervalMs]);
  return now;
}

/** PRD §6.1 step 1: upcoming tests with countdowns and requirements. */
export function MyExamsPage() {
  const me = useMe();
  const logout = useLogout();
  const exams = useQuery({ queryKey: ['me', 'exams'], queryFn: () => api<MyExam[]>('/api/me/exams') });
  const now = useNow();
  const active = exams.data?.filter((e) => !isEnded(e.attemptStatus) && e.examStatus !== 'CANCELLED') ?? [];
  const past = exams.data?.filter((e) => isEnded(e.attemptStatus) || e.examStatus === 'CANCELLED') ?? [];

  return (
    <Page header={
      <AppHeader>
        <Link to="/me/privacy" className="hover:text-white hover:underline">Privacy &amp; my data</Link>
        <span>{me.data?.fullName}</span>
        <Button variant="dark" onClick={() => logout.mutate()}>Sign out</Button>
      </AppHeader>
    }>
      <h1 className="mb-1 text-2xl font-bold text-slate-900">My tests</h1>
      <p className="mb-6 text-sm text-slate-600">Use Chrome or Edge on a laptop or desktop. Run the system check up to an hour before each test.</p>
      {exams.isPending ? <Spinner /> : null}
      {exams.isError ? <Alert>Could not load your tests.</Alert> : null}
      {exams.data?.length === 0 ? <Alert tone="info">You have no tests.</Alert> : null}
      {active.length > 0 ? (
        <ul className="divide-y divide-slate-200 overflow-hidden rounded-md border border-slate-200 bg-white">
          {active.map((exam) => <ExamRow key={exam.attemptId} exam={exam} now={now} />)}
        </ul>
      ) : null}
      {past.length > 0 ? (
        <>
          <h2 className="mb-3 mt-8 text-sm font-semibold uppercase tracking-wide text-slate-500">Completed</h2>
          <ul className="divide-y divide-slate-200 overflow-hidden rounded-md border border-slate-200 bg-white">
            {past.map((exam) => <ExamRow key={exam.attemptId} exam={exam} now={now} />)}
          </ul>
        </>
      ) : null}
    </Page>
  );
}

function ExamRow({ exam, now }: { exam: MyExam; now: number }) {
  const opens = Date.parse(exam.entryOpensAt);
  const closes = Date.parse(exam.entryClosesAt);
  const cancelled = exam.examStatus === 'CANCELLED';
  const ended = isEnded(exam.attemptStatus);
  const checkOpen = !cancelled && now >= opens - CHECK_LEAD_MS && now <= closes;
  const entryOpen = !cancelled && now >= opens && now <= closes;
  const running = exam.attemptStatus === 'IN_PROGRESS' || exam.attemptStatus === 'PAUSED_BY_PROCTOR';

  return (
    <li className="flex flex-wrap items-center justify-between gap-4 px-5 py-4">
      <div className="min-w-0">
        <h3 className="truncate text-base font-semibold text-slate-900">{exam.title}</h3>
        <p className="mt-0.5 text-sm text-slate-600">
          {new Date(opens).toLocaleString([], { dateStyle: 'medium', timeStyle: 'short' })} · {exam.effectiveDurationMinutes} min
          {exam.effectiveDurationMinutes !== exam.durationMinutes ? ' (includes your extra time)' : ''}
        </p>
        <div className="mt-2 flex flex-wrap gap-1.5">
          {exam.requirements.map((r) => <Tag key={r}>{REQUIREMENT_LABELS[r]}</Tag>)}
          {exam.accessCodeRequired ? <Tag>Access code</Tag> : null}
          {exam.attemptStatus === 'READY' && !ended ? <Tag tone="green">System check passed</Tag> : null}
        </div>
      </div>
      <div className="flex items-center gap-3">
        {cancelled ? <Tag tone="red">Cancelled</Tag>
          : ended && (exam.examStatus === 'RESULTS_RELEASED' || exam.examStatus === 'ARCHIVED')
            ? <LinkButton to={`/results/${exam.attemptId}`} variant="secondary">View result</LinkButton>
          : ended ? <Tag tone="green">Submitted</Tag>
          : now < opens ? (
            <span className="font-mono text-sm text-slate-700" aria-label="Time until the test opens">Opens in {formatRemaining(opens - now)}</span>
          ) : null}
        {running ? <LinkButton to={`/attempts/${exam.attemptId}`}>Resume test</LinkButton> : null}
        {!running && checkOpen && !ended ? (
          <LinkButton to={exam.attemptStatus === 'READY' ? `/attempts/${exam.attemptId}/check` : `/attempts/${exam.attemptId}/instructions`}
            variant={exam.attemptStatus === 'READY' ? 'secondary' : 'primary'}>
            {exam.attemptStatus === 'READY' ? 'Re-run check' : 'Get ready'}
          </LinkButton>
        ) : null}
        {exam.attemptStatus === 'READY' && entryOpen ? <LinkButton to={`/attempts/${exam.attemptId}`}>Start test</LinkButton> : null}
      </div>
    </li>
  );
}
