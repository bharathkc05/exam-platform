import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useParams } from 'react-router';
import { PageHeading, WorkspaceShell } from '@/components/WorkspaceShell';
import { Alert, Button, Card, Field, INPUT, Modal, Spinner, Tag } from '@/components/ui';
import { useMe } from '@/features/auth/session';
import { ApiError } from '@/lib/api/client';
import { liveApi } from '@/features/live/model';
import { formatDateTime } from '@/lib/time/serverClock';
import { BAND_TONE, label, reviewApi, type CaseDetail, type FlagView, type Outcome } from './api';

/** PRD REV-3..6: timeline of flags, notes and the review decision. Humans decide; nothing changes marks by itself. */
export function CaseDetailPage() {
  const { caseId = '' } = useParams();
  const client = useQueryClient();
  const me = useMe();
  const detail = useQuery({ queryKey: ['review', 'case', caseId], queryFn: () => reviewApi.detail(caseId) });
  const [error, setError] = useState<string | null>(null);
  const [note, setNote] = useState('');
  const [resolving, setResolving] = useState(false);
  const [dismissing, setDismissing] = useState<FlagView | null>(null);
  const [reopening, setReopening] = useState(false);

  const act = async (call: () => Promise<CaseDetail | unknown>) => {
    setError(null);
    try {
      await call();
      await client.invalidateQueries({ queryKey: ['review'] });
    } catch (e) {
      setError(e instanceof ApiError ? e.message : 'The action failed.');
    }
  };

  if (detail.isPending) {
    return <WorkspaceShell><Spinner /></WorkspaceShell>;
  }
  if (!detail.data) {
    return <WorkspaceShell><Alert>Could not load this case.</Alert></WorkspaceShell>;
  }
  const { summary: s, flags, notes } = detail.data;
  const mine = s.claimedBy === me.data?.id;
  const admin = me.data?.role === 'ADMIN';

  return (
    <WorkspaceShell>
      <PageHeading crumb={<Link to="/review" className="hover:underline">Review queue</Link>}
        title={<span className="flex items-center gap-3">{s.candidateName ?? 'Candidate'}<Tag tone={BAND_TONE[s.band]}>{s.band.toLowerCase()} risk</Tag></span>}
        actions={<>
          {s.status === 'OPEN' ? <Button onClick={() => void act(() => reviewApi.claim(caseId))}>Claim case</Button> : null}
          {s.status === 'IN_REVIEW' && (mine || admin) ? <Button variant="secondary" onClick={() => void act(() => reviewApi.release(caseId))}>Release</Button> : null}
          {s.status === 'IN_REVIEW' && mine ? <Button onClick={() => setResolving(true)}>Record outcome</Button> : null}
          {s.status === 'RESOLVED' && admin ? <Button variant="secondary" onClick={() => setReopening(true)}>Reopen</Button> : null}
        </>} />
      {error ? <div className="mb-4"><Alert>{error}</Alert></div> : null}
      {s.escalated && s.status !== 'RESOLVED' ? <div className="mb-4"><Alert tone="warning">A proctor recommended invalidating this attempt. The exam owner decides.</Alert></div> : null}
      {s.status === 'RESOLVED' ? (
        <div className="mb-4"><Alert tone="success">Resolved as <strong>{label(s.outcome ?? '')}</strong> on {formatDateTime(detail.data.resolvedAt)}: {detail.data.outcomeNote}</Alert></div>
      ) : null}

      <div className="grid gap-6 lg:grid-cols-[1fr_20rem]">
        <Card title={`Timeline (${flags.length} flag${flags.length === 1 ? '' : 's'})`}>
          <ol className="relative space-y-4 border-l border-slate-200 pl-5">
            {flags.map((f) => (
              <li key={f.id} className={f.dismissed ? 'opacity-60' : ''}>
                <span className={`absolute -left-1.5 mt-1.5 h-3 w-3 rounded-full ${f.severity === 'CRITICAL' || f.severity === 'HIGH' ? 'bg-red-500' : f.severity === 'MEDIUM' ? 'bg-amber-400' : 'bg-slate-300'}`} aria-hidden />
                <div className="flex flex-wrap items-center gap-2">
                  <span className="font-semibold text-slate-900">{label(f.code)}</span>
                  <Tag>{f.severity.toLowerCase()} · {f.weight} pts</Tag>
                  <Tag>{f.source.toLowerCase()}</Tag>
                  {f.dismissed ? <Tag tone="green">dismissed</Tag> : null}
                </div>
                <p className="text-sm text-slate-600">
                  {formatDateTime(f.receivedAt)}
                  {f.durationMs ? ` · ${Math.round(f.durationMs / 1000)} s` : ''}
                  {f.occurrences > 1 ? ` · ${f.occurrences} times` : ''}
                </p>
                {f.dismissed && f.dismissedReason ? <p className="text-xs text-slate-500">Dismissed: {f.dismissedReason}</p> : null}
                {!f.dismissed && s.status !== 'RESOLVED' ? (
                  <button type="button" className="text-xs font-medium text-emerald-700 hover:underline" onClick={() => setDismissing(f)}>Dismiss as false positive</button>
                ) : null}
              </li>
            ))}
            {flags.length === 0 ? <li className="text-sm text-slate-600">No flags (the case was opened manually or on termination).</li> : null}
          </ol>
        </Card>

        <div className="space-y-6">
          <Card title="Attempt">
            <dl className="space-y-2 text-sm">
              <div className="flex justify-between"><dt className="text-slate-600">Exam</dt><dd className="text-right">{s.examTitle}</dd></div>
              <div className="flex justify-between"><dt className="text-slate-600">Candidate ID</dt><dd>{s.candidateExternalId ?? '—'}</dd></div>
              <div className="flex justify-between"><dt className="text-slate-600">State</dt><dd>{label(detail.data.attemptState ?? '—')}</dd></div>
              <div className="flex justify-between"><dt className="text-slate-600">Submitted</dt><dd>{formatDateTime(s.submittedAt)}</dd></div>
              <div className="flex justify-between"><dt className="text-slate-600">Risk score</dt><dd className="font-semibold">{s.score}</dd></div>
              <div className="flex justify-between"><dt className="text-slate-600">Case</dt><dd>{label(s.status)}</dd></div>
            </dl>
          </Card>
          <EvidenceCard attemptId={s.attemptId} />
          <Card title="Notes">
            <ol className="mb-3 space-y-3 text-sm">
              {notes.map((n) => (
                <li key={n.id}>
                  <p className="whitespace-pre-wrap text-slate-900">{n.body}</p>
                  <p className="text-xs text-slate-500">{label(n.kind)} · {formatDateTime(n.at)}</p>
                </li>
              ))}
              {notes.length === 0 ? <li className="text-slate-500">No notes yet.</li> : null}
            </ol>
            <textarea className={INPUT} rows={2} value={note} onChange={(e) => setNote(e.target.value)} placeholder="Add a note" aria-label="Add a note" />
            <Button variant="secondary" className="mt-2" disabled={!note.trim()}
              onClick={() => void act(async () => { await reviewApi.note(caseId, note.trim()); setNote(''); })}>Add note</Button>
          </Card>
        </div>
      </div>

      {resolving ? <ResolveDialog role={me.data?.role} onClose={() => setResolving(false)}
        onResolve={(outcome, text) => void act(async () => { await reviewApi.resolve(caseId, outcome, text); setResolving(false); })} /> : null}
      {dismissing ? <TextDialog title={`Dismiss "${label(dismissing.code)}"`} label="Why is this a false positive?" confirm="Dismiss flag"
        onClose={() => setDismissing(null)} onSubmit={(text) => void act(async () => { await reviewApi.dismiss(dismissing.id, text); setDismissing(null); })} /> : null}
      {reopening ? <TextDialog title="Reopen case" label="Reason (e.g. an appeal)" confirm="Reopen"
        onClose={() => setReopening(false)} onSubmit={(text) => void act(async () => { await reviewApi.reopen(caseId, text); setReopening(false); })} /> : null}
    </WorkspaceShell>
  );
}

/** PRD EVD-3, LIV-7: evidence of the attempt; each image opens through a 5-minute link and every view is audited. */
function EvidenceCard({ attemptId }: { attemptId: string }) {
  const evidence = useQuery({ queryKey: ['review', 'evidence', attemptId], queryFn: () => liveApi.evidence(attemptId) });
  const [error, setError] = useState<string | null>(null);
  const view = async (id: string) => {
    setError(null);
    try {
      window.open((await liveApi.evidenceUrl(id)).url, '_blank', 'noopener,noreferrer');
    } catch (e) {
      setError(e instanceof ApiError ? e.message : 'Could not open the image.');
    }
  };
  return (
    <Card title={`Evidence (${evidence.data?.length ?? 0})`}>
      <ul className="space-y-2 text-sm">
        {(evidence.data ?? []).map((e) => (
          <li key={e.id} className="flex items-center justify-between gap-2">
            <span>{e.kind === 'MANUAL_CAPTURE' ? `Proctor capture · ${e.feed}` : label(e.kind)}<span className="block text-xs text-slate-500">{formatDateTime(e.uploadedAt)}</span></span>
            <button type="button" className="font-medium text-emerald-700 hover:underline" onClick={() => void view(e.id)}>View</button>
          </li>
        ))}
        {evidence.data?.length === 0 ? <li className="text-slate-500">No evidence.</li> : null}
      </ul>
      {error ? <div className="mt-2"><Alert>{error}</Alert></div> : null}
    </Card>
  );
}

/** REV-5: outcome with a mandatory note. A proctor's "Invalidate" becomes a recommendation to the exam owner. */
function ResolveDialog({ role, onClose, onResolve }: { role?: string; onClose: () => void; onResolve: (o: Outcome, note: string) => void }) {
  const [outcome, setOutcome] = useState<Outcome>('CLEARED');
  const [note, setNote] = useState('');
  const proctor = role === 'PROCTOR';
  const options: { id: Outcome; title: string; body: string }[] = [
    { id: 'CLEARED', title: 'Cleared', body: 'No misconduct; the result stands.' },
    { id: 'WARNING_RECORDED', title: 'Warning recorded', body: 'Minor issue noted; the result stands.' },
    { id: 'INVALIDATED', title: proctor ? 'Recommend invalidation' : 'Invalidated', body: proctor ? 'Sent to the exam owner to decide.' : 'The candidate sees "Invalidated" instead of a score.' },
  ];
  return (
    <Modal title="Record outcome" onClose={onClose}
      actions={<><Button variant="secondary" onClick={onClose}>Cancel</Button>
        <Button variant={outcome === 'INVALIDATED' ? 'danger' : 'primary'} disabled={!note.trim()} onClick={() => onResolve(outcome, note.trim())}>Confirm</Button></>}>
      <fieldset className="mb-4 space-y-2">
        <legend className="sr-only">Outcome</legend>
        {options.map((o) => (
          <label key={o.id} className={`flex cursor-pointer items-start gap-3 rounded border p-3 text-sm ${outcome === o.id ? 'border-emerald-500 bg-emerald-50' : 'border-slate-300'}`}>
            <input type="radio" name="outcome" className="mt-0.5 accent-emerald-600" checked={outcome === o.id} onChange={() => setOutcome(o.id)} />
            <span><span className="block font-semibold">{o.title}</span><span className="text-slate-600">{o.body}</span></span>
          </label>
        ))}
      </fieldset>
      <Field label="Note" hint="Required; kept in the audit trail">
        <textarea className={INPUT} rows={3} value={note} onChange={(e) => setNote(e.target.value)} maxLength={4000} />
      </Field>
    </Modal>
  );
}

function TextDialog({ title, label: fieldLabel, confirm, onClose, onSubmit }: {
  title: string; label: string; confirm: string; onClose: () => void; onSubmit: (text: string) => void;
}) {
  const [text, setText] = useState('');
  return (
    <Modal title={title} onClose={onClose}
      actions={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button disabled={!text.trim()} onClick={() => onSubmit(text.trim())}>{confirm}</Button></>}>
      <Field label={fieldLabel}><textarea className={INPUT} rows={3} value={text} onChange={(e) => setText(e.target.value)} maxLength={4000} /></Field>
    </Modal>
  );
}
