import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router';
import { ExaminerShell, PageHeading } from '@/components/WorkspaceShell';
import { Alert, Button, Card, Field, INPUT, Spinner, Tag } from '@/components/ui';
import { usePapers } from '@/features/authoring/api';
import { ApiError, type FieldError } from '@/lib/api/client';
import type { Capability } from '@/lib/api/types';
import { fromLocalInput, toLocalInput } from '@/lib/time/serverClock';
import { examsApi, type DirectoryEntry, type ExamInput, type ExamView, type ReleaseMode, type Visibility } from './api';

/** PRD EXM-2: live proctoring needs webcam and screen share, so they switch together. */
export function toggleCapability(current: Capability[], id: Capability): Capability[] {
  const on = !current.includes(id);
  let next = on ? [...current, id] : current.filter((c) => c !== id);
  if (on && id === 'LIVE_PROCTORING') {
    next = [...new Set<Capability>([...next, 'WEBCAM_REQUIRED', 'SCREEN_SHARE_REQUIRED'])];
  }
  if (!on && (id === 'WEBCAM_REQUIRED' || id === 'SCREEN_SHARE_REQUIRED')) {
    next = next.filter((c) => c !== 'LIVE_PROCTORING');
  }
  return next;
}

const CAPABILITIES: { id: Capability; label: string; hint: string; available: boolean }[] = [
  { id: 'LOCKDOWN', label: 'Fullscreen lockdown', hint: 'Fullscreen, tab and clipboard monitoring', available: true },
  { id: 'SCREEN_SHARE_REQUIRED', label: 'Entire-screen share', hint: 'Candidates must share their whole screen', available: true },
  { id: 'WEBCAM_REQUIRED', label: 'Webcam', hint: 'Camera on, baseline photo at the check', available: true },
  { id: 'LIVE_PROCTORING', label: 'Live proctoring', hint: 'Assigned proctors watch webcam and screen live; needs both', available: true },
  { id: 'AI_FACE_MONITORING', label: 'AI face monitoring', hint: 'Future release', available: false },
  { id: 'EVIDENCE_SNAPSHOTS', label: 'Evidence snapshots', hint: 'Future release', available: false },
];

function defaults(): ExamInput {
  const start = new Date(Date.now() + 24 * 3600_000);
  start.setMinutes(0, 0, 0);
  const iso = (offsetMinutes: number) => new Date(start.getTime() + offsetMinutes * 60_000).toISOString();
  return {
    title: '', instructions: null, paperId: '', cohortIds: [], candidateIds: [],
    entryOpensAt: iso(0), entryClosesAt: iso(30), hardCloseAt: iso(120), durationMinutes: 60, accessCode: null,
    capabilities: ['LOCKDOWN'], spotlightEnabled: false, spotlightRadiusPx: 120, resultReleaseMode: 'MANUAL',
    resultVisibility: 'SCORE_ONLY', floorTotalAtZero: false, snapshotLeadMinutes: 30, maxPauseMinutes: 15,
    evidenceRetentionDays: 90,
  };
}

function fromView(exam: ExamView): ExamInput {
  return {
    title: exam.title, instructions: exam.instructions, paperId: exam.paperId, cohortIds: exam.cohortIds,
    candidateIds: exam.candidateIds, entryOpensAt: exam.entryOpensAt, entryClosesAt: exam.entryClosesAt,
    hardCloseAt: exam.hardCloseAt, durationMinutes: exam.durationMinutes, accessCode: null, capabilities: exam.capabilities,
    spotlightEnabled: exam.spotlightEnabled, spotlightRadiusPx: exam.spotlightRadiusPx, resultReleaseMode: exam.resultReleaseMode,
    resultVisibility: exam.resultVisibility, floorTotalAtZero: exam.floorTotalAtZero, snapshotLeadMinutes: exam.snapshotLeadMinutes,
    maxPauseMinutes: exam.maxPauseMinutes, evidenceRetentionDays: exam.evidenceRetentionDays,
  };
}

/** PRD EXM-1/2/3/7: create or edit a DRAFT exam. */
export function ExamFormPage() {
  const { examId } = useParams();
  const exam = useQuery({ queryKey: ['exams', examId], queryFn: () => examsApi.get(examId ?? ''), enabled: Boolean(examId) });
  if (examId && exam.isPending) {
    return <ExaminerShell><Spinner /></ExaminerShell>;
  }
  if (examId && !exam.data) {
    return <ExaminerShell><Alert>Could not load this exam.</Alert></ExaminerShell>;
  }
  return <Form key={exam.data?.id ?? 'new'} exam={exam.data ?? null} />;
}

function Form({ exam }: { exam: ExamView | null }) {
  const navigate = useNavigate();
  const client = useQueryClient();
  const papers = usePapers();
  const cohorts = useQuery({ queryKey: ['directory', 'cohorts'], queryFn: examsApi.cohorts });
  const [input, setInput] = useState<ExamInput>(() => (exam ? fromView(exam) : defaults()));
  const [individuals, setIndividuals] = useState<DirectoryEntry[]>([]);
  const [changeCode, setChangeCode] = useState(!exam);
  const [errors, setErrors] = useState<FieldError[]>([]);
  const [busy, setBusy] = useState(false);
  const set = (patch: Partial<ExamInput>) => setInput((current) => ({ ...current, ...patch }));
  const errorText = errors.map((e) => (e.field ? `${e.field}: ${e.message}` : e.message));

  const save = async () => {
    setBusy(true);
    setErrors([]);
    try {
      const body = { ...input, accessCode: changeCode ? (input.accessCode ?? '') : null };
      const saved = exam ? await examsApi.update(exam.id, body) : await examsApi.create(body);
      client.setQueryData(['exams', saved.id], saved);
      await client.invalidateQueries({ queryKey: ['exams'], exact: true });
      navigate(`/author/exams/${saved.id}`);
    } catch (error) {
      setErrors(error instanceof ApiError
        ? error.errors.length ? error.errors : [{ field: '', message: error.message }]
        : [{ field: '', message: 'Saving failed. Check your connection.' }]);
    } finally {
      setBusy(false);
    }
  };

  const toggle = <T,>(list: T[], value: T) => (list.includes(value) ? list.filter((v) => v !== value) : [...list, value]);

  return (
    <ExaminerShell>
      <PageHeading
        crumb={<Link to="/author/exams" className="hover:underline">Exams</Link>}
        title={exam ? `Edit ${exam.title}` : 'New exam'}
        actions={<>
          <Button variant="secondary" onClick={() => navigate(exam ? `/author/exams/${exam.id}` : '/author/exams')}>Cancel</Button>
          <Button onClick={() => void save()} disabled={busy || !input.title.trim() || !input.paperId}>Save exam</Button>
        </>} />
      {errorText.length ? <div className="mb-4"><Alert>{errorText.join(' · ')}</Alert></div> : null}

      <div className="space-y-6">
        <Card title="Basics">
          <div className="grid gap-4 md:grid-cols-2">
            <Field label="Title"><input className={INPUT} value={input.title} maxLength={200} onChange={(e) => set({ title: e.target.value })} /></Field>
            <Field label="Paper" hint="Your papers; the paper freezes when the exam is published">
              <select className={INPUT} value={input.paperId} onChange={(e) => set({ paperId: e.target.value })}>
                <option value="">Choose a paper</option>
                {(papers.data ?? []).filter((p) => !p.archivedAt || p.id === input.paperId).map((p) => <option key={p.id} value={p.id}>{p.title} ({p.itemCount} questions, {p.totalMarks} marks)</option>)}
              </select>
            </Field>
          </div>
          <Field label="Instructions" hint="Shown to candidates before they start" className="mt-4">
            <textarea className={INPUT} rows={3} value={input.instructions ?? ''} onChange={(e) => set({ instructions: e.target.value || null })} />
          </Field>
        </Card>

        <Card title="Candidates">
          <p className="mb-3 text-sm text-fg-muted">Cohort members are added when you publish; students who join a cohort later are added automatically until entry closes.</p>
          <div className="mb-4 grid gap-2 sm:grid-cols-2 lg:grid-cols-3">
            {(cohorts.data ?? []).map((c) => (
              <label key={c.id} className={`flex cursor-pointer items-center gap-2 rounded border px-3 py-2 text-sm
                ${input.cohortIds.includes(c.id) ? 'border-accent bg-accent-tint' : 'border-line-strong'}`}>
                <input type="checkbox" className="h-4 w-4 accent-accent" checked={input.cohortIds.includes(c.id)}
                  onChange={() => set({ cohortIds: toggle(input.cohortIds, c.id) })} />
                <span className="font-medium">{c.code}</span><span className="truncate text-fg-muted">{c.name}</span>
                <span className="ml-auto text-xs text-fg-subtle">{c.memberCount}</span>
              </label>
            ))}
            {cohorts.data?.length === 0 ? <p className="text-sm text-fg-subtle">No cohorts exist yet; an admin creates them.</p> : null}
          </div>
          <PeoplePicker role="STUDENT" label="Individual students"
            selectedIds={input.candidateIds} known={individuals}
            onAdd={(p) => { setIndividuals((k) => [...k, p]); set({ candidateIds: [...input.candidateIds, p.id] }); }}
            onRemove={(id) => set({ candidateIds: input.candidateIds.filter((x) => x !== id) })} />
        </Card>

        <Card title="Schedule">
          <div className="grid gap-4 md:grid-cols-4">
            <Field label="Entry opens" hint="Earliest start (T0)">
              <input type="datetime-local" className={INPUT} value={toLocalInput(input.entryOpensAt)} onChange={(e) => set({ entryOpensAt: fromLocalInput(e.target.value) })} />
            </Field>
            <Field label="Entry closes" hint="Latest start">
              <input type="datetime-local" className={INPUT} value={toLocalInput(input.entryClosesAt)} onChange={(e) => set({ entryClosesAt: fromLocalInput(e.target.value) })} />
            </Field>
            <Field label="Hard close" hint="Nobody writes after this (plus extra time)">
              <input type="datetime-local" className={INPUT} value={toLocalInput(input.hardCloseAt)} onChange={(e) => set({ hardCloseAt: fromLocalInput(e.target.value) })} />
            </Field>
            <Field label="Duration (minutes)">
              <input type="number" min="1" max="1440" className={INPUT} value={input.durationMinutes} onChange={(e) => set({ durationMinutes: Number(e.target.value) })} />
            </Field>
          </div>
          <div className="mt-4 grid gap-4 md:grid-cols-2">
            <div>
              {exam?.accessCodeSet && !changeCode ? (
                <div className="flex items-center gap-3 text-sm">
                  <Tag tone="green">Access code set</Tag>
                  <button type="button" className="font-medium text-accent-text hover:underline" onClick={() => setChangeCode(true)}>Change or remove</button>
                </div>
              ) : (
                <Field label="Access code" hint="Optional, 4-32 characters; empty for none">
                  <input className={INPUT} value={input.accessCode ?? ''} autoComplete="off" onChange={(e) => set({ accessCode: e.target.value })} />
                </Field>
              )}
            </div>
          </div>
        </Card>

        <Card title="Proctoring">
          <div className="grid gap-2 sm:grid-cols-2 lg:grid-cols-3">
            {CAPABILITIES.map((c) => (
              <label key={c.id} className={`flex items-start gap-3 rounded border px-3 py-2 text-sm
                ${!c.available ? 'cursor-not-allowed opacity-50' : 'cursor-pointer'}
                ${input.capabilities.includes(c.id) ? 'border-accent bg-accent-tint' : 'border-line-strong'}`}>
                <input type="checkbox" className="mt-0.5 h-4 w-4 accent-accent" disabled={!c.available}
                  checked={input.capabilities.includes(c.id)} onChange={() => set({ capabilities: toggleCapability(input.capabilities, c.id) })} />
                <span><span className="block font-medium">{c.label}</span><span className="text-xs text-fg-subtle">{c.hint}</span></span>
              </label>
            ))}
          </div>
          <div className="mt-4 flex flex-wrap items-end gap-4">
            <label className="flex items-center gap-2 text-sm">
              <input type="checkbox" className="h-4 w-4 accent-accent" checked={input.spotlightEnabled} onChange={(e) => set({ spotlightEnabled: e.target.checked })} />
              Cursor spotlight on multiple-choice questions
            </label>
            {input.spotlightEnabled ? (
              <Field label="Spotlight radius (px)" className="w-40">
                <input type="number" min="80" max="200" className={INPUT} value={input.spotlightRadiusPx} onChange={(e) => set({ spotlightRadiusPx: Number(e.target.value) })} />
              </Field>
            ) : null}
            <Field label="Max pause (min)" className="w-36">
              <input type="number" min="1" max="60" className={INPUT} value={input.maxPauseMinutes} onChange={(e) => set({ maxPauseMinutes: Number(e.target.value) })} />
            </Field>
            <Field label="Prepare papers (min before)" className="w-48">
              <input type="number" min="10" max="120" className={INPUT} value={input.snapshotLeadMinutes} onChange={(e) => set({ snapshotLeadMinutes: Number(e.target.value) })} />
            </Field>
          </div>
        </Card>

        <Card title="Results">
          <div className="grid gap-4 md:grid-cols-3">
            <Field label="Release">
              <select className={INPUT} value={input.resultReleaseMode} onChange={(e) => set({ resultReleaseMode: e.target.value as ReleaseMode })}>
                <option value="MANUAL">When I release them</option>
                <option value="AT_HARD_CLOSE">Automatically when the exam closes</option>
                <option value="AFTER_REVIEW">Automatically after all reviews</option>
              </select>
            </Field>
            <Field label="Candidates see">
              <select className={INPUT} value={input.resultVisibility} onChange={(e) => set({ resultVisibility: e.target.value as Visibility })}>
                <option value="SCORE_ONLY">Score only</option>
                <option value="SECTION_BREAKDOWN">Score per section</option>
                <option value="FULL_REVIEW">Full review with correct answers</option>
              </select>
            </Field>
            <Field label="Evidence kept (days after release)">
              <input type="number" min="30" max="180" className={INPUT} value={input.evidenceRetentionDays} onChange={(e) => set({ evidenceRetentionDays: Number(e.target.value) })} />
            </Field>
          </div>
          <label className="mt-4 flex items-center gap-2 text-sm">
            <input type="checkbox" className="h-4 w-4 accent-accent" checked={input.floorTotalAtZero} onChange={(e) => set({ floorTotalAtZero: e.target.checked })} />
            Never show a total below zero (negative marking)
          </label>
        </Card>
      </div>
    </ExaminerShell>
  );
}

/** Search the directory and add people by name (no emails are exposed, NFR-7). */
export function PeoplePicker({ role, label, selectedIds, known, onAdd, onRemove }: {
  role: 'STUDENT' | 'PROCTOR';
  label: string;
  selectedIds: string[];
  known: DirectoryEntry[];
  onAdd: (person: DirectoryEntry) => void;
  onRemove: (id: string) => void;
}) {
  const [q, setQ] = useState('');
  const [submitted, setSubmitted] = useState('');
  const results = useQuery({
    queryKey: ['directory', role, submitted],
    queryFn: () => examsApi.directory(role, submitted),
    enabled: submitted.length >= 2,
  });
  const name = (id: string) => known.find((p) => p.id === id)?.fullName ?? `${id.slice(0, 8)}…`;
  return (
    <div>
      <span className="mb-1 block text-sm font-medium text-fg">{label}</span>
      <div className="mb-2 flex flex-wrap gap-2">
        {selectedIds.map((id) => (
          <span key={id} className="inline-flex items-center gap-1 rounded bg-raised px-2 py-1 text-sm">
            {name(id)}
            <button type="button" aria-label={`Remove ${name(id)}`} className="text-fg-subtle hover:text-danger" onClick={() => onRemove(id)}>×</button>
          </span>
        ))}
        {selectedIds.length === 0 ? <span className="text-sm text-fg-subtle">None</span> : null}
      </div>
      <div className="flex max-w-md gap-2">
        <input className={INPUT} value={q} placeholder="Search by name or ID" aria-label={`Search ${label}`}
          onChange={(e) => setQ(e.target.value)}
          onKeyDown={(e) => { if (e.key === 'Enter') { e.preventDefault(); setSubmitted(q.trim()); } }} />
        <Button variant="secondary" onClick={() => setSubmitted(q.trim())}>Search</Button>
      </div>
      {results.data ? (
        <ul className="mt-2 max-w-md divide-y divide-line rounded border border-line bg-surface">
          {results.data.items.filter((p) => !selectedIds.includes(p.id)).map((p) => (
            <li key={p.id} className="flex items-center justify-between px-3 py-2 text-sm">
              <span>{p.fullName}{p.externalId ? <span className="ml-2 text-xs text-fg-subtle">{p.externalId}</span> : null}</span>
              <button type="button" className="font-medium text-accent-text hover:underline" onClick={() => onAdd(p)}>Add</button>
            </li>
          ))}
          {results.data.items.length === 0 ? <li className="px-3 py-2 text-sm text-fg-subtle">No matches</li> : null}
        </ul>
      ) : null}
    </div>
  );
}
