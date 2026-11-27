import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useParams } from 'react-router';
import { ExaminerShell, PageHeading, Tabs } from '@/components/WorkspaceShell';
import { Alert, Button, Card, ConfirmDialog, Field, INPUT, LinkButton, Modal, Spinner, Table, Tag } from '@/components/ui';
import { authoringApi } from '@/features/authoring/api';
import type { Payload } from '@/features/authoring/model';
import { PayloadEditor } from '@/features/authoring/PayloadEditor';
import { ApiError } from '@/lib/api/client';
import { formatDateTime } from '@/lib/time/serverClock';
import { PeoplePicker } from './ExamFormPage';
import {
  examsApi,
  STATUS_LABEL,
  STATUS_TONE,
  type CandidateView,
  type Dashboard,
  type DirectoryEntry,
  type ExamView,
} from './api';

type Tab = 'overview' | 'candidates' | 'proctors' | 'results' | 'late';

/** One exam: lifecycle, candidates, proctors, results and late answers (PRD EXM-*, ACC-*, SNP-3, GRD-6, RES-*, SAV-5). */
export function ExamDetailPage() {
  const { examId = '' } = useParams();
  const exam = useQuery({ queryKey: ['exams', examId], queryFn: () => examsApi.get(examId) });
  const [tab, setTab] = useState<Tab>('overview');
  if (exam.isPending) {
    return <ExaminerShell><Spinner /></ExaminerShell>;
  }
  if (!exam.data) {
    return <ExaminerShell><Alert>Could not load this exam.</Alert></ExaminerShell>;
  }
  const e = exam.data;
  const published = e.status !== 'DRAFT' && e.status !== 'CANCELLED';
  return (
    <ExaminerShell>
      <PageHeading crumb={<Link to="/author/exams" className="hover:underline">Exams</Link>}
        title={<span className="flex items-center gap-3">{e.title}<Tag tone={STATUS_TONE[e.status]}>{STATUS_LABEL[e.status]}</Tag></span>} />
      <Tabs<Tab> value={tab} onChange={setTab} tabs={[
        { id: 'overview', label: 'Overview' },
        ...(published ? [
          { id: 'candidates' as const, label: 'Candidates' },
          { id: 'results' as const, label: 'Results' },
          { id: 'late' as const, label: 'Late answers' },
        ] : []),
        { id: 'proctors', label: 'Proctors' },
      ]} />
      {tab === 'overview' ? <Overview exam={e} /> : null}
      {tab === 'candidates' ? <Candidates exam={e} /> : null}
      {tab === 'proctors' ? <Proctors exam={e} /> : null}
      {tab === 'results' ? <Results exam={e} /> : null}
      {tab === 'late' ? <LateAnswers exam={e} /> : null}
    </ExaminerShell>
  );
}

type Action = 'publish' | 'unpublish' | 'cancel' | 'release' | 'archive';

const ACTION_COPY: Record<Action, { label: string; title: string; body: string; danger?: boolean }> = {
  publish: { label: 'Publish', title: 'Publish this exam?', body: 'The paper freezes and every candidate gets an attempt. You can unpublish until papers start being prepared.' },
  unpublish: { label: 'Unpublish', title: 'Unpublish this exam?', body: 'It goes back to draft and candidates no longer see it.' },
  cancel: { label: 'Cancel exam', title: 'Cancel this exam?', body: 'Candidates see it as cancelled. This cannot be undone.', danger: true },
  release: { label: 'Release results', title: 'Release results?', body: 'Candidates can see their results according to the visibility setting.' },
  archive: { label: 'Archive', title: 'Archive this exam?', body: 'Archived exams are read-only.' },
};

function Overview({ exam }: { exam: ExamView }) {
  const client = useQueryClient();
  const [pending, setPending] = useState<Action | null>(null);
  const [error, setError] = useState<string | null>(null);
  const snapshots = useQuery({
    queryKey: ['exams', exam.id, 'snapshots'],
    queryFn: () => examsApi.snapshotJob(exam.id),
    enabled: exam.status === 'SCHEDULED' || exam.status === 'OPEN',
    refetchInterval: 15_000,
  });
  const actions: Action[] = {
    DRAFT: ['publish', 'cancel'] as Action[],
    SCHEDULED: ['unpublish', 'cancel'] as Action[],
    OPEN: [] as Action[],
    CLOSED: exam.resultReleaseMode === 'MANUAL' ? ['release'] as Action[] : [],
    RESULTS_RELEASED: ['archive'] as Action[],
    ARCHIVED: [] as Action[],
    CANCELLED: [] as Action[],
  }[exam.status];

  const run = async (action: Action) => {
    setPending(null);
    setError(null);
    try {
      client.setQueryData(['exams', exam.id], await examsApi.action(exam.id, action));
      await client.invalidateQueries({ queryKey: ['exams'], exact: true });
    } catch (e) {
      setError(e instanceof ApiError ? [e.message, ...e.errors.map((x) => x.message)].join(' · ') : 'The action failed.');
    }
  };

  const retry = async () => {
    await examsApi.retrySnapshots(exam.id);
    await snapshots.refetch();
  };

  return (
    <div className="grid gap-6 lg:grid-cols-[1fr_20rem]">
      <div className="space-y-6">
        {error ? <Alert>{error}</Alert> : null}
        <Card title="Schedule">
          <dl className="grid gap-4 text-sm sm:grid-cols-2 lg:grid-cols-4">
            <div><dt className="text-slate-500">Entry opens</dt><dd className="font-medium">{formatDateTime(exam.entryOpensAt)}</dd></div>
            <div><dt className="text-slate-500">Entry closes</dt><dd className="font-medium">{formatDateTime(exam.entryClosesAt)}</dd></div>
            <div><dt className="text-slate-500">Hard close</dt><dd className="font-medium">{formatDateTime(exam.hardCloseAt)}</dd></div>
            <div><dt className="text-slate-500">Duration</dt><dd className="font-medium">{exam.durationMinutes} min</dd></div>
          </dl>
        </Card>
        <Card title="Settings">
          <dl className="grid gap-4 text-sm sm:grid-cols-2">
            <div><dt className="text-slate-500">Proctoring</dt><dd className="mt-1 flex flex-wrap gap-1">{exam.capabilities.length ? exam.capabilities.map((c) => <Tag key={c}>{c.replaceAll('_', ' ').toLowerCase()}</Tag>) : 'None'}</dd></div>
            <div><dt className="text-slate-500">Access code</dt><dd className="font-medium">{exam.accessCodeSet ? 'Required' : 'None'}</dd></div>
            <div><dt className="text-slate-500">Results</dt><dd className="font-medium">{exam.resultReleaseMode.replaceAll('_', ' ').toLowerCase()} · {exam.resultVisibility.replaceAll('_', ' ').toLowerCase()}</dd></div>
            <div><dt className="text-slate-500">Spotlight</dt><dd className="font-medium">{exam.spotlightEnabled ? `On (${exam.spotlightRadiusPx}px)` : 'Off'}</dd></div>
          </dl>
        </Card>
        {snapshots.data ? (
          <Card title="Paper preparation" actions={snapshots.data.failed > 0 ? <Button variant="secondary" onClick={() => void retry()}>Retry failed</Button> : null}>
            <p className="mb-3 text-sm text-slate-600">Each candidate's paper is prepared from {formatDateTime(snapshots.data.startsAt)}.</p>
            <div className="mb-2 h-2 rounded bg-slate-100" aria-hidden>
              <div className="h-2 rounded bg-emerald-500" style={{ width: `${snapshots.data.total ? (snapshots.data.generated / snapshots.data.total) * 100 : 0}%` }} />
            </div>
            <p className="text-sm">{snapshots.data.generated} of {snapshots.data.total} ready{snapshots.data.failed ? `, ${snapshots.data.failed} failed` : ''} · {snapshots.data.status.replaceAll('_', ' ').toLowerCase()}</p>
            {snapshots.data.failures.map((f) => <p key={f.attemptId} className="mt-1 text-xs text-red-700">{f.reason}</p>)}
          </Card>
        ) : null}
      </div>
      <Card title="Actions">
        <div className="flex flex-col gap-2">
          {exam.status === 'DRAFT' ? <LinkButton to={`/author/exams/${exam.id}/edit`} variant="secondary">Edit exam</LinkButton> : null}
          {actions.map((a) => (
            <Button key={a} variant={ACTION_COPY[a].danger ? 'danger' : a === 'publish' || a === 'release' ? 'primary' : 'secondary'} onClick={() => setPending(a)}>
              {ACTION_COPY[a].label}
            </Button>
          ))}
          {actions.length === 0 && exam.status !== 'DRAFT' ? <p className="text-sm text-slate-600">No actions right now.</p> : null}
        </div>
      </Card>
      {pending ? (
        <ConfirmDialog title={ACTION_COPY[pending].title} body={ACTION_COPY[pending].body} confirmLabel={ACTION_COPY[pending].label}
          danger={ACTION_COPY[pending].danger} onConfirm={() => void run(pending)} onCancel={() => setPending(null)} />
      ) : null}
    </div>
  );
}

function Candidates({ exam }: { exam: ExamView }) {
  const candidates = useQuery({ queryKey: ['exams', exam.id, 'candidates'], queryFn: () => examsApi.candidates(exam.id) });
  const [editing, setEditing] = useState<CandidateView | null>(null);
  const [history, setHistory] = useState<CandidateView | null>(null);
  if (candidates.isPending) {
    return <Spinner />;
  }
  return (
    <>
      <Table head={['Candidate', 'ID', 'Source', 'Extra time', 'Accessibility', 'Attempt', '']}>
        {(candidates.data ?? []).map((c) => (
          <tr key={c.userId} className="hover:bg-slate-50">
            <td className="px-4 py-3 font-medium">{c.fullName ?? '—'}</td>
            <td className="px-4 py-3 text-slate-600">{c.externalId ?? '—'}</td>
            <td className="px-4 py-3 text-slate-600">{c.source.toLowerCase()}</td>
            <td className="px-4 py-3">{c.extraMinutes ? `+${c.extraMinutes} min` : '—'}</td>
            <td className="px-4 py-3">{c.accessibilityMode ? <Tag tone="green">on</Tag> : '—'}</td>
            <td className="px-4 py-3"><Tag>{(c.attemptStatus ?? 'none').replaceAll('_', ' ').toLowerCase()}</Tag></td>
            <td className="space-x-3 px-4 py-3 text-right text-sm">
              <button type="button" className="font-medium text-emerald-700 hover:underline" onClick={() => setEditing(c)}>Accommodation</button>
              {c.attemptStatus === 'GRADED' && c.attemptId ? (
                <button type="button" className="font-medium text-emerald-700 hover:underline" onClick={() => setHistory(c)}>Score history</button>
              ) : null}
            </td>
          </tr>
        ))}
      </Table>
      {editing ? <AccommodationDialog exam={exam} candidate={editing} onClose={() => setEditing(null)} /> : null}
      {history?.attemptId ? <HistoryDialog examId={exam.id} attemptId={history.attemptId} name={history.fullName} onClose={() => setHistory(null)} /> : null}
    </>
  );
}

/** PRD ACC-1/ACC-4: extra time (minutes or %), accessibility mode, notes; after the start only increases. */
function AccommodationDialog({ exam, candidate, onClose }: { exam: ExamView; candidate: CandidateView; onClose: () => void }) {
  const client = useQueryClient();
  const [unit, setUnit] = useState<'minutes' | 'percent'>('minutes');
  const [amount, setAmount] = useState(candidate.extraMinutes);
  const [a11y, setA11y] = useState(candidate.accessibilityMode);
  const [notes, setNotes] = useState(candidate.notes ?? '');
  const [error, setError] = useState<string | null>(null);
  const started = candidate.attemptStatus !== null && !['NOT_STARTED', 'READY'].includes(candidate.attemptStatus);
  const save = async () => {
    try {
      await examsApi.accommodation(exam.id, candidate.userId, {
        extraMinutes: unit === 'minutes' ? amount : null, extraPercent: unit === 'percent' ? amount : null,
        accessibilityMode: a11y, notes: notes.trim() || null,
      });
      await client.invalidateQueries({ queryKey: ['exams', exam.id, 'candidates'] });
      onClose();
    } catch (e) {
      setError(e instanceof ApiError ? e.message : 'Saving failed.');
    }
  };
  return (
    <Modal title={`Accommodation: ${candidate.fullName ?? 'candidate'}`} onClose={onClose}
      actions={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button onClick={() => void save()}>Save</Button></>}>
      <div className="space-y-4">
        {started ? <Alert tone="info">The attempt has started: only extra-time increases apply, and the running deadline moves immediately.</Alert> : null}
        <div className="flex items-end gap-3">
          <Field label="Extra time" className="w-32">
            <input type="number" min="0" className={INPUT} value={amount} onChange={(e) => setAmount(Number(e.target.value))} />
          </Field>
          <Field label="Unit" className="w-40">
            <select className={INPUT} value={unit} onChange={(e) => setUnit(e.target.value as 'minutes' | 'percent')}>
              <option value="minutes">minutes</option>
              <option value="percent">% of duration</option>
            </select>
          </Field>
        </div>
        <label className="flex items-center gap-2 text-sm">
          <input type="checkbox" className="h-4 w-4 accent-emerald-600" checked={a11y} onChange={(e) => setA11y(e.target.checked)} />
          Accessibility mode (larger text, no spotlight, full keyboard use)
        </label>
        <Field label="Notes for proctors"><textarea className={INPUT} rows={2} value={notes} onChange={(e) => setNotes(e.target.value)} maxLength={2000} /></Field>
        {error ? <Alert>{error}</Alert> : null}
      </div>
    </Modal>
  );
}

function HistoryDialog({ examId, attemptId, name, onClose }: { examId: string; attemptId: string; name: string | null; onClose: () => void }) {
  const history = useQuery({ queryKey: ['exams', examId, 'history', attemptId], queryFn: () => examsApi.history(examId, attemptId) });
  return (
    <Modal title={`Score history: ${name ?? 'candidate'}`} onClose={onClose} wide>
      {history.isPending ? <Spinner /> : null}
      <Table head={['When', 'From', 'To', 'Reason']}>
        {(history.data ?? []).map((h, i) => (
          <tr key={i}>
            <td className="px-4 py-2">{formatDateTime(h.at)}</td>
            <td className="px-4 py-2">{h.oldTotal ?? '—'}</td>
            <td className="px-4 py-2 font-semibold">{h.newTotal}</td>
            <td className="px-4 py-2 text-slate-700">{h.reason.replaceAll('_', ' ').toLowerCase()}</td>
          </tr>
        ))}
      </Table>
    </Modal>
  );
}

/** PRD LIV-2: on a live exam each proctor watches at most this many candidates; up to RECOMMENDED is comfortable. */
const LIVE_HARD_CAP = 50;
const LIVE_RECOMMENDED = 30;

/** Round-robin split of the candidates between the proctors (PRD LIV-2). */
export function splitEvenly(proctorIds: string[], candidateIds: string[]): { proctorId: string; candidateIds: string[] }[] {
  const lists = proctorIds.map(() => [] as string[]);
  candidateIds.forEach((c, i) => lists[i % proctorIds.length]?.push(c));
  return proctorIds.map((proctorId, i) => ({ proctorId, candidateIds: lists[i] ?? [] }));
}

function Proctors({ exam }: { exam: ExamView }) {
  const client = useQueryClient();
  const live = exam.capabilities.includes('LIVE_PROCTORING');
  const assignments = useQuery({ queryKey: ['exams', exam.id, 'proctors'], queryFn: () => examsApi.proctors(exam.id) });
  const candidates = useQuery({ queryKey: ['exams', exam.id, 'candidates'], queryFn: () => examsApi.candidates(exam.id),
    enabled: live && exam.status !== 'DRAFT' });
  const [added, setAdded] = useState<DirectoryEntry[]>([]);
  const [message, setMessage] = useState<{ tone: 'success' | 'error'; text: string } | null>(null);
  const ids = (assignments.data ?? []).map((a) => a.proctorId);
  const known: DirectoryEntry[] = [
    ...(assignments.data ?? []).map((a) => ({ id: a.proctorId, fullName: a.proctorName ?? a.proctorId, externalId: null, role: 'PROCTOR' as const })),
    ...added,
  ];
  const total = candidates.data?.length ?? null;
  const coverage = (assignments.data ?? []).map((a) => ({
    ...a, covers: a.candidateIds.length === 0 ? total : a.candidateIds.length,
  }));
  const assign = async (next: { proctorId: string; candidateIds: string[] }[], ok: string) => {
    setMessage(null);
    try {
      await examsApi.assignProctors(exam.id, next);
      await client.invalidateQueries({ queryKey: ['exams', exam.id, 'proctors'] });
      setMessage({ tone: 'success', text: ok });
    } catch (e) {
      setMessage({ tone: 'error', text: e instanceof ApiError ? e.message : 'Saving failed.' });
    }
  };
  const save = (next: string[]) => assign(next.map((proctorId) => ({
    proctorId, candidateIds: assignments.data?.find((a) => a.proctorId === proctorId)?.candidateIds ?? [] })), 'Proctors updated.');
  const needed = total === null ? 0 : Math.ceil(total / LIVE_HARD_CAP);
  return (
    <Card title="Proctors">
      <p className="mb-3 text-sm text-slate-600">
        Assigned proctors review this exam's flagged attempts and can extend time or end attempts.
        {live ? ` On this live exam they also watch webcam and screen feeds: at most ${LIVE_HARD_CAP} candidates each (${LIVE_RECOMMENDED} recommended).` : ''}
      </p>
      {message ? <div className="mb-3"><Alert tone={message.tone}>{message.text}</Alert></div> : null}
      <PeoplePicker role="PROCTOR" label="Proctors" selectedIds={ids} known={known}
        onAdd={(p) => { setAdded((k) => [...k, p]); void save([...ids, p.id]); }}
        onRemove={(id) => void save(ids.filter((x) => x !== id))} />
      {live && exam.status !== 'DRAFT' && coverage.length > 0 ? (
        <div className="mt-5 border-t border-slate-200 pt-4">
          <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
            <h3 className="font-semibold text-slate-900">Live coverage{total !== null ? ` · ${total} candidates` : ''}</h3>
            <Button variant="secondary" disabled={!candidates.data || ids.length === 0}
              onClick={() => void assign(splitEvenly(ids, (candidates.data ?? []).map((c) => c.userId)), 'Candidates split between the proctors.')}>
              Split candidates evenly
            </Button>
          </div>
          {needed > ids.length ? <div className="mb-3"><Alert tone="warning">At least {needed} proctors are needed to keep everyone at or below {LIVE_HARD_CAP}.</Alert></div> : null}
          <ul className="space-y-1 text-sm">
            {coverage.map((a) => (
              <li key={a.proctorId} className="flex items-center justify-between">
                <span>{a.proctorName ?? a.proctorId}{a.candidateIds.length === 0 ? ' (whole exam)' : ''}</span>
                <span className={a.covers !== null && a.covers > LIVE_HARD_CAP ? 'font-semibold text-red-700'
                  : a.covers !== null && a.covers > LIVE_RECOMMENDED ? 'font-semibold text-amber-700' : 'text-slate-600'}>
                  {a.covers ?? '…'} candidates
                </span>
              </li>
            ))}
          </ul>
        </div>
      ) : null}
    </Card>
  );
}

function Results({ exam }: { exam: ExamView }) {
  const dashboard = useQuery({ queryKey: ['exams', exam.id, 'dashboard'], queryFn: () => examsApi.dashboard(exam.id) });
  const flags = useQuery({ queryKey: ['exams', exam.id, 'flags'], queryFn: () => examsApi.flagSummary(exam.id) });
  const [regrade, setRegrade] = useState<Dashboard['items'][number] | null>(null);
  const [exportError, setExportError] = useState<string | null>(null);
  if (dashboard.isPending) {
    return <Spinner />;
  }
  const d = dashboard.data;
  if (!d) {
    return <Alert>Could not load the results.</Alert>;
  }
  const peak = Math.max(1, ...d.scores.histogramByTenPercent);
  const download = async (includeInvalidated: boolean) => {
    setExportError(null);
    try {
      await examsApi.downloadCsv(exam.id, includeInvalidated);
    } catch {
      setExportError('The export failed.');
    }
  };
  return (
    <div className="space-y-6">
      <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-5">
        <Stat label="Graded" value={d.scores.graded} />
        <Stat label="Average" value={d.scores.mean ?? '—'} sub={`of ${d.scores.maxPossible}`} />
        <Stat label="Median" value={d.scores.median ?? '—'} />
        <Stat label="Absent" value={d.absent} />
        <Stat label="Under review" value={d.withheld} sub={d.invalidated ? `${d.invalidated} invalidated` : undefined} />
      </div>

      <div className="grid gap-6 lg:grid-cols-2">
        <Card title="Score distribution" actions={<div className="flex gap-2">
          <Button variant="secondary" onClick={() => void download(false)}>Export CSV</Button>
        </div>}>
          {exportError ? <Alert>{exportError}</Alert> : null}
          <div className="flex h-40 items-end gap-1" role="img" aria-label="Number of candidates per 10% score band">
            {d.scores.histogramByTenPercent.map((n, i) => (
              <div key={i} className="flex flex-1 flex-col items-center gap-1">
                <span className="text-xs text-slate-600">{n || ''}</span>
                <div className="w-full rounded-t bg-emerald-500" style={{ height: `${(n / peak) * 120}px` }} />
                <span className="text-[10px] text-slate-500">{i * 10}%</span>
              </div>
            ))}
          </div>
        </Card>
        <Card title="Attempts and flags">
          <dl className="mb-4 flex flex-wrap gap-2 text-xs">
            {Object.entries(d.attemptsByState).map(([state, n]) => <Tag key={state}>{state.replaceAll('_', ' ').toLowerCase()}: {n}</Tag>)}
          </dl>
          {flags.data && flags.data.flagsByCode.length > 0 ? (
            <ul className="space-y-1 text-sm">
              {flags.data.flagsByCode.map((f) => (
                <li key={f.code} className="flex justify-between"><span>{f.code.replaceAll('_', ' ').toLowerCase()}</span><span className="font-semibold">{f.flags}</span></li>
              ))}
            </ul>
          ) : <p className="text-sm text-slate-600">No proctoring flags.</p>}
          {flags.data ? (
            <p className="mt-3 text-xs text-slate-500">
              Review cases: {Object.entries(flags.data.casesByStatus).map(([s, n]) => `${n} ${s.replaceAll('_', ' ').toLowerCase()}`).join(', ') || 'none'} ·{' '}
              <Link to={`/review?examId=${exam.id}`} className="text-emerald-700 hover:underline">open review queue</Link>
            </p>
          ) : null}
        </Card>
      </div>

      <Card title="Questions">
        <p className="mb-3 text-sm text-slate-600">Difficulty is the average share of marks earned (higher is easier). Discrimination compares the top and bottom 27% of candidates; low or negative values suggest a faulty question or key.</p>
        <Table head={['Question', 'Responses', 'Difficulty', 'Discrimination', '']}>
          {d.items.map((item) => (
            <tr key={`${item.paperItemId}-${item.questionVersionId}`}>
              <td className="px-4 py-2"><QuestionStem id={item.questionVersionId} /></td>
              <td className="px-4 py-2">{item.responses}</td>
              <td className="px-4 py-2">{Math.round(item.difficulty * 100)}%</td>
              <td className={`px-4 py-2 ${item.discrimination !== null && item.discrimination < 0.1 ? 'font-semibold text-red-700' : ''}`}>
                {item.discrimination ?? '—'}
              </td>
              <td className="px-4 py-2 text-right">
                <button type="button" className="text-sm font-medium text-emerald-700 hover:underline" onClick={() => setRegrade(item)}>Regrade</button>
              </td>
            </tr>
          ))}
        </Table>
      </Card>
      {regrade ? <RegradeDialog exam={exam} item={regrade} onClose={() => setRegrade(null)} /> : null}
    </div>
  );
}

function Stat({ label, value, sub }: { label: string; value: number | string; sub?: string }) {
  return (
    <div className="rounded-md border border-slate-200 bg-white p-4">
      <div className="text-xs font-semibold uppercase tracking-wide text-slate-500">{label}</div>
      <div className="mt-1 text-2xl font-bold text-slate-900">{value}</div>
      {sub ? <div className="text-xs text-slate-500">{sub}</div> : null}
    </div>
  );
}

function QuestionStem({ id }: { id: string }) {
  const q = useQuery({ queryKey: ['questions', id], queryFn: () => authoringApi.question(id) });
  const stem = q.data?.stem ?? '…';
  return <span className="line-clamp-2">{stem.length > 140 ? `${stem.slice(0, 140)}…` : stem}</span>;
}

/** PRD GRD-6: an exam-scoped correction of the key and/or the scoring; affected attempts are re-scored. */
function RegradeDialog({ exam, item, onClose }: { exam: ExamView; item: Dashboard['items'][number]; onClose: () => void }) {
  const client = useQueryClient();
  const question = useQuery({ queryKey: ['questions', item.questionVersionId], queryFn: () => authoringApi.question(item.questionVersionId) });
  const [payload, setPayload] = useState<Payload | null>(null);
  const [fixKey, setFixKey] = useState(true);
  const [fixRule, setFixRule] = useState(false);
  const [marks, setMarks] = useState(1);
  const [negative, setNegative] = useState(0);
  const [policy, setPolicy] = useState('ALL_OR_NOTHING');
  const [reason, setReason] = useState('');
  const [result, setResult] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const current = payload ?? question.data?.payload ?? null;
  const submit = async () => {
    setError(null);
    try {
      const r = await examsApi.regrade(exam.id, {
        paperItemId: item.paperItemId, questionId: item.questionVersionId,
        payloadOverride: fixKey ? current : null,
        ruleOverride: fixRule ? { marks, negativeMarks: negative, multiPolicy: policy } : null,
        reason: reason.trim(),
      });
      setResult(`Regraded ${r.regraded} of ${r.affectedAttempts} affected attempts. Candidates whose results were released are notified.`);
      await client.invalidateQueries({ queryKey: ['exams', exam.id, 'dashboard'] });
    } catch (e) {
      setError(e instanceof ApiError ? [e.message, ...e.errors.map((x) => x.message)].join(' · ') : 'Regrade failed.');
    }
  };
  return (
    <Modal title="Regrade question" onClose={onClose} wide
      actions={result ? <Button onClick={onClose}>Done</Button> : <>
        <Button variant="secondary" onClick={onClose}>Cancel</Button>
        <Button onClick={() => void submit()} disabled={!reason.trim() || (!fixKey && !fixRule)}>Regrade</Button>
      </>}>
      {result ? <Alert tone="success">{result}</Alert> : (
        <div className="space-y-4">
          <p className="text-sm text-slate-600">The original question stays unchanged; the correction applies to this exam only, and every score change is recorded.</p>
          <label className="flex items-center gap-2 text-sm font-medium">
            <input type="checkbox" className="h-4 w-4 accent-emerald-600" checked={fixKey} onChange={(e) => setFixKey(e.target.checked)} />
            Correct the answer key
          </label>
          {fixKey && current ? <PayloadEditor payload={current} onChange={setPayload} readOnly={false} errorFor={() => null} /> : null}
          {fixKey && !current ? <Spinner /> : null}
          <label className="flex items-center gap-2 text-sm font-medium">
            <input type="checkbox" className="h-4 w-4 accent-emerald-600" checked={fixRule} onChange={(e) => setFixRule(e.target.checked)} />
            Change the scoring
          </label>
          {fixRule ? (
            <div className="flex flex-wrap gap-3">
              <Field label="Marks" className="w-24"><input type="number" min="0.25" step="0.25" className={INPUT} value={marks} onChange={(e) => setMarks(Number(e.target.value))} /></Field>
              <Field label="Negative" className="w-24"><input type="number" min="0" step="0.25" className={INPUT} value={negative} onChange={(e) => setNegative(Number(e.target.value))} /></Field>
              <Field label="Multi-select scoring" className="w-48">
                <select className={INPUT} value={policy} onChange={(e) => setPolicy(e.target.value)}>
                  <option value="ALL_OR_NOTHING">All or nothing</option>
                  <option value="PARTIAL">Partial credit</option>
                </select>
              </Field>
            </div>
          ) : null}
          <Field label="Reason" hint="Recorded in every affected candidate's score history">
            <input className={INPUT} value={reason} onChange={(e) => setReason(e.target.value)} maxLength={500} />
          </Field>
          {error ? <Alert>{error}</Alert> : null}
        </div>
      )}
    </Modal>
  );
}

/** PRD SAV-5: answers that arrived after the deadline; the examiner accepts (re-scores) or ignores them. */
function LateAnswers({ exam }: { exam: ExamView }) {
  const client = useQueryClient();
  const late = useQuery({ queryKey: ['exams', exam.id, 'late'], queryFn: () => examsApi.lateAnswers(exam.id) });
  const [error, setError] = useState<string | null>(null);
  const decide = async (attemptId: string, lateId: string, decision: 'ACCEPTED' | 'IGNORED') => {
    setError(null);
    try {
      await examsApi.decideLate(attemptId, lateId, decision);
      await client.invalidateQueries({ queryKey: ['exams', exam.id, 'late'] });
    } catch (e) {
      setError(e instanceof ApiError ? e.message : 'The decision failed.');
    }
  };
  if (late.isPending) {
    return <Spinner />;
  }
  return (
    <div className="space-y-4">
      {error ? <Alert>{error}</Alert> : null}
      {late.data?.length === 0 ? <Alert tone="info">No answers arrived after the deadline.</Alert> : (
        <Table head={['Received', 'Attempt', 'Item', 'Answer', 'Decision', '']}>
          {(late.data ?? []).map((l) => (
            <tr key={l.id}>
              <td className="px-4 py-2">{formatDateTime(l.receivedAt)}</td>
              <td className="px-4 py-2 font-mono text-xs">{l.attemptId.slice(0, 8)}</td>
              <td className="px-4 py-2 font-mono text-xs">{l.itemKey.slice(-12)}</td>
              <td className="max-w-xs truncate px-4 py-2 font-mono text-xs">{JSON.stringify(l.payload)}</td>
              <td className="px-4 py-2"><Tag tone={l.decision === 'ACCEPTED' ? 'green' : l.decision === 'IGNORED' ? 'neutral' : 'amber'}>{l.decision.toLowerCase()}</Tag></td>
              <td className="space-x-3 px-4 py-2 text-right text-sm">
                {l.decision === 'PENDING' ? <>
                  <button type="button" className="font-medium text-emerald-700 hover:underline" onClick={() => void decide(l.attemptId, l.id, 'ACCEPTED')}>Accept</button>
                  <button type="button" className="font-medium text-slate-600 hover:underline" onClick={() => void decide(l.attemptId, l.id, 'IGNORED')}>Ignore</button>
                </> : null}
              </td>
            </tr>
          ))}
        </Table>
      )}
    </div>
  );
}
