import { useQuery } from '@tanstack/react-query';
import { useEffect, useState } from 'react';
import { Alert, Button, Card, LinkButton, Page, Spinner } from '@/components/ui';
import { useLogout, useMe } from '@/features/auth/session';
import { api } from '@/lib/api/client';
import { isEnded, type Capability, type MyExam } from '@/lib/api/types';
import { formatRemaining } from '@/lib/time/serverClock';

const CHECK_LEAD_MS = 60 * 60_000;

const REQUIREMENT_LABELS: Record<Capability, string> = {
  LOCKDOWN: 'Fullscreen lockdown',
  SCREEN_SHARE_REQUIRED: 'Entire-screen share',
  WEBCAM_REQUIRED: 'Webcam',
  AI_FACE_MONITORING: 'Face monitoring',
  EVIDENCE_SNAPSHOTS: 'Evidence snapshots',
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

/** PRD §6.1 step 1: upcoming exams with countdowns and requirements. */
export function MyExamsPage() {
  const me = useMe();
  const logout = useLogout();
  const exams = useQuery({ queryKey: ['me', 'exams'], queryFn: () => api<MyExam[]>('/api/me/exams') });
  const now = useNow();

  return (
    <Page>
      <header className="mb-6 flex items-center justify-between">
        <div>
          <h1 className="text-2xl font-bold">My exams</h1>
          <p className="text-sm text-slate-600">{me.data?.fullName}</p>
        </div>
        <Button variant="secondary" onClick={() => logout.mutate()}>
          Sign out
        </Button>
      </header>
      {exams.isPending ? <Spinner /> : null}
      {exams.isError ? <Alert>Could not load your exams.</Alert> : null}
      {exams.data?.length === 0 ? <Alert tone="info">You have no exams.</Alert> : null}
      <ul className="space-y-4">
        {exams.data?.map((exam) => (
          <li key={exam.attemptId}>
            <ExamCard exam={exam} now={now} />
          </li>
        ))}
      </ul>
    </Page>
  );
}

function ExamCard({ exam, now }: { exam: MyExam; now: number }) {
  const opens = Date.parse(exam.entryOpensAt);
  const closes = Date.parse(exam.entryClosesAt);
  const cancelled = exam.examStatus === 'CANCELLED';
  const checkOpen = !cancelled && now >= opens - CHECK_LEAD_MS && now <= closes;
  const entryOpen = !cancelled && now >= opens && now <= closes;
  const running = exam.attemptStatus === 'IN_PROGRESS' || exam.attemptStatus === 'PAUSED_BY_PROCTOR';

  return (
    <Card>
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div>
          <h2 className="text-lg font-semibold">{exam.title}</h2>
          <p className="text-sm text-slate-600">
            {new Date(opens).toLocaleString()} · {exam.effectiveDurationMinutes} min
            {exam.effectiveDurationMinutes !== exam.durationMinutes ? ' (includes your extra time)' : ''}
          </p>
          <p className="mt-2 text-sm">
            Requires: Chrome or Edge on a laptop or desktop
            {exam.requirements.map((r) => `, ${REQUIREMENT_LABELS[r]}`).join('')}
            {exam.accessCodeRequired ? ', access code' : ''}
          </p>
        </div>
        <div className="text-right">
          {cancelled ? (
            <span className="font-semibold text-red-700">Cancelled</span>
          ) : isEnded(exam.attemptStatus) ? (
            <span className="font-semibold text-slate-700">Submitted</span>
          ) : now < opens ? (
            <span className="font-mono text-slate-700" aria-label="Time until the exam opens">
              Opens in {formatRemaining(opens - now)}
            </span>
          ) : null}
          <div className="mt-2 flex gap-2">
            {running ? (
              <LinkButton to={`/attempts/${exam.attemptId}`}>Resume</LinkButton>
            ) : null}
            {!running && checkOpen && !isEnded(exam.attemptStatus) ? (
              <LinkButton
                to={`/attempts/${exam.attemptId}/check`}
                variant={exam.attemptStatus === 'READY' ? 'secondary' : 'primary'}
              >
                {exam.attemptStatus === 'READY' ? 'Re-run system check' : 'System check'}
              </LinkButton>
            ) : null}
            {exam.attemptStatus === 'READY' && entryOpen ? (
              <LinkButton to={`/attempts/${exam.attemptId}`}>Start</LinkButton>
            ) : null}
          </div>
        </div>
      </div>
    </Card>
  );
}
