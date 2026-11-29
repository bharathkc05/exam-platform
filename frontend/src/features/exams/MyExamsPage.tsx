import { useQuery } from '@tanstack/react-query';
import { useEffect, useState } from 'react';
import { Page, Section } from '@/components/AppShell';
import { Alert, LinkButton, Spinner, Tag } from '@/components/ui';
import { ClockIcon, LockIcon } from '@/components/ui/icons';
import { api } from '@/lib/api/client';
import { isEnded, type Capability, type MyExam } from '@/lib/api/types';
import { formatWindowTime } from '@/lib/time/format';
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

/** PRD §6.1 step 1, in the layout of reference Dashboard.png: upcoming tests as cards, completed ones below. */
export function MyExamsPage() {
  const exams = useQuery({ queryKey: ['me', 'exams'], queryFn: () => api<MyExam[]>('/api/me/exams') });
  const now = useNow();
  const isPast = (e: MyExam) => isEnded(e.attemptStatus) || e.examStatus === 'CANCELLED' || missed(e, now);
  const active = exams.data?.filter((e) => !isPast(e)) ?? [];
  const past = exams.data?.filter(isPast) ?? [];

  return (
    <Page>
      <Section
        title={<span className="flex flex-wrap items-center gap-3">Your tests
          {exams.data ? (
            <span className="rounded-field bg-accent-tint px-2.5 py-0.5 text-caption font-medium text-accent-text">
              {active.length} upcoming
            </span>
          ) : null}
        </span>}
        description="Use Chrome or Edge on a laptop or desktop. You can run the system check up to an hour before each test.">
        {exams.isPending ? <Spinner /> : null}
        {exams.isError ? <Alert>Could not load your tests.</Alert> : null}
        {exams.data && active.length === 0 ? (
          <div className="rounded-box bg-surface px-7 py-8">
            <p className="text-body font-semibold">No upcoming tests</p>
            <p className="mt-1 text-note text-fg-muted">Tests appear here once an examiner adds you to one. New tests show up automatically.</p>
          </div>
        ) : null}
        {active.length > 0 ? (
          <ul className="grid gap-5 sm:grid-cols-2 xl:grid-cols-4">
            {active.map((exam) => <UpcomingCard key={exam.attemptId} exam={exam} now={now} />)}
          </ul>
        ) : null}
      </Section>
      {past.length > 0 ? (
        <Section title="Past tests" description="Results appear here once the examiner releases them.">
          <ul className="grid gap-5 sm:grid-cols-2 xl:grid-cols-4">
            {past.map((exam) => <CompletedCard key={exam.attemptId} exam={exam} missedIt={missed(exam, now)} />)}
          </ul>
        </Section>
      ) : null}
    </Page>
  );
}

/** The entry window closed and the test was never started. */
function missed(exam: MyExam, now: number): boolean {
  const running = exam.attemptStatus === 'IN_PROGRESS' || exam.attemptStatus === 'PAUSED_BY_PROCTOR';
  return !isEnded(exam.attemptStatus) && !running && now > Date.parse(exam.entryClosesAt);
}

function DurationPill({ minutes, extra }: { minutes: number; extra: boolean }) {
  return (
    <span className="inline-flex items-center gap-1.5 rounded-full bg-raised px-3 py-1 text-caption text-fg-muted">
      <ClockIcon size={14} />{minutes} mins{extra ? ' (with extra time)' : ''}
    </span>
  );
}

/** Reference: green-tinted practice card, title, text, duration pill, and the action (or a lock) at the bottom. */
function UpcomingCard({ exam, now }: { exam: MyExam; now: number }) {
  const opens = Date.parse(exam.entryOpensAt);
  const closes = Date.parse(exam.entryClosesAt);
  const checkOpen = now >= opens - CHECK_LEAD_MS && now <= closes;
  const entryOpen = now >= opens && now <= closes;
  const running = exam.attemptStatus === 'IN_PROGRESS' || exam.attemptStatus === 'PAUSED_BY_PROCTOR';
  const ready = exam.attemptStatus === 'READY';

  return (
    <li className="flex min-h-[270px] flex-col rounded-box border border-accent/15 bg-[linear-gradient(145deg,var(--ep-accent-tint)_0%,var(--ep-surface)_62%)] p-6 sm:p-7">
      <h3 className="text-section font-semibold">{exam.title}</h3>
      <p className="mt-2.5 text-note text-fg-muted">
        Opens {formatWindowTime(exam.entryOpensAt)}
      </p>
      <div className="mt-3 flex flex-wrap gap-1.5">
        <DurationPill minutes={exam.effectiveDurationMinutes} extra={exam.effectiveDurationMinutes !== exam.durationMinutes} />
        {exam.requirements.map((r) => <Tag key={r}>{REQUIREMENT_LABELS[r]}</Tag>)}
        {exam.accessCodeRequired ? <Tag>Access code</Tag> : null}
        {ready ? <Tag tone="green">Check passed</Tag> : null}
      </div>
      <div className="mt-auto flex flex-wrap items-center gap-3 pt-6">
        {running ? <LinkButton to={`/attempts/${exam.attemptId}`}>Resume test</LinkButton> : null}
        {!running && ready && entryOpen ? <LinkButton to={`/attempts/${exam.attemptId}`}>Start test</LinkButton> : null}
        {!running && checkOpen ? (
          <LinkButton to={ready ? `/attempts/${exam.attemptId}/check` : `/attempts/${exam.attemptId}/instructions`}
            variant={ready ? 'secondary' : 'primary'}>
            {ready ? 'Re-run check' : 'Get ready'}
          </LinkButton>
        ) : null}
        {!running && !checkOpen ? (
          <>
            <span className="flex h-[42px] w-[42px] items-center justify-center rounded-field border border-control text-fg"
              title="Opens an hour before the test">
              <LockIcon size={18} /><span className="sr-only">Locked</span>
            </span>
            {now < opens ? (
              <span className="font-mono text-caption text-fg-muted" aria-label="Time until the test opens">Opens in {formatRemaining(opens - now)}</span>
            ) : null}
          </>
        ) : null}
      </div>
    </li>
  );
}

function CompletedCard({ exam, missedIt }: { exam: MyExam; missedIt: boolean }) {
  const cancelled = exam.examStatus === 'CANCELLED';
  const released = exam.examStatus === 'RESULTS_RELEASED' || exam.examStatus === 'ARCHIVED';
  return (
    <li className="flex min-h-[170px] flex-col rounded-box bg-surface p-6 sm:p-7">
      <h3 className="text-body font-semibold">{exam.title}</h3>
      <p className="mt-1.5 text-caption text-fg-muted">{formatWindowTime(exam.entryOpensAt)}</p>
      <div className="mt-auto flex items-center justify-between gap-3 pt-5">
        {cancelled ? <Tag tone="red">Cancelled</Tag> : missedIt ? <Tag tone="amber">Missed</Tag> : <Tag tone="green">Submitted</Tag>}
        {!cancelled && !missedIt && released ? <LinkButton to={`/results/${exam.attemptId}`}>View result</LinkButton> : null}
        {!cancelled && !missedIt && !released ? <span className="text-caption text-fg-subtle">Result not released yet</span> : null}
        {missedIt ? <span className="text-caption text-fg-subtle">The entry window closed</span> : null}
      </div>
    </li>
  );
}
