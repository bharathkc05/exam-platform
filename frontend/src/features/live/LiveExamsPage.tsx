import { useQuery } from '@tanstack/react-query';
import { Link } from 'react-router';
import { PageHeading, WorkspaceShell } from '@/components/WorkspaceShell';
import { Alert, Spinner, Table, Tag } from '@/components/ui';
import { formatDateTime } from '@/lib/time/serverClock';
import { liveApi } from './model';

/** PRD LIV-2: live-proctored exams that are scheduled or open (assigned ones for a proctor, all for an admin). */
export function LiveExamsPage() {
  const exams = useQuery({ queryKey: ['live', 'exams'], queryFn: liveApi.exams, refetchInterval: 60_000 });
  return (
    <WorkspaceShell>
      <PageHeading title="Live monitoring" />
      {exams.isPending ? <Spinner /> : null}
      {exams.isError ? <Alert>Could not load exams.</Alert> : null}
      {exams.data?.length === 0 ? <Alert tone="info">No live-proctored exam is scheduled or open for you right now.</Alert> : null}
      {exams.data && exams.data.length > 0 ? (
        <Table head={['Exam', 'Status', 'Opens', 'Closes']}>
          {exams.data.map((e) => (
            <tr key={e.examId} className="hover:bg-slate-50">
              <td className="px-4 py-3 font-semibold">
                <Link to={`/live/exams/${e.examId}`} className="text-emerald-700 hover:underline">{e.title}</Link>
              </td>
              <td className="px-4 py-3"><Tag tone={e.status === 'OPEN' ? 'green' : 'neutral'}>{e.status === 'OPEN' ? 'in progress' : 'scheduled'}</Tag></td>
              <td className="px-4 py-3 text-slate-600">{formatDateTime(e.entryOpensAt)}</td>
              <td className="px-4 py-3 text-slate-600">{formatDateTime(e.effectiveCloseAt)}</td>
            </tr>
          ))}
        </Table>
      ) : null}
    </WorkspaceShell>
  );
}
