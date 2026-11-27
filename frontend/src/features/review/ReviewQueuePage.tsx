import { useQuery } from '@tanstack/react-query';
import { Link, useSearchParams } from 'react-router';
import { PageHeading, WorkspaceShell } from '@/components/WorkspaceShell';
import { Alert, INPUT, Spinner, Table, Tag } from '@/components/ui';
import { formatDateTime } from '@/lib/time/serverClock';
import { BAND_TONE, label, reviewApi, type Band, type CaseStatus } from './api';

const CODES = ['TAB_SWITCH', 'WINDOW_BLUR', 'FULLSCREEN_EXIT', 'CLIPBOARD_ATTEMPT', 'EXTENDED_DISPLAY_DETECTED', 'SCREEN_SHARE_ENDED',
  'CAMERA_ENDED', 'WATERMARK_TAMPERED', 'HEARTBEAT_LOST', 'DEVICE_CHANGE', 'LATE_SYNC_REJECTED', 'ACCOUNT_DEACTIVATED'];

/** PRD REV-2: HIGH first, then most flags, then earliest submission; filters by exam, status, band, code. */
export function ReviewQueuePage() {
  const [params, setParams] = useSearchParams();
  const filter = {
    examId: params.get('examId') ?? undefined,
    status: (params.get('status') ?? 'OPEN') as CaseStatus | '',
    band: (params.get('band') ?? '') as Band | '',
    code: params.get('code') ?? '',
  };
  const queue = useQuery({
    queryKey: ['review', 'queue', filter],
    queryFn: () => reviewApi.queue({ examId: filter.examId, status: filter.status || undefined, band: filter.band || undefined, code: filter.code || undefined }),
    refetchInterval: 30_000,
  });
  const set = (key: string, value: string) => {
    const next = new URLSearchParams(params);
    if (value) {
      next.set(key, value);
    } else {
      next.delete(key);
    }
    if (key === 'status' && !value) {
      next.set('status', '');
    }
    setParams(next);
  };

  return (
    <WorkspaceShell>
      <PageHeading title="Review queue" />
      <div className="mb-4 flex flex-wrap gap-3">
        <select className={`${INPUT} w-44`} aria-label="Status" value={filter.status} onChange={(e) => set('status', e.target.value)}>
          <option value="">Any status</option>
          <option value="OPEN">Open</option>
          <option value="IN_REVIEW">In review</option>
          <option value="RESOLVED">Resolved</option>
        </select>
        <select className={`${INPUT} w-40`} aria-label="Risk band" value={filter.band} onChange={(e) => set('band', e.target.value)}>
          <option value="">Any risk</option>
          <option value="HIGH">High</option>
          <option value="MEDIUM">Medium</option>
          <option value="LOW">Low</option>
        </select>
        <select className={`${INPUT} w-64`} aria-label="Flag" value={filter.code} onChange={(e) => set('code', e.target.value)}>
          <option value="">Any flag</option>
          {CODES.map((c) => <option key={c} value={c}>{label(c)}</option>)}
        </select>
        {filter.examId ? (
          <button type="button" className="text-sm font-medium text-emerald-700 hover:underline" onClick={() => set('examId', '')}>Show all exams</button>
        ) : null}
      </div>
      {queue.isPending ? <Spinner /> : null}
      {queue.isError ? <Alert>Could not load the review queue.</Alert> : null}
      {queue.data?.length === 0 ? <Alert tone="info">Nothing to review with these filters.</Alert> : null}
      {queue.data && queue.data.length > 0 ? (
        <Table head={['Risk', 'Candidate', 'Exam', 'Flags', 'Score', 'Submitted', 'Status']}>
          {queue.data.map((c) => (
            <tr key={c.caseId} className="hover:bg-slate-50">
              <td className="px-4 py-3"><Tag tone={BAND_TONE[c.band]}>{c.band.toLowerCase()}</Tag></td>
              <td className="px-4 py-3">
                <Link to={`/review/cases/${c.caseId}`} className="font-semibold text-emerald-700 hover:underline">{c.candidateName ?? 'Candidate'}</Link>
                {c.candidateExternalId ? <span className="ml-2 text-xs text-slate-500">{c.candidateExternalId}</span> : null}
              </td>
              <td className="px-4 py-3 text-slate-700">{c.examTitle ?? '—'}</td>
              <td className="px-4 py-3">{c.flagCount}</td>
              <td className="px-4 py-3">{c.score}</td>
              <td className="px-4 py-3 text-slate-600">{formatDateTime(c.submittedAt)}</td>
              <td className="px-4 py-3">
                <Tag tone={c.status === 'RESOLVED' ? 'green' : c.status === 'IN_REVIEW' ? 'amber' : 'neutral'}>{label(c.status)}</Tag>
                {c.escalated && c.status !== 'RESOLVED' ? <Tag tone="red">escalated</Tag> : null}
              </td>
            </tr>
          ))}
        </Table>
      ) : null}
    </WorkspaceShell>
  );
}
