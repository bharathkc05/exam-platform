import { useQuery } from '@tanstack/react-query';
import { PageHeading, WorkspaceShell } from '@/components/WorkspaceShell';
import { Alert, Spinner, Table, Tag } from '@/components/ui';
import { daysLeft, privacyApi, STATUS_LABEL, STATUS_TONE } from '@/features/privacy/api';
import { formatDateTime } from '@/lib/time/serverClock';

/** PRD PRV-3: DPDP requests with the 30-day SLA indicator. Processing is automatic; this view is for oversight. */
export function PrivacyRequestsPage() {
  const requests = useQuery({ queryKey: ['admin', 'privacy'], queryFn: privacyApi.all, refetchInterval: 60_000 });
  const open = requests.data?.filter((r) => r.status !== 'COMPLETED') ?? [];
  const overdue = open.filter((r) => r.overdue).length;
  return (
    <WorkspaceShell>
      <PageHeading title="Privacy requests" />
      <p className="mb-4 text-sm text-slate-600">
        Exports and erasures run automatically. Erasure waits while a candidate has an unreleased result or an open review
        case, and is retried every hour.
      </p>
      {overdue > 0 ? <div className="mb-4"><Alert>{overdue} request{overdue === 1 ? ' is' : 's are'} past the 30-day deadline.</Alert></div> : null}
      {requests.isPending ? <Spinner /> : null}
      {requests.data?.length === 0 ? <Alert tone="info">No privacy requests yet.</Alert> : null}
      {requests.data && requests.data.length > 0 ? (
        <Table head={['Candidate', 'Request', 'Status', 'Requested', 'SLA']}>
          {requests.data.map((r) => {
            const days = daysLeft(r.dueAt);
            return (
              <tr key={r.id} className="align-top">
                <td className="px-4 py-3 font-medium">{r.userName ?? r.userId.slice(0, 8)}</td>
                <td className="px-4 py-3">{r.kind === 'EXPORT' ? 'Export' : 'Erasure'}</td>
                <td className="px-4 py-3">
                  <Tag tone={STATUS_TONE[r.status]}>{STATUS_LABEL[r.status]}</Tag>
                  {r.deferralReason && r.status === 'DEFERRED' ? <p className="mt-1 max-w-xs text-xs text-slate-600">{r.deferralReason}</p> : null}
                </td>
                <td className="px-4 py-3 text-slate-600">{formatDateTime(r.requestedAt)}</td>
                <td className="px-4 py-3">
                  {r.status === 'COMPLETED' ? <span className="text-slate-600">done {formatDateTime(r.completedAt)}</span>
                    : r.overdue ? <Tag tone="red">overdue by {-days} d</Tag>
                      : <Tag tone={days <= 7 ? 'amber' : 'neutral'}>{days} d left</Tag>}
                </td>
              </tr>
            );
          })}
        </Table>
      ) : null}
    </WorkspaceShell>
  );
}
