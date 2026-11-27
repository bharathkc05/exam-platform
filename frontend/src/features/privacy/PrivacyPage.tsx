import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link } from 'react-router';
import { Alert, AppHeader, Button, Card, ConfirmDialog, Page, Spinner, Table, Tag } from '@/components/ui';
import { useMe } from '@/features/auth/session';
import { ApiError } from '@/lib/api/client';
import { formatDateTime } from '@/lib/time/serverClock';
import { privacyApi, STATUS_LABEL, STATUS_TONE, type RequestKind } from './api';

/** PRD PRV-3: a candidate exports or erases their personal data (DPDP Act 2023, data-principal rights). */
export function PrivacyPage() {
  const me = useMe();
  const client = useQueryClient();
  const requests = useQuery({
    queryKey: ['privacy', 'mine'], queryFn: privacyApi.mine,
    refetchInterval: (q) => (q.state.data?.some((r) => r.status === 'IN_PROGRESS') ? 5_000 : false),
  });
  const [confirmErase, setConfirmErase] = useState(false);
  const [message, setMessage] = useState<{ tone: 'success' | 'error'; text: string } | null>(null);

  const ask = async (kind: RequestKind) => {
    setMessage(null);
    try {
      await privacyApi.request(kind);
      await client.invalidateQueries({ queryKey: ['privacy', 'mine'] });
      setMessage({ tone: 'success', text: kind === 'EXPORT'
        ? 'Export requested. It is usually ready within a minute; you can download it below.'
        : 'Erasure requested. We complete it within 30 days, or tell you below why it has to wait.' });
    } catch (e) {
      setMessage({ tone: 'error', text: e instanceof ApiError ? e.message : 'The request failed. Try again.' });
    }
  };
  const download = async (id: string) => {
    try {
      window.open((await privacyApi.download(id)).url, '_blank', 'noopener,noreferrer');
    } catch (e) {
      setMessage({ tone: 'error', text: e instanceof ApiError ? e.message : 'Could not open the export.' });
    }
  };

  return (
    <Page header={<AppHeader><Link to="/" className="hover:text-white hover:underline">My tests</Link><span>{me.data?.fullName}</span></AppHeader>}>
      <h1 className="mb-1 text-2xl font-bold text-slate-900">Privacy &amp; my data</h1>
      <p className="mb-6 text-sm text-slate-600">Under India&apos;s DPDP Act 2023 you can get a copy of your personal data or ask us to erase it.</p>
      {message ? <div className="mb-4"><Alert tone={message.tone}>{message.text}</Alert></div> : null}
      <div className="mb-6 grid gap-4 md:grid-cols-2">
        <Card title="Download my data">
          <p className="mb-4 text-sm text-slate-600">
            Your profile, your tests with released scores, proctoring flags and the list of evidence images kept about you,
            as a JSON file. The download link stays valid for 30 days.
          </p>
          <Button onClick={() => void ask('EXPORT')}>Request export</Button>
        </Card>
        <Card title="Erase my data">
          <p className="mb-4 text-sm text-slate-600">
            Your name, email and ID are removed, evidence images are deleted and you can no longer sign in. Results stay
            for the exam records but are no longer linked to you. This cannot be undone.
          </p>
          <Button variant="danger" onClick={() => setConfirmErase(true)}>Request erasure</Button>
        </Card>
      </div>
      <h2 className="mb-3 text-lg font-semibold text-slate-900">My requests</h2>
      {requests.isPending ? <Spinner /> : null}
      {requests.data?.length === 0 ? <Alert tone="info">No requests yet.</Alert> : null}
      {requests.data && requests.data.length > 0 ? (
        <Table head={['Request', 'Status', 'Requested', 'Due by', '']}>
          {requests.data.map((r) => (
            <tr key={r.id} className="align-top">
              <td className="px-4 py-3 font-medium">{r.kind === 'EXPORT' ? 'Data export' : 'Erasure'}</td>
              <td className="px-4 py-3">
                <Tag tone={STATUS_TONE[r.status]}>{STATUS_LABEL[r.status]}</Tag>
                {r.status === 'DEFERRED' && r.deferralReason ? <p className="mt-1 max-w-sm text-xs text-slate-600">{r.deferralReason}</p> : null}
              </td>
              <td className="px-4 py-3 text-slate-600">{formatDateTime(r.requestedAt)}</td>
              <td className="px-4 py-3 text-slate-600">{r.status === 'COMPLETED' ? `Done ${formatDateTime(r.completedAt)}` : formatDateTime(r.dueAt)}</td>
              <td className="px-4 py-3 text-right">
                {r.exportReady ? <Button variant="secondary" onClick={() => void download(r.id)}>Download</Button> : null}
              </td>
            </tr>
          ))}
        </Table>
      ) : null}
      {confirmErase ? (
        <ConfirmDialog title="Erase your data?" danger confirmLabel="Yes, erase my data"
          body="You will be signed out everywhere and cannot sign in again. If a result is not released yet or a review is open, erasure waits until that is finished."
          onCancel={() => setConfirmErase(false)}
          onConfirm={() => { setConfirmErase(false); void ask('ERASURE'); }} />
      ) : null}
    </Page>
  );
}
