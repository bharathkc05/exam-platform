import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router';
import { Alert, Button, Card, Field, FILTER, INPUT, Modal, Spinner, Tag } from '@/components/ui';
import { ApiError, type FieldError } from '@/lib/api/client';
import { authoringApi, useBanks, useQuestion } from './api';
import { ExaminerShell, PageHeading } from '@/components/WorkspaceShell';
import {
  emptyPaper,
  emptySection,
  paperToInput,
  paperTotals,
  parseTags,
  SHORT_TYPE,
  type Difficulty,
  type MultiPolicy,
  type Paper,
  type PaperInput,
  type PaperItemInput,
  type PaperSectionInput,
  type PaperValidation,
  type QuestionSummary,
} from './model';

/** PRD PAP-1..4: build a paper from sections of FIXED questions and POOL rules, then check pool sufficiency. */
export function PaperEditorPage() {
  const { paperId } = useParams();
  const paper = useQuery({ queryKey: ['papers', paperId], queryFn: () => authoringApi.paper(paperId ?? ''), enabled: Boolean(paperId) });
  if (paperId && paper.isPending) {
    return <ExaminerShell><Spinner /></ExaminerShell>;
  }
  if (paperId && !paper.data) {
    return <ExaminerShell><Alert>Could not load this paper.</Alert></ExaminerShell>;
  }
  return <Editor key={paper.data?.id ?? 'new'} paper={paper.data ?? null} />;
}

type Picker = { section: number; kind: 'FIXED' | 'POOL' } | null;

function Editor({ paper }: { paper: Paper | null }) {
  const navigate = useNavigate();
  const client = useQueryClient();
  const [input, setInput] = useState<PaperInput>(() => (paper ? paperToInput(paper) : emptyPaper()));
  const [errors, setErrors] = useState<FieldError[]>([]);
  const [validation, setValidation] = useState<PaperValidation | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [picker, setPicker] = useState<Picker>(null);
  const [busy, setBusy] = useState(false);
  const frozen = paper?.status === 'FROZEN';
  const totals = paperTotals(input);

  const setSection = (index: number, patch: Partial<PaperSectionInput>) =>
    setInput((p) => ({ ...p, sections: p.sections.map((s, i) => (i === index ? { ...s, ...patch } : s)) }));
  const setItem = (section: number, index: number, patch: Partial<PaperItemInput>) =>
    setSection(section, { items: input.sections[section]?.items.map((it, i) => (i === index ? { ...it, ...patch } : it)) ?? [] });
  const move = <T,>(list: T[], from: number, to: number): T[] => {
    const next = [...list];
    const [moved] = next.splice(from, 1);
    if (moved !== undefined) {
      next.splice(to, 0, moved);
    }
    return next;
  };

  const save = async () => {
    setBusy(true);
    setNotice(null);
    setValidation(null);
    setErrors([]);
    try {
      const saved = paper ? await authoringApi.updatePaper(paper.id, input) : await authoringApi.createPaper(input);
      client.setQueryData(['papers', saved.id], saved);
      await client.invalidateQueries({ queryKey: ['papers'], exact: true });
      setNotice('Paper saved.');
      if (!paper) {
        navigate(`/author/papers/${saved.id}`, { replace: true });
      }
    } catch (error) {
      setErrors(error instanceof ApiError && error.errors.length ? error.errors
        : [{ field: '', message: error instanceof ApiError ? error.message : 'Saving failed.' }]);
    } finally {
      setBusy(false);
    }
  };

  const validate = async () => {
    if (!paper) {
      return;
    }
    setBusy(true);
    try {
      setValidation(await authoringApi.validatePaper(paper.id));
    } finally {
      setBusy(false);
    }
  };

  const problemsFor = (section: number, item?: number) => (validation?.problems ?? [])
    .filter((p) => p.sectionOrdinal === section + 1 && (item === undefined ? p.itemOrdinal === null : p.itemOrdinal === item + 1));

  return (
    <ExaminerShell>
      <PageHeading
        crumb={<Link to="/author/papers" className="hover:underline">Papers</Link>}
        title={paper ? paper.title : 'New paper'}
        actions={frozen ? <Tag tone="neutral">frozen: used by a published exam</Tag> : <>
          {paper ? <Button variant="secondary" onClick={() => void validate()} disabled={busy}>Check pools</Button> : null}
          <Button onClick={() => void save()} disabled={busy || !input.title.trim()}>Save paper</Button>
        </>} />

      {notice ? <div className="mb-4"><Alert tone="success">{notice}</Alert></div> : null}
      {errors.length > 0 ? (
        <div className="mb-4"><Alert>{errors.map((e) => (e.field ? `${e.field}: ${e.message}` : e.message)).join(' · ')}</Alert></div>
      ) : null}
      {validation ? (
        <div className="mb-4">
          {validation.problems.length === 0 ? <Alert tone="success">Every pool has enough questions; the paper is ready to be used in an exam.</Alert> : (
            <Alert>{validation.problems.filter((p) => p.sectionOrdinal === null).map((p) => p.message).join(' · ') || 'Some items have problems; see below.'}</Alert>
          )}
        </div>
      ) : null}

      <div className="grid gap-6 lg:grid-cols-[1fr_18rem]">
        <fieldset disabled={frozen} className="space-y-6">
          <Card title="Paper">
            <Field label="Title"><input className={INPUT} value={input.title} maxLength={200}
              onChange={(e) => setInput((p) => ({ ...p, title: e.target.value }))} /></Field>
          </Card>

          {input.sections.map((section, s) => (
            <Card key={s} title={`Section ${s + 1}`} actions={
              <div className="flex gap-1 text-sm">
                <button type="button" className="px-2 text-fg-subtle hover:text-fg disabled:opacity-30" disabled={s === 0}
                  aria-label={`Move section ${s + 1} up`} onClick={() => setInput((p) => ({ ...p, sections: move(p.sections, s, s - 1) }))}>↑</button>
                <button type="button" className="px-2 text-fg-subtle hover:text-fg disabled:opacity-30" disabled={s === input.sections.length - 1}
                  aria-label={`Move section ${s + 1} down`} onClick={() => setInput((p) => ({ ...p, sections: move(p.sections, s, s + 1) }))}>↓</button>
                <button type="button" className="px-2 text-fg-subtle hover:text-danger disabled:opacity-30" disabled={input.sections.length <= 1}
                  onClick={() => setInput((p) => ({ ...p, sections: p.sections.filter((_, i) => i !== s) }))}>Remove</button>
              </div>
            }>
              <div className="mb-4 grid gap-4 md:grid-cols-[1fr_10rem]">
                <Field label="Title"><input className={INPUT} value={section.title} onChange={(e) => setSection(s, { title: e.target.value })} /></Field>
                <Field label="Time limit (min)" hint="Empty: no section timer">
                  <input type="number" min="1" className={INPUT} value={section.durationSeconds ? section.durationSeconds / 60 : ''}
                    onChange={(e) => setSection(s, { durationSeconds: e.target.value ? Math.round(Number(e.target.value) * 60) : null })} />
                </Field>
              </div>
              <Field label="Instructions" hint="Optional, shown at the start of the section" className="mb-4">
                <textarea className={INPUT} rows={2} value={section.instructions ?? ''}
                  onChange={(e) => setSection(s, { instructions: e.target.value || null })} />
              </Field>
              <label className="mb-4 flex items-center gap-2 text-sm">
                <input type="checkbox" className="h-4 w-4 accent-accent" checked={section.shuffleItems}
                  onChange={(e) => setSection(s, { shuffleItems: e.target.checked })} />
                Shuffle question order for each candidate
              </label>
              {problemsFor(s).map((p, i) => <p key={i} role="alert" className="mb-2 text-sm text-danger">{p.message}</p>)}

              <ol className="space-y-2">
                {section.items.map((item, i) => (
                  <li key={i} className="rounded border border-line p-3">
                    <div className="mb-2 flex items-start justify-between gap-3">
                      <div className="min-w-0 text-sm">
                        <span className="mr-2 font-semibold text-fg-subtle">{i + 1}.</span>
                        <SelectionLabel item={item} />
                      </div>
                      <div className="flex shrink-0 gap-1 text-sm">
                        <button type="button" className="px-1 text-fg-subtle disabled:opacity-30" disabled={i === 0} aria-label={`Move item ${i + 1} up`}
                          onClick={() => setSection(s, { items: move(section.items, i, i - 1) })}>↑</button>
                        <button type="button" className="px-1 text-fg-subtle disabled:opacity-30" disabled={i === section.items.length - 1} aria-label={`Move item ${i + 1} down`}
                          onClick={() => setSection(s, { items: move(section.items, i, i + 1) })}>↓</button>
                        <button type="button" className="px-1 text-fg-subtle hover:text-danger" aria-label={`Remove item ${i + 1}`}
                          onClick={() => setSection(s, { items: section.items.filter((_, j) => j !== i) })}>✕</button>
                      </div>
                    </div>
                    <div className="flex flex-wrap items-end gap-3">
                      <Field label="Marks" className="w-24">
                        <input type="number" min="0.25" step="0.25" className={INPUT} value={item.marks}
                          onChange={(e) => setItem(s, i, { marks: Number(e.target.value) })} />
                      </Field>
                      <Field label="Negative" className="w-24">
                        <input type="number" min="0" step="0.25" className={INPUT} value={item.negativeMarks}
                          onChange={(e) => setItem(s, i, { negativeMarks: Number(e.target.value) })} />
                      </Field>
                      <Field label="Multi-select scoring" className="w-52">
                        <select className={INPUT} value={item.multiPolicy ?? 'ALL_OR_NOTHING'}
                          onChange={(e) => setItem(s, i, { multiPolicy: e.target.value as MultiPolicy })}>
                          <option value="ALL_OR_NOTHING">All or nothing</option>
                          <option value="PARTIAL">Partial credit</option>
                        </select>
                      </Field>
                      <label className="mb-2 flex items-center gap-2 text-sm">
                        <input type="checkbox" className="h-4 w-4 accent-accent" checked={item.shuffleOptions}
                          onChange={(e) => setItem(s, i, { shuffleOptions: e.target.checked })} />
                        Shuffle options
                      </label>
                    </div>
                    {problemsFor(s, i).map((p, k) => <p key={k} role="alert" className="mt-2 text-sm text-danger">{p.message}</p>)}
                  </li>
                ))}
              </ol>
              {section.items.length === 0 ? <p className="mb-2 text-sm text-fg-subtle">No questions in this section yet.</p> : null}
              <div className="mt-3 flex gap-2">
                <Button variant="secondary" onClick={() => setPicker({ section: s, kind: 'FIXED' })}>Add question</Button>
                <Button variant="secondary" onClick={() => setPicker({ section: s, kind: 'POOL' })}>Add random pool</Button>
              </div>
            </Card>
          ))}
          <Button variant="secondary" onClick={() => setInput((p) => ({ ...p, sections: [...p.sections, emptySection(p.sections.length + 1)] }))}>
            Add section
          </Button>
        </fieldset>

        <aside>
          <Card title="Summary">
            <dl className="space-y-2 text-sm">
              <div className="flex justify-between"><dt className="text-fg-muted">Sections</dt><dd className="font-semibold">{input.sections.length}</dd></div>
              <div className="flex justify-between"><dt className="text-fg-muted">Questions per candidate</dt><dd className="font-semibold">{totals.questions}</dd></div>
              <div className="flex justify-between"><dt className="text-fg-muted">Total marks</dt><dd className="font-semibold">{totals.marks}</dd></div>
            </dl>
            <p className="mt-4 text-xs text-fg-subtle">Pools draw different questions per candidate. A paper freezes when an exam using it is published.</p>
          </Card>
        </aside>
      </div>

      {picker?.kind === 'FIXED' ? (
        <QuestionPicker onClose={() => setPicker(null)} onPick={(q) => {
          setSection(picker.section, { items: [...(input.sections[picker.section]?.items ?? []), {
            selection: { kind: 'FIXED', questionId: q.id }, marks: 1, negativeMarks: 0,
            multiPolicy: q.type === 'MCQ_MULTI' ? 'ALL_OR_NOTHING' : null, shuffleOptions: true,
          }] });
          setPicker(null);
        }} />
      ) : null}
      {picker?.kind === 'POOL' ? (
        <PoolDialog onClose={() => setPicker(null)} onAdd={(selection) => {
          setSection(picker.section, { items: [...(input.sections[picker.section]?.items ?? []), {
            selection, marks: 1, negativeMarks: 0, multiPolicy: 'ALL_OR_NOTHING', shuffleOptions: true,
          }] });
          setPicker(null);
        }} />
      ) : null}
    </ExaminerShell>
  );
}

function SelectionLabel({ item }: { item: PaperItemInput }) {
  const fixedId = item.selection.kind === 'FIXED' ? item.selection.questionId : undefined;
  const question = useQuestion(fixedId);
  const banks = useBanks();
  if (item.selection.kind === 'FIXED') {
    return (
      <span>
        <Tag>Fixed</Tag>{' '}
        {question.data ? <>
          <Link to={`/author/questions/${question.data.id}`} className="text-fg hover:underline">
            {question.data.stem.length > 120 ? `${question.data.stem.slice(0, 120)}…` : question.data.stem}
          </Link>
          <span className="ml-2 text-xs text-fg-subtle">{SHORT_TYPE[question.data.type]} · v{question.data.versionNo}</span>
        </> : <span className="text-fg-subtle">Loading question…</span>}
      </span>
    );
  }
  const pool = item.selection;
  const bank = banks.data?.find((b) => b.id === pool.bankId);
  return (
    <span>
      <Tag tone="green">Pool</Tag>{' '}
      <span className="text-fg">{pool.count} random from {bank?.name ?? 'a bank'}</span>
      <span className="ml-2 text-xs text-fg-subtle">
        {pool.tagsAll.length ? `tags: ${pool.tagsAll.join(', ')}` : 'any tag'}{pool.difficulty ? ` · ${pool.difficulty.toLowerCase()}` : ''}
      </span>
    </span>
  );
}

/** Pick one published, current question from any bank (PRD PAP-2 FIXED). */
function QuestionPicker({ onPick, onClose }: { onPick: (q: QuestionSummary) => void; onClose: () => void }) {
  const banks = useBanks();
  const [bankId, setBankId] = useState('');
  const [search, setSearch] = useState('');
  const [q, setQ] = useState('');
  const activeBanks = (banks.data ?? []).filter((b) => !b.archivedAt);
  const effectiveBank = bankId || activeBanks[0]?.id || '';
  const questions = useQuery({
    queryKey: ['banks', effectiveBank, 'questions', 'picker', q],
    queryFn: () => authoringApi.questions(effectiveBank, { status: 'PUBLISHED', currentOnly: true, q: q || undefined }),
    enabled: Boolean(effectiveBank),
  });
  return (
    <Modal title="Add a question" onClose={onClose} wide>
      <form className="mb-4 flex gap-2" onSubmit={(e) => { e.preventDefault(); setQ(search.trim()); }}>
        <select className={`${FILTER} w-56`} aria-label="Bank" value={effectiveBank} onChange={(e) => setBankId(e.target.value)}>
          {activeBanks.map((b) => <option key={b.id} value={b.id}>{b.name}</option>)}
        </select>
        <input className={INPUT} placeholder="Search published questions" value={search} onChange={(e) => setSearch(e.target.value)} aria-label="Search" />
        <Button type="submit" variant="secondary">Search</Button>
      </form>
      {questions.isPending && effectiveBank ? <Spinner /> : null}
      {questions.data?.items.length === 0 ? <Alert tone="info">No published questions match.</Alert> : null}
      <ul className="divide-y divide-line">
        {(questions.data?.items ?? []).map((question) => (
          <li key={question.id} className="flex items-center justify-between gap-4 py-2">
            <div className="min-w-0">
              <p className="line-clamp-2 text-sm text-fg">{question.stemPreview}</p>
              <p className="text-xs text-fg-subtle">{SHORT_TYPE[question.type]} · {question.difficulty.toLowerCase()} · v{question.versionNo}
                {question.tags.length ? ` · ${question.tags.join(', ')}` : ''}</p>
            </div>
            <Button variant="secondary" onClick={() => onPick(question)}>Add</Button>
          </li>
        ))}
      </ul>
    </Modal>
  );
}

/** PRD PAP-2 POOL: N random questions per candidate from a bank, filtered by tags and difficulty. */
function PoolDialog({ onAdd, onClose }: { onAdd: (selection: Extract<PaperItemInput['selection'], { kind: 'POOL' }>) => void; onClose: () => void }) {
  const banks = useBanks();
  const [bankId, setBankId] = useState('');
  const [tags, setTags] = useState('');
  const [difficulty, setDifficulty] = useState<Difficulty | ''>('');
  const [count, setCount] = useState(1);
  const activeBanks = (banks.data ?? []).filter((b) => !b.archivedAt);
  const effectiveBank = bankId || activeBanks[0]?.id || '';
  return (
    <Modal title="Add a random pool" onClose={onClose}
      actions={<>
        <Button variant="secondary" onClick={onClose}>Cancel</Button>
        <Button disabled={!effectiveBank || count < 1}
          onClick={() => onAdd({ kind: 'POOL', bankId: effectiveBank, tagsAll: parseTags(tags), difficulty: difficulty || null, count })}>
          Add pool
        </Button>
      </>}>
      <div className="space-y-4">
        <Field label="Bank">
          <select className={INPUT} value={effectiveBank} onChange={(e) => setBankId(e.target.value)}>
            {activeBanks.map((b) => <option key={b.id} value={b.id}>{b.name}</option>)}
          </select>
        </Field>
        <Field label="Required tags" hint="Questions must have all of these; empty for any">
          <input className={INPUT} value={tags} onChange={(e) => setTags(e.target.value)} placeholder="arrays, recursion" />
        </Field>
        <div className="grid grid-cols-2 gap-4">
          <Field label="Difficulty">
            <select className={INPUT} value={difficulty} onChange={(e) => setDifficulty(e.target.value as Difficulty | '')}>
              <option value="">Any</option>
              <option value="EASY">Easy</option>
              <option value="MEDIUM">Medium</option>
              <option value="HARD">Hard</option>
            </select>
          </Field>
          <Field label="Questions per candidate">
            <input type="number" min="1" max="100" className={INPUT} value={count} onChange={(e) => setCount(Number(e.target.value))} />
          </Field>
        </div>
        <p className="text-xs text-fg-subtle">Saving checks that the bank has enough matching published questions (PAP-2).</p>
      </div>
    </Modal>
  );
}
