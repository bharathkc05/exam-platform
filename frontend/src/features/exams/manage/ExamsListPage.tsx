import { useQuery } from '@tanstack/react-query';
import { Link } from 'react-router';
import { ExaminerShell, PageHeading } from '@/components/WorkspaceShell';
import { Alert, LinkButton, Spinner, Table, Tag } from '@/components/ui';
import { formatDateTime } from '@/lib/time/serverClock';
import { examsApi, STATUS_LABEL, STATUS_TONE } from './api';

/** The examiner's exams (PRD EXM-1, §7.2): owned or co-owned. */
export function ExamsListPage() {
  const exams = useQuery({ queryKey: ['exams'], queryFn: examsApi.list });
  return (
    <ExaminerShell>
      <PageHeading title="Exams" actions={<LinkButton to="/author/exams/new">New exam</LinkButton>} />
      {exams.isPending ? <Spinner /> : null}
      {exams.isError ? <Alert>Could not load your exams.</Alert> : null}
      {exams.data?.length === 0 ? <Alert tone="info">No exams yet. Build a paper first, then schedule an exam with it.</Alert> : null}
      {exams.data && exams.data.length > 0 ? (
        <Table head={['Exam', 'Opens', 'Duration', 'Candidates', 'Status']}>
          {exams.data.map((exam) => (
            <tr key={exam.id} className="hover:bg-slate-50">
              <td className="px-4 py-3 font-semibold">
                <Link to={`/author/exams/${exam.id}`} className="text-emerald-700 hover:underline">{exam.title}</Link>
              </td>
              <td className="px-4 py-3 text-slate-700">{formatDateTime(exam.entryOpensAt)}</td>
              <td className="px-4 py-3 text-slate-700">{exam.durationMinutes} min</td>
              <td className="px-4 py-3 text-slate-700">
                {exam.cohortIds.length} cohort{exam.cohortIds.length === 1 ? '' : 's'}
                {exam.candidateIds.length ? ` + ${exam.candidateIds.length} individual` : ''}
              </td>
              <td className="px-4 py-3"><Tag tone={STATUS_TONE[exam.status]}>{STATUS_LABEL[exam.status]}</Tag></td>
            </tr>
          ))}
        </Table>
      ) : null}
    </ExaminerShell>
  );
}
