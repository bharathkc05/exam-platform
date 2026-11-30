import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useRef, useState } from 'react';
import { Link, useNavigate } from 'react-router';
import { GroupedList, GroupTable, groupByDay, isTodayKey } from '@/components/DateGroups';
import { Section } from '@/components/AppShell';
import { Alert, Button, ConfirmDialog, LinkButton, Spinner, Tag } from '@/components/ui';
import { examsApi } from '@/features/exams/manage/api';
import { authoringApi, downloadJson, usePapers } from './api';
import { ImportProblem, importPaperFile, PAPER_TEMPLATE, planPaperImport, readJsonFile, type PaperPlan } from './importFiles';
import type { Paper } from './model';
import { ExaminerShell, PageHeading } from '@/components/WorkspaceShell';

type Pending = { kind: 'archive' | 'restore' | 'delete'; paper: Paper };

export const PAPER_STATUS_HELP: Record<Paper['status'], string> = {
  DRAFT: 'Draft: still editable. It becomes frozen when an exam using it is published.',
  FROZEN: 'Frozen: a published exam uses it, so it can no longer change. Copy it into a new paper to make changes.',
};

/**
 * PRD PAP-1, PAP-5: the examiner's papers grouped by creation day (today open, earlier days collapsed, archived last).
 * Drafts can be deleted unless an exam still points at them; frozen papers belong to a published exam and can only be
 * archived.
 */
export function PapersPage() {
  const papers = usePapers();
  const client = useQueryClient();
  const [pending, setPending] = useState<Pending | null>(null);
  const [notice, setNotice] = useState<{ tone: 'error' | 'success'; text: string; details?: string[] } | null>(null);
  const fileInput = useRef<HTMLInputElement>(null);
  const navigate = useNavigate();
  const [importing, setImporting] = useState<{ plan: PaperPlan; doc: unknown } | null>(null);
  const [busy, setBusy] = useState(false);

  const pickFile = async (file: File | undefined) => {
    if (!file) {
      return;
    }
    try {
      const doc = await readJsonFile(file);
      setImporting({ plan: planPaperImport(doc), doc });
    } catch (e) {
      setNotice({ tone: 'error', text: e instanceof Error ? e.message : 'Could not read the file.' });
    }
  };

  const runImport = async () => {
    if (!importing || busy) {
      return;
    }
    setBusy(true);
    try {
      const result = await importPaperFile(importing.doc);
      void client.invalidateQueries({ queryKey: ['papers'] });
      void client.invalidateQueries({ queryKey: ['banks'] });
      setImporting(null);
      navigate(`/author/papers/${result.paper.id}`);
    } catch (e) {
      setImporting(null);
      setNotice({ tone: 'error', text: e instanceof Error ? e.message : 'The import failed.',
        details: e instanceof ImportProblem ? e.details : [] });
    } finally {
      setBusy(false);
    }
  };

  const act = useMutation({
    mutationFn: async ({ kind, paper }: Pending) => {
      if (kind === 'delete') {
        // A draft exam may still point at a draft paper; the paper module cannot see exams, so check here.
        const using = (await examsApi.list()).filter((e) => e.paperId === paper.id);
        if (using.length > 0) {
          throw new Error(`This paper is used by the exam${using.length > 1 ? 's' : ''} ${using.map((e) => `“${e.title}”`).join(', ')}. `
            + 'Choose another paper for it, or archive this paper instead.');
        }
        return authoringApi.deletePaper(paper.id);
      }
      return kind === 'archive' ? authoringApi.archivePaper(paper.id) : authoringApi.restorePaper(paper.id);
    },
    onSuccess: (_r, { kind, paper }) => {
      setNotice({ tone: 'success', text: `“${paper.title}” ${kind === 'archive' ? 'archived' : kind === 'restore' ? 'restored' : 'deleted'}.` });
      void client.invalidateQueries({ queryKey: ['papers'] });
    },
    onError: (e) => setNotice({ tone: 'error', text: e instanceof Error ? e.message : 'The action failed. Try again.' }),
    onSettled: () => setPending(null),
  });

  const active = (papers.data ?? []).filter((p) => !p.archivedAt);
  const archived = (papers.data ?? []).filter((p) => p.archivedAt);
  const groups = groupByDay(active, (p) => p.createdAt);

  const table = (items: Paper[]) => (
    <GroupTable head={['Paper', 'Questions', 'Total marks', 'Status', 'Actions']}>
      {items.map((paper) => (
        <tr key={paper.id} className="hover:bg-fg/5">
          <td className="px-[18px] py-3 font-semibold">
            <Link to={`/author/papers/${paper.id}`} className="text-accent-text hover:underline">{paper.title}</Link>
          </td>
          <td className="px-[18px] py-3">{paper.itemCount}</td>
          <td className="px-[18px] py-3">{paper.totalMarks}</td>
          <td className="px-[18px] py-3" title={PAPER_STATUS_HELP[paper.status]}>
            {paper.status === 'FROZEN' ? <Tag>Frozen</Tag> : <Tag tone="amber">Draft</Tag>}
          </td>
          <td className="px-[18px] py-3">
            <span className="flex gap-4 text-caption">
              {paper.archivedAt
                ? <button type="button" className="text-link hover:underline" onClick={() => setPending({ kind: 'restore', paper })}>Restore</button>
                : <button type="button" className="text-link hover:underline" onClick={() => setPending({ kind: 'archive', paper })}>Archive</button>}
              {paper.status === 'DRAFT'
                ? <button type="button" className="text-danger hover:underline" onClick={() => setPending({ kind: 'delete', paper })}>Delete</button>
                : <span className="text-fg-subtle" title="A published exam uses this paper">Delete unavailable</span>}
            </span>
          </td>
        </tr>
      ))}
    </GroupTable>
  );

  return (
    <ExaminerShell>
      <PageHeading title="Papers" description="Grouped by the day each paper was created. Hover a status to see what it means."
        actions={<>
          <Button variant="secondary" onClick={() => downloadJson('paper-template.json', PAPER_TEMPLATE)}>Download template</Button>
          <Button variant="secondary" onClick={() => fileInput.current?.click()}>Import JSON</Button>
          <LinkButton to="/author/papers/new">New paper</LinkButton>
        </>} />
      <input ref={fileInput} type="file" accept="application/json,.json" className="hidden" aria-label="Paper file"
        onChange={(e) => { void pickFile(e.target.files?.[0]); e.target.value = ''; }} />
      {notice ? (
        <div className="mb-5">
          <Alert tone={notice.tone}>
            {notice.text}
            {notice.details?.length ? <ul className="mt-2 list-disc space-y-0.5 pl-5">{notice.details.slice(0, 12).map((d) => <li key={d}>{d}</li>)}</ul> : null}
          </Alert>
        </div>
      ) : null}
      {importing ? (
        <ConfirmDialog title="Import this paper?" confirmLabel={busy ? 'Importing…' : 'Import'}
          body={<>
            <p><strong className="text-fg">{importing.plan.title}</strong>: {importing.plan.sectionCount} section{importing.plan.sectionCount === 1 ? '' : 's'},
              {' '}{importing.plan.itemCount} item{importing.plan.itemCount === 1 ? '' : 's'}.</p>
            {importing.plan.questions.length > 0 ? (
              <p className="mt-2">Its {importing.plan.questions.length} question{importing.plan.questions.length === 1 ? '' : 's'} will be published
                into a new bank, “{importing.plan.bankName}”, and the paper is created as a draft you can still edit.</p>
            ) : <p className="mt-2">The paper is created as a draft from the questions it references.</p>}
          </>}
          onConfirm={() => void runImport()} onCancel={() => setImporting(null)} />
      ) : null}
      {papers.isPending ? <Spinner /> : null}
      {papers.isError ? <Alert>Could not load your papers.</Alert> : null}
      {papers.data ? (
        <GroupedList groups={groups} render={table} openByDefault={(g) => isTodayKey(g.key) || g === groups[0]}
          empty={<Alert tone="info">No papers yet. A paper groups questions into sections for an exam.</Alert>} />
      ) : null}
      {archived.length > 0 ? (
        <Section title="Archived" description="Hidden from the exam form. Exams that use them are not affected.">
          <GroupedList groups={[{ key: 'archived', label: 'Archived papers', items: archived }]} render={table} openByDefault={() => false} />
        </Section>
      ) : null}
      {pending ? (
        <ConfirmDialog
          title={pending.kind === 'delete' ? 'Delete this paper?' : pending.kind === 'archive' ? 'Archive this paper?' : 'Restore this paper?'}
          body={pending.kind === 'delete'
            ? <>“{pending.paper.title}” will be permanently deleted.</>
            : pending.kind === 'archive'
              ? <>“{pending.paper.title}” will be hidden from this list and the exam form. Exams that use it are not affected.</>
              : <>“{pending.paper.title}” will appear in the list and the exam form again.</>}
          confirmLabel={pending.kind === 'delete' ? 'Delete permanently' : pending.kind === 'archive' ? 'Archive' : 'Restore'}
          danger={pending.kind === 'delete'}
          onConfirm={() => act.mutate(pending)} onCancel={() => setPending(null)} />
      ) : null}
    </ExaminerShell>
  );
}

