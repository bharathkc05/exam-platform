import { useInfiniteQuery, useQueryClient } from '@tanstack/react-query';
import { useRef, useState } from 'react';
import { Link, useParams } from 'react-router';
import { Alert, Button, ConfirmDialog, INPUT, LinkButton, Spinner, Table, Tag } from '@/components/ui';
import { useMe } from '@/features/auth/session';
import { ApiError } from '@/lib/api/client';
import { authoringApi, downloadJson, useBank, type QuestionFilter } from './api';
import { ExaminerShell, PageHeading } from '@/components/WorkspaceShell';
import { SHORT_TYPE, type QuestionStatus, type QuestionType } from './model';

const STATUS_TONE: Record<QuestionStatus, 'green' | 'amber' | 'neutral'> = { PUBLISHED: 'green', DRAFT: 'amber', ARCHIVED: 'neutral' };

/** PRD QB-1/QB-4/QB-7: a bank's questions with filters, plus JSON import and export. */
export function BankPage() {
  const { bankId = '' } = useParams();
  const bank = useBank(bankId);
  const me = useMe();
  const client = useQueryClient();
  const [filter, setFilter] = useState<QuestionFilter>({ currentOnly: true });
  const [search, setSearch] = useState('');
  const [message, setMessage] = useState<{ tone: 'success' | 'error'; text: string } | null>(null);
  const fileInput = useRef<HTMLInputElement>(null);
  const [pendingImport, setPendingImport] = useState<unknown>(null);
  const [publishImport, setPublishImport] = useState(false);
  const owner = bank.data?.ownerId === me.data?.id;

  const questions = useInfiniteQuery({
    queryKey: ['banks', bankId, 'questions', filter],
    queryFn: ({ pageParam }) => authoringApi.questions(bankId, filter, pageParam),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (last) => last.nextCursor ?? undefined,
  });
  const rows = questions.data?.pages.flatMap((p) => p.items) ?? [];

  const exportBank = async () => {
    try {
      downloadJson(`${bank.data?.name ?? 'bank'}.json`, await authoringApi.exportBank(bankId));
    } catch {
      setMessage({ tone: 'error', text: 'Export failed.' });
    }
  };

  const readFile = async (file: File) => {
    setMessage(null);
    try {
      setPendingImport(JSON.parse(await file.text()) as unknown);
    } catch {
      setMessage({ tone: 'error', text: 'The file is not valid JSON.' });
    }
  };

  const importFile = async (document: unknown, publish: boolean) => {
    setPendingImport(null);
    try {
      const result = await authoringApi.importBank(bankId, document, publish);
      setMessage({ tone: 'success', text: `Imported ${result.imported} question${result.imported === 1 ? '' : 's'}${result.published ? ' and published them' : ' as drafts'}.` });
      await client.invalidateQueries({ queryKey: ['banks', bankId, 'questions'] });
    } catch (error) {
      const detail = error instanceof ApiError
        ? [error.message, ...error.errors.slice(0, 5).map((e) => `${e.field}: ${e.message}`)].join(' · ')
        : 'Import failed. Check your connection.';
      setMessage({ tone: 'error', text: detail });
    }
  };

  return (
    <ExaminerShell>
      <PageHeading
        crumb={<Link to="/author/banks" className="hover:underline">Library</Link>}
        title={bank.data?.name ?? 'Question bank'}
        actions={<>
          <Button variant="secondary" onClick={() => void exportBank()}>Export JSON</Button>
          {owner ? <Button variant="secondary" onClick={() => fileInput.current?.click()}>Import JSON</Button> : null}
          {owner ? <LinkButton to={`/author/questions/new?bank=${bankId}`}>New question</LinkButton> : null}
        </>} />
      <input ref={fileInput} type="file" accept="application/json,.json" className="hidden" aria-label="Import file"
        onChange={(e) => { const f = e.target.files?.[0]; if (f) { void readFile(f); } e.target.value = ''; }} />
      {pendingImport !== null ? (
        <ConfirmDialog title="Import questions" confirmLabel="Import"
          body="Questions are validated one by one; nothing is imported if any of them is invalid."
          onConfirm={() => void importFile(pendingImport, publishImport)} onCancel={() => setPendingImport(null)}>
          <label className="mt-4 flex items-center gap-2 text-sm text-slate-800">
            <input type="checkbox" className="h-4 w-4 accent-emerald-600" checked={publishImport}
              onChange={(e) => setPublishImport(e.target.checked)} />
            Publish them right away (otherwise they arrive as drafts)
          </label>
        </ConfirmDialog>
      ) : null}
      {bank.data?.description ? <p className="-mt-3 mb-4 text-sm text-slate-600">{bank.data.description}</p> : null}
      {!owner && bank.data ? <div className="mb-4"><Alert tone="info">This bank belongs to another examiner. You can use its questions in your papers, but not change them.</Alert></div> : null}
      {message ? <div className="mb-4"><Alert tone={message.tone}>{message.text}</Alert></div> : null}

      <form className="mb-4 flex flex-wrap items-end gap-3" onSubmit={(e) => { e.preventDefault(); setFilter({ ...filter, q: search.trim() || undefined }); }}>
        <input className={`${INPUT} max-w-xs`} placeholder="Search question text" value={search} onChange={(e) => setSearch(e.target.value)} aria-label="Search question text" />
        <select className={`${INPUT} w-44`} aria-label="Status" value={filter.status ?? ''}
          onChange={(e) => setFilter({ ...filter, status: (e.target.value || undefined) as QuestionStatus | undefined })}>
          <option value="">Any status</option>
          <option value="DRAFT">Draft</option>
          <option value="PUBLISHED">Published</option>
          <option value="ARCHIVED">Archived</option>
        </select>
        <select className={`${INPUT} w-48`} aria-label="Type" value={filter.type ?? ''}
          onChange={(e) => setFilter({ ...filter, type: (e.target.value || undefined) as QuestionType | undefined })}>
          <option value="">Any type</option>
          {(Object.keys(SHORT_TYPE) as QuestionType[]).map((t) => <option key={t} value={t}>{SHORT_TYPE[t]}</option>)}
        </select>
        <input className={`${INPUT} w-36`} placeholder="Tag" aria-label="Tag" value={filter.tag ?? ''}
          onChange={(e) => setFilter({ ...filter, tag: e.target.value.trim().toLowerCase() || undefined })} />
        <label className="flex items-center gap-2 text-sm text-slate-700">
          <input type="checkbox" className="h-4 w-4 accent-emerald-600" checked={filter.currentOnly ?? false}
            onChange={(e) => setFilter({ ...filter, currentOnly: e.target.checked })} />
          Latest versions only
        </label>
        <Button type="submit" variant="secondary">Search</Button>
      </form>

      {questions.isPending ? <Spinner /> : null}
      {questions.isError ? <Alert>Could not load the questions.</Alert> : null}
      {questions.data && rows.length === 0 ? <Alert tone="info">No questions match.</Alert> : null}
      {rows.length > 0 ? (
        <Table head={['Question', 'Type', 'Difficulty', 'Tags', 'Version', 'Status']}>
          {rows.map((q) => (
            <tr key={q.id} className="hover:bg-slate-50">
              <td className="max-w-lg px-4 py-3">
                <Link to={`/author/questions/${q.id}`} className="line-clamp-2 text-slate-900 hover:text-emerald-700 hover:underline">
                  {q.stemPreview || <span className="text-slate-400">(no text)</span>}
                </Link>
              </td>
              <td className="px-4 py-3 text-slate-700">{SHORT_TYPE[q.type]}</td>
              <td className="px-4 py-3 text-slate-700">{q.difficulty.toLowerCase()}</td>
              <td className="px-4 py-3"><div className="flex flex-wrap gap-1">{q.tags.map((t) => <Tag key={t}>{t}</Tag>)}</div></td>
              <td className="px-4 py-3 text-slate-700">v{q.versionNo}{q.current ? '' : ' (old)'}</td>
              <td className="px-4 py-3"><Tag tone={STATUS_TONE[q.status]}>{q.status.toLowerCase()}</Tag></td>
            </tr>
          ))}
        </Table>
      ) : null}
      {questions.hasNextPage ? (
        <div className="mt-4 text-center">
          <Button variant="secondary" onClick={() => void questions.fetchNextPage()} disabled={questions.isFetchingNextPage}>
            {questions.isFetchingNextPage ? 'Loading…' : 'Load more'}
          </Button>
        </div>
      ) : null}
    </ExaminerShell>
  );
}
