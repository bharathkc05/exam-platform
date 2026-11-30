import { useQuery } from '@tanstack/react-query';
import { Link } from 'react-router';
import { Section } from '@/components/AppShell';
import { dayKey, GroupedList, GroupTable, groupByDay } from '@/components/DateGroups';
import { ExaminerShell, PageHeading } from '@/components/WorkspaceShell';
import { Alert, LinkButton, Spinner, Tag } from '@/components/ui';
import { formatDateTime } from '@/lib/time/serverClock';
import { examsApi, STATUS_HELP, STATUS_LABEL, STATUS_TONE, type ExamView } from './api';

/** Where an exam goes on the page: running or opening today first, then upcoming days, past days, archived. */
export function bucketOf(exam: ExamView, now = new Date()): 'today' | 'upcoming' | 'past' | 'archived' {
  if (exam.status === 'ARCHIVED') {
    return 'archived';
  }
  const today = dayKey(now.toISOString());
  const opens = dayKey(exam.entryOpensAt);
  if (exam.status === 'OPEN' || opens === today) {
    return 'today';
  }
  return opens > today ? 'upcoming' : 'past';
}

/**
 * The examiner's exams (PRD EXM-1, §7.2): today's and running exams at the top, then upcoming and past exams in one
 * collapsed section per day, archived last. Each status explains itself and names the next step.
 */
export function ExamsListPage() {
  const exams = useQuery({ queryKey: ['exams'], queryFn: examsApi.list });
  const all = exams.data ?? [];
  const byBucket = (b: ReturnType<typeof bucketOf>) => all.filter((e) => bucketOf(e) === b);
  const today = byBucket('today').sort((a, b) => a.entryOpensAt.localeCompare(b.entryOpensAt));
  const upcoming = groupByDay(byBucket('upcoming'), (e) => e.entryOpensAt).reverse(); // soonest day first
  const past = groupByDay(byBucket('past'), (e) => e.entryOpensAt);
  const archived = byBucket('archived');

  const table = (items: ExamView[]) => (
    <GroupTable head={['Exam', 'Opens', 'Duration', 'Candidates', 'Status', 'Next step']}>
      {[...items].sort((a, b) => a.entryOpensAt.localeCompare(b.entryOpensAt)).map((exam) => (
        <tr key={exam.id} className="hover:bg-fg/5">
          <td className="px-[18px] py-3 font-semibold">
            <Link to={`/author/exams/${exam.id}`} className="text-accent-text hover:underline">{exam.title}</Link>
          </td>
          <td className="whitespace-nowrap px-[18px] py-3 text-fg-muted">{formatDateTime(exam.entryOpensAt)}</td>
          <td className="px-[18px] py-3 text-fg-muted">{exam.durationMinutes} min</td>
          <td className="px-[18px] py-3 text-fg-muted">
            {exam.cohortIds.length} cohort{exam.cohortIds.length === 1 ? '' : 's'}
            {exam.candidateIds.length ? ` + ${exam.candidateIds.length} individual` : ''}
          </td>
          <td className="px-[18px] py-3" title={STATUS_HELP[exam.status].meaning}>
            <Tag tone={STATUS_TONE[exam.status]}>{STATUS_LABEL[exam.status]}</Tag>
          </td>
          <td className="px-[18px] py-3 text-caption text-fg-muted">{STATUS_HELP[exam.status].next}</td>
        </tr>
      ))}
    </GroupTable>
  );

  return (
    <ExaminerShell>
      <PageHeading title="Exams" description="Today’s and running exams first; other days are grouped by the date they open. Hover a status to see what it means."
        actions={<LinkButton to="/author/exams/new">New exam</LinkButton>} />
      {exams.isPending ? <Spinner /> : null}
      {exams.isError ? <Alert>Could not load your exams.</Alert> : null}
      {exams.data?.length === 0 ? <Alert tone="info">No exams yet. Build a paper first, then schedule an exam with it.</Alert> : null}
      {exams.data && exams.data.length > 0 ? (
        <>
          <Section title="Today & running" description="Exams opening today, and any exam that is still open.">
            {today.length > 0
              ? <div className="overflow-hidden rounded-box border border-line">{table(today)}</div>
              : <div className="rounded-box bg-surface px-6 py-5 text-note text-fg-muted">Nothing is running or opening today.</div>}
          </Section>
          {upcoming.length > 0 ? (
            <Section title="Upcoming">
              <GroupedList groups={upcoming} render={table} openByDefault={(g) => g === upcoming[0]} />
            </Section>
          ) : null}
          {past.length > 0 ? (
            <Section title="Past" description="Open a day to see its exams.">
              <GroupedList groups={past} render={table} openByDefault={() => false} />
            </Section>
          ) : null}
          {archived.length > 0 ? (
            <Section title="Archived">
              <GroupedList groups={[{ key: 'archived', label: 'Archived exams', items: archived }]} render={table} openByDefault={() => false} />
            </Section>
          ) : null}
        </>
      ) : null}
    </ExaminerShell>
  );
}
