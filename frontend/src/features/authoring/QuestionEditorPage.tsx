import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useMemo, useState } from 'react';
import { Link, useNavigate, useParams, useSearchParams } from 'react-router';
import { Alert, Button, Card, ConfirmDialog, Field, INPUT, Spinner, Tag } from '@/components/ui';
import { QuestionView } from '@/features/exam-runtime/QuestionView';
import { useMe } from '@/features/auth/session';
import { ApiError, type FieldError } from '@/lib/api/client';
import type { Item } from '@/lib/api/types';
import { authoringApi, useBank, useQuestion } from './api';
import { ExaminerShell, PageHeading } from '@/components/WorkspaceShell';
import {
  emptyPayload,
  emptyQuestion,
  localProblems,
  parseTags,
  toInput,
  TYPE_LABELS,
  typeOf,
  type Difficulty,
  type Question,
  type QuestionInput,
  type QuestionType,
} from './model';
import { PayloadEditor } from './PayloadEditor';

/** PRD QB-1..5: write, version and publish a question; preview it as candidates will see it. */
export function QuestionEditorPage() {
  const { questionId } = useParams();
  const [params] = useSearchParams();
  const loaded = useQuestion(questionId);
  if (questionId && loaded.isPending) {
    return <ExaminerShell><Spinner /></ExaminerShell>;
  }
  if (questionId && !loaded.data) {
    return <ExaminerShell><Alert>Could not load this question.</Alert></ExaminerShell>;
  }
  return <Editor key={loaded.data?.id ?? 'new'} question={loaded.data ?? null} bankId={loaded.data?.bankId ?? params.get('bank') ?? ''} />;
}

function Editor({ question, bankId }: { question: Question | null; bankId: string }) {
  const navigate = useNavigate();
  const client = useQueryClient();
  const me = useMe();
  const bank = useBank(bankId);
  const [input, setInput] = useState<QuestionInput>(() => (question ? toInput(question) : emptyQuestion()));
  const [tagText, setTagText] = useState(() => (question?.tags ?? []).join(', '));
  const [errors, setErrors] = useState<FieldError[]>([]);
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [dirty, setDirty] = useState(false);
  const [confirmArchive, setConfirmArchive] = useState(false);

  const owner = bank.data ? bank.data.ownerId === me.data?.id : true;
  const editable = owner && (!question || question.status === 'DRAFT');
  const type = typeOf(input.payload);
  const errorFor = (field: string) => errors.find((e) => e.field === field)?.message ?? null;

  const update = (patch: Partial<QuestionInput>) => {
    setInput((current) => ({ ...current, ...patch }));
    setDirty(true);
  };

  /** Saves the draft; returns the saved question or null when validation failed. */
  const save = async (): Promise<Question | null> => {
    const next = { ...input, tags: parseTags(tagText) };
    const local = localProblems(next);
    if (local.length > 0) {
      setErrors(local);
      return null;
    }
    setErrors([]);
    try {
      const saved = question ? await authoringApi.updateQuestion(question.id, next) : await authoringApi.createQuestion(bankId, next);
      setDirty(false);
      client.setQueryData(['questions', saved.id], saved);
      await client.invalidateQueries({ queryKey: ['banks', bankId, 'questions'] });
      if (!question) {
        navigate(`/author/questions/${saved.id}`, { replace: true });
      }
      return saved;
    } catch (error) {
      setErrors(error instanceof ApiError && error.errors.length ? error.errors
        : [{ field: '', message: error instanceof ApiError ? error.message : 'Saving failed. Check your connection.' }]);
      return null;
    }
  };

  const run = async (action: () => Promise<void>) => {
    setBusy(true);
    setNotice(null);
    try {
      await action();
    } finally {
      setBusy(false);
    }
  };

  const publish = () => run(async () => {
    const saved = dirty || !question ? await save() : question;
    if (!saved) {
      return;
    }
    try {
      const published = await authoringApi.publish(saved.id);
      client.setQueryData(['questions', published.id], published);
      await client.invalidateQueries({ queryKey: ['questions', 'lineage', published.lineageId] });
      await client.invalidateQueries({ queryKey: ['banks', bankId, 'questions'] });
      setNotice('Published. This version can no longer change; create a new version to edit it.');
      if (!question) {
        navigate(`/author/questions/${published.id}`, { replace: true });
      }
    } catch (error) {
      setErrors(error instanceof ApiError && error.errors.length ? error.errors
        : [{ field: '', message: error instanceof ApiError ? error.message : 'Publishing failed.' }]);
    }
  });

  const newVersion = () => run(async () => {
    if (!question) {
      return;
    }
    try {
      const draft = await authoringApi.newDraft(question.lineageId);
      await client.invalidateQueries({ queryKey: ['questions', 'lineage', question.lineageId] });
      navigate(`/author/questions/${draft.id}`);
    } catch (error) {
      setErrors([{ field: '', message: error instanceof ApiError ? error.message : 'Could not create a new version.' }]);
    }
  });

  const archive = () => run(async () => {
    setConfirmArchive(false);
    if (!question) {
      return;
    }
    const archived = await authoringApi.archive(question.id);
    client.setQueryData(['questions', archived.id], archived);
    await client.invalidateQueries({ queryKey: ['banks', bankId, 'questions'] });
  });

  const generalErrors = errors.filter((e) => !['stem', 'defaultMarks'].includes(e.field) && !e.field.startsWith('payload.'));

  return (
    <ExaminerShell>
      <PageHeading
        crumb={<>
          <Link to="/author/banks" className="hover:underline">Library</Link>
          {' / '}
          <Link to={`/author/banks/${bankId}`} className="hover:underline">{bank.data?.name ?? 'Bank'}</Link>
        </>}
        title={question ? `Question v${question.versionNo}` : 'New question'}
        actions={<>
          {editable ? <Button variant="secondary" onClick={() => void run(async () => { if (await save()) { setNotice('Draft saved.'); } })} disabled={busy}>Save draft</Button> : null}
          {editable ? <Button onClick={() => void publish()} disabled={busy}>Publish</Button> : null}
          {owner && question?.status === 'PUBLISHED' ? <Button onClick={() => void newVersion()} disabled={busy}>Create new version</Button> : null}
          {owner && question?.status === 'PUBLISHED' ? <Button variant="secondary" onClick={() => setConfirmArchive(true)} disabled={busy}>Archive</Button> : null}
        </>} />

      {notice ? <div className="mb-4"><Alert tone="success">{notice}</Alert></div> : null}
      {generalErrors.length > 0 ? (
        <div className="mb-4"><Alert>{generalErrors.map((e) => (e.field ? `${e.field}: ${e.message}` : e.message)).join(' · ')}</Alert></div>
      ) : null}
      {!owner ? <div className="mb-4"><Alert tone="info">Read only: this question belongs to another examiner's bank.</Alert></div> : null}
      {owner && question && question.status !== 'DRAFT' ? (
        <div className="mb-4"><Alert tone="info">Version {question.versionNo} is {question.status.toLowerCase()} and immutable. Create a new version to make changes.</Alert></div>
      ) : null}

      {confirmArchive ? (
        <ConfirmDialog title="Archive this version?" confirmLabel="Archive" danger
          body="Papers that already use it keep it. It can no longer be added to new papers."
          onConfirm={() => void archive()} onCancel={() => setConfirmArchive(false)} />
      ) : null}
      <div className="grid gap-6 lg:grid-cols-[1fr_22rem]">
        <div className="space-y-6">
          <Card title="Question">
            <div className="space-y-4">
              <Field label="Type">
                <select className={INPUT} value={type} disabled={!editable || Boolean(question)}
                  onChange={(e) => update({ payload: emptyPayload(e.target.value as QuestionType, input.payload) })}>
                  {(Object.keys(TYPE_LABELS) as QuestionType[]).map((t) => <option key={t} value={t}>{TYPE_LABELS[t]}</option>)}
                </select>
              </Field>
              <Field label="Question text" error={errorFor('stem')}>
                <textarea className={`${INPUT} font-normal`} rows={6} value={input.stem} disabled={!editable}
                  onChange={(e) => update({ stem: e.target.value })} placeholder="What do candidates need to answer?" />
              </Field>
              <div className="grid gap-4 md:grid-cols-3">
                <Field label="Difficulty">
                  <select className={INPUT} value={input.difficulty} disabled={!editable}
                    onChange={(e) => update({ difficulty: e.target.value as Difficulty })}>
                    <option value="EASY">Easy</option>
                    <option value="MEDIUM">Medium</option>
                    <option value="HARD">Hard</option>
                  </select>
                </Field>
                <Field label="Default marks" error={errorFor('defaultMarks')}>
                  <input type="number" min="0.25" step="0.25" className={INPUT} value={input.defaultMarks} disabled={!editable}
                    onChange={(e) => update({ defaultMarks: Number(e.target.value) })} />
                </Field>
                <Field label="Tags" hint="Comma or space separated">
                  <input className={INPUT} value={tagText} disabled={!editable}
                    onChange={(e) => { setTagText(e.target.value); setDirty(true); }} placeholder="arrays, java" />
                </Field>
              </div>
            </div>
          </Card>
          <Card title="Answer">
            <PayloadEditor payload={input.payload} onChange={(payload) => update({ payload })} readOnly={!editable} errorFor={errorFor} />
          </Card>
        </div>

        <div className="space-y-6">
          {question ? <StatusCard question={question} /> : null}
          {question ? <PreviewCard question={question} stale={dirty} /> : (
            <Card title="Candidate preview"><p className="text-sm text-slate-600">Save the draft to see how candidates will see it.</p></Card>
          )}
          {question ? <VersionsCard question={question} /> : null}
        </div>
      </div>
    </ExaminerShell>
  );
}

function StatusCard({ question }: { question: Question }) {
  const tone = question.status === 'PUBLISHED' ? 'green' : question.status === 'DRAFT' ? 'amber' : 'neutral';
  return (
    <Card title="Status">
      <dl className="space-y-2 text-sm">
        <div className="flex justify-between"><dt className="text-slate-600">Status</dt><dd><Tag tone={tone}>{question.status.toLowerCase()}</Tag></dd></div>
        <div className="flex justify-between"><dt className="text-slate-600">Version</dt><dd>v{question.versionNo}{question.current ? ' (latest published)' : ''}</dd></div>
        <div className="flex justify-between"><dt className="text-slate-600">Created</dt><dd>{new Date(question.createdAt).toLocaleString()}</dd></div>
        {question.publishedAt ? (
          <div className="flex justify-between"><dt className="text-slate-600">Published</dt><dd>{new Date(question.publishedAt).toLocaleString()}</dd></div>
        ) : null}
      </dl>
    </Card>
  );
}

/** PRD QB-5 preview: the candidate rendering, options in a seeded shuffle order, no key. */
function PreviewCard({ question, stale }: { question: Question; stale: boolean }) {
  const [seed, setSeed] = useState(1);
  const preview = useQuery({
    queryKey: ['questions', question.id, 'preview', seed, question.status],
    queryFn: () => authoringApi.preview(question.id, seed),
  });
  const item = useMemo<Item | null>(() => {
    const p = preview.data;
    if (!p) {
      return null;
    }
    const byId = new Map(p.view.options.map((o) => [o.id, o]));
    const ordered = p.optionOrder.length ? p.optionOrder.map((id) => byId.get(id)).filter((o) => o !== undefined) : p.view.options;
    return {
      itemKey: question.id, type: p.view.type, stem: p.view.stem, options: ordered, blankCount: p.view.blankCount,
      marks: Number(question.defaultMarks), negativeMarks: 0,
    };
  }, [preview.data, question.id, question.defaultMarks]);

  return (
    <Card title="Candidate preview" actions={
      question.type === 'MCQ_SINGLE' || question.type === 'MCQ_MULTI'
        ? <button type="button" className="text-sm font-medium text-emerald-700 hover:underline" onClick={() => setSeed((s) => s + 1)}>Reshuffle</button>
        : null
    }>
      {stale ? <p className="mb-2 text-xs text-amber-700">Unsaved changes are not in the preview yet.</p> : null}
      {preview.isPending ? <Spinner /> : null}
      {item ? (
        <div className="pointer-events-none -m-5 overflow-hidden rounded-b-md border-t border-slate-100 text-sm">
          <QuestionView item={item} number={1} payload={undefined} readOnly={false} onAnswer={() => undefined} />
        </div>
      ) : null}
    </Card>
  );
}

function VersionsCard({ question }: { question: Question }) {
  const versions = useQuery({
    queryKey: ['questions', 'lineage', question.lineageId],
    queryFn: () => authoringApi.versions(question.lineageId),
  });
  return (
    <Card title="Versions">
      {versions.isPending ? <Spinner /> : null}
      <ol className="space-y-1 text-sm">
        {[...(versions.data ?? [])].reverse().map((v) => (
          <li key={v.id} className={`flex items-center justify-between rounded px-2 py-1 ${v.id === question.id ? 'bg-emerald-50' : ''}`}>
            <Link to={`/author/questions/${v.id}`} className="text-emerald-700 hover:underline">v{v.versionNo}</Link>
            <span className="text-xs text-slate-600">{v.status.toLowerCase()}{v.current ? ' · latest' : ''}</span>
          </li>
        ))}
      </ol>
    </Card>
  );
}
