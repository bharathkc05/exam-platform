import { useInfiniteQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { PageHeading, WorkspaceShell } from '@/components/WorkspaceShell';
import { Alert, Button, INPUT, Spinner, Table, Tag } from '@/components/ui';
import { formatDateTime } from '@/lib/time/serverClock';
import { adminApi, type ChainReport } from './api';

/** PRD AUD-1/AUD-2: search the tamper-evident audit log and verify its hash chain. */
export function AuditPage() {
  const [action, setAction] = useState('');
  const [submitted, setSubmitted] = useState('');
  const [report, setReport] = useState<ChainReport | null>(null);
  const [verifying, setVerifying] = useState(false);
  const entries = useInfiniteQuery({
    queryKey: ['admin', 'audit', submitted],
    queryFn: ({ pageParam }) => adminApi.audit({ action: submitted || undefined, beforeSeq: pageParam }),
    initialPageParam: undefined as number | undefined,
    getNextPageParam: (last) => last.nextBeforeSeq ?? undefined,
  });
  const rows = entries.data?.pages.flatMap((p) => p.items) ?? [];
  const verify = async () => {
    setVerifying(true);
    try {
      setReport(await adminApi.verifyChain());
    } finally {
      setVerifying(false);
    }
  };
  return (
    <WorkspaceShell>
      <PageHeading title="Audit log" actions={<Button onClick={() => void verify()} disabled={verifying}>{verifying ? 'Verifying…' : 'Verify chain'}</Button>} />
      {report ? (
        <div className="mb-4">
          {report.valid
            ? <Alert tone="success">Chain intact: {report.rowsChecked} entries verified up to #{report.headSeq}.</Alert>
            : <Alert>Chain broken at entry #{report.firstBrokenSeq}: {report.problem}. {report.rowsChecked} entries verified before it.</Alert>}
        </div>
      ) : null}
      <form className="mb-4 flex gap-2" onSubmit={(e) => { e.preventDefault(); setSubmitted(action.trim().toUpperCase()); }}>
        <input className={`${INPUT} max-w-xs`} value={action} onChange={(e) => setAction(e.target.value)} placeholder="Action, e.g. EXAM_PUBLISHED" aria-label="Action" />
        <Button type="submit" variant="secondary">Filter</Button>
      </form>
      {entries.isPending ? <Spinner /> : null}
      {rows.length > 0 ? (
        <Table head={['#', 'When', 'Action', 'Actor', 'Target', 'Reason', 'Details']}>
          {rows.map((r) => (
            <tr key={r.seq} className="align-top">
              <td className="px-4 py-2 font-mono text-xs">{r.seq}</td>
              <td className="whitespace-nowrap px-4 py-2 text-slate-600">{formatDateTime(r.occurredAt)}</td>
              <td className="px-4 py-2"><Tag>{r.action.replaceAll('_', ' ').toLowerCase()}</Tag></td>
              <td className="px-4 py-2 text-xs text-slate-600">{r.actorRole?.toLowerCase()}{r.actorId ? ` ${r.actorId.slice(0, 8)}` : ''}{r.ip ? ` · ${r.ip}` : ''}</td>
              <td className="px-4 py-2 text-xs text-slate-600">{r.targetType}{r.targetId ? ` ${r.targetId.slice(0, 8)}` : ''}</td>
              <td className="px-4 py-2 text-xs">{r.reason ?? ''}</td>
              <td className="max-w-xs truncate px-4 py-2 font-mono text-xs text-slate-600">{JSON.stringify(r.details)}</td>
            </tr>
          ))}
        </Table>
      ) : entries.data ? <Alert tone="info">No audit entries match.</Alert> : null}
      {entries.hasNextPage ? <div className="mt-4 text-center"><Button variant="secondary" onClick={() => void entries.fetchNextPage()}>Load older</Button></div> : null}
    </WorkspaceShell>
  );
}
