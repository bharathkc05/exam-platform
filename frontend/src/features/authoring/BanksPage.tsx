import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useRef, useState, type FormEvent } from 'react';
import { Link, useNavigate } from 'react-router';
import { GroupedList, GroupTable, groupByDay, isTodayKey, type DayGroup } from '@/components/DateGroups';
import { Section } from '@/components/AppShell';
import { Alert, Button, ConfirmDialog, Field, INPUT, Modal, Spinner, Tag } from '@/components/ui';
import { useMe } from '@/features/auth/session';
import { ApiError } from '@/lib/api/client';
import { authoringApi, downloadJson, useBanks, useCreateBank } from './api';
import { asBankDocument, BANK_TEMPLATE, ImportProblem, importBankFile, readJsonFile } from './importFiles';
import type { Bank } from './model';
import { ExaminerShell, PageHeading } from '@/components/WorkspaceShell';

type Pending = { kind: 'archive' | 'restore' | 'delete'; bank: Bank };

/**
 * PRD QB-1, QB-8: the shared question library, grouped by the day each bank was created (today open, earlier days
 * collapsed, archived banks last). Owners can archive, restore and delete their banks; delete only works while no
 * paper uses the bank's questions.
 */
export function BanksPage() {
  const banks = useBanks();
  const me = useMe();
  const client = useQueryClient();
  const [creating, setCreating] = useState(false);
  const [filter, setFilter] = useState('');
  const [pending, setPending] = useState<Pending | null>(null);
  const [notice, setNotice] = useState<{ tone: 'error' | 'success'; text: string; details?: string[] } | null>(null);
  const fileInput = useRef<HTMLInputElement>(null);
  const navigate = useNavigate();
  const [importing, setImporting] = useState<{ name: string; count: number; doc: unknown } | null>(null);
  const [publishImport, setPublishImport] = useState(true);
  const [busy, setBusy] = useState(false);

  const pickFile = async (file: File | undefined) => {
    if (!file) {
      return;
    }
    try {
      const doc = await readJsonFile(file);
      const parsed = asBankDocument(doc);
      setImporting({ name: parsed.name, count: parsed.count, doc });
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
      const result = await importBankFile(importing.doc, publishImport);
      void client.invalidateQueries({ queryKey: ['banks'] });
      setImporting(null);
      navigate(`/author/banks/${result.bankId}`);
    } catch (e) {
      setImporting(null);
      setNotice({ tone: 'error', text: e instanceof Error ? e.message : 'The import failed.',
        details: e instanceof ImportProblem ? e.details : [] });
    } finally {
      setBusy(false);
    }
  };

  const act = useMutation({
    mutationFn: ({ kind, bank }: Pending) => kind === 'archive' ? authoringApi.archiveBank(bank.id)
      : kind === 'restore' ? authoringApi.restoreBank(bank.id) : authoringApi.deleteBank(bank.id),
    onSuccess: (_r, { kind, bank }) => {
      setNotice({ tone: 'success', text: `“${bank.name}” ${kind === 'archive' ? 'archived' : kind === 'restore' ? 'restored' : 'deleted'}.` });
      void client.invalidateQueries({ queryKey: ['banks'] });
    },
    onError: (e) => setNotice({ tone: 'error', text: e instanceof ApiError ? e.message : 'The action failed. Try again.' }),
    onSettled: () => setPending(null),
  });

  const search = filter.trim().toLowerCase();
  const visible = (banks.data ?? []).filter((b) => b.name.toLowerCase().includes(search));
  const groups: DayGroup<Bank>[] = groupByDay(visible.filter((b) => !b.archivedAt), (b) => b.createdAt);
  const archived = visible.filter((b) => b.archivedAt);

  const table = (items: Bank[]) => (
    <GroupTable head={['Bank', 'Description', 'Owner', 'Actions']}>
      {items.map((bank) => {
        const mine = bank.ownerId === me.data?.id;
        return (
          <tr key={bank.id} className="hover:bg-fg/5">
            <td className="px-[18px] py-3 font-semibold">
              <Link to={`/author/banks/${bank.id}`} className="text-accent-text hover:underline">{bank.name}</Link>
            </td>
            <td className="max-w-md truncate px-[18px] py-3 text-fg-muted">{bank.description ?? '—'}</td>
            <td className="px-[18px] py-3">{mine ? <Tag tone="green">You</Tag> : <Tag>Shared</Tag>}</td>
            <td className="px-[18px] py-3">
              {mine ? (
                <span className="flex gap-4 text-caption">
                  {bank.archivedAt
                    ? <button type="button" className="text-link hover:underline" onClick={() => setPending({ kind: 'restore', bank })}>Restore</button>
                    : <button type="button" className="text-link hover:underline" onClick={() => setPending({ kind: 'archive', bank })}>Archive</button>}
                  <button type="button" className="text-danger hover:underline" onClick={() => setPending({ kind: 'delete', bank })}>Delete</button>
                </span>
              ) : <span className="text-caption text-fg-subtle">Owner only</span>}
            </td>
          </tr>
        );
      })}
    </GroupTable>
  );

  return (
    <ExaminerShell>
      <PageHeading title="Question library" description="Banks are grouped by the day they were created. Archived banks are hidden from the paper editor."
        actions={<>
          <Button variant="secondary" onClick={() => downloadJson('bank-template.json', BANK_TEMPLATE)}>Download template</Button>
          <Button variant="secondary" onClick={() => fileInput.current?.click()}>Import JSON</Button>
          <Button onClick={() => setCreating(true)}>New bank</Button>
        </>} />
      <input ref={fileInput} type="file" accept="application/json,.json" className="hidden" aria-label="Bank file"
        onChange={(e) => { void pickFile(e.target.files?.[0]); e.target.value = ''; }} />
      <div className="mb-6 max-w-sm">
        <input className={INPUT} placeholder="Search banks" value={filter} onChange={(e) => setFilter(e.target.value)} aria-label="Search banks" />
      </div>
      {notice ? (
        <div className="mb-5">
          <Alert tone={notice.tone}>
            {notice.text}
            {notice.details?.length ? <ul className="mt-2 list-disc space-y-0.5 pl-5">{notice.details.slice(0, 12).map((d) => <li key={d}>{d}</li>)}</ul> : null}
          </Alert>
        </div>
      ) : null}
      {importing ? (
        <ConfirmDialog title="Import a question bank?" confirmLabel={busy ? 'Importing…' : 'Import'}
          body={<>A new bank “{importing.name}” is created with {importing.count} question{importing.count === 1 ? '' : 's'}.
            If any question is invalid, nothing is imported and the problems are listed.</>}
          onConfirm={() => void runImport()} onCancel={() => setImporting(null)}>
          <label className="mt-4 flex items-center gap-2 text-note text-fg">
            <input type="checkbox" className="h-4 w-4 accent-accent" checked={publishImport} onChange={(e) => setPublishImport(e.target.checked)} />
            Publish the questions (papers can only use published questions)
          </label>
        </ConfirmDialog>
      ) : null}
      {banks.isPending ? <Spinner /> : null}
      {banks.isError ? <Alert>Could not load the question banks.</Alert> : null}
      {banks.data ? (
        <GroupedList groups={groups} render={table} openByDefault={(g) => Boolean(search) || isTodayKey(g.key) || g === groups[0]}
          empty={<Alert tone="info">{search ? 'No bank matches your search.' : 'No banks yet. Create one to start writing questions.'}</Alert>} />
      ) : null}
      {archived.length > 0 ? (
        <Section title="Archived" description="Hidden from new papers. Papers that already use them keep working.">
          <GroupedList groups={[{ key: 'archived', label: 'Archived banks', items: archived }]} render={table}
            openByDefault={() => Boolean(search)} />
        </Section>
      ) : null}
      {creating ? <CreateBankDialog onClose={() => setCreating(false)} /> : null}
      {pending ? (
        <ConfirmDialog
          title={pending.kind === 'delete' ? 'Delete this bank?' : pending.kind === 'archive' ? 'Archive this bank?' : 'Restore this bank?'}
          body={pending.kind === 'delete'
            ? <>“{pending.bank.name}” and all its questions will be permanently deleted. This only works if no paper uses them.</>
            : pending.kind === 'archive'
              ? <>“{pending.bank.name}” will be hidden from the library and the paper editor. Papers that use it are not affected.</>
              : <>“{pending.bank.name}” will appear in the library and the paper editor again.</>}
          confirmLabel={pending.kind === 'delete' ? 'Delete permanently' : pending.kind === 'archive' ? 'Archive' : 'Restore'}
          danger={pending.kind === 'delete'}
          onConfirm={() => act.mutate(pending)} onCancel={() => setPending(null)} />
      ) : null}
    </ExaminerShell>
  );
}

function CreateBankDialog({ onClose }: { onClose: () => void }) {
  const create = useCreateBank();
  const [name, setName] = useState('');
  const [description, setDescription] = useState('');
  const submit = (e: FormEvent) => {
    e.preventDefault();
    create.mutate({ name: name.trim(), description: description.trim() || null }, { onSuccess: onClose });
  };
  return (
    <Modal title="New question bank" onClose={onClose}
      actions={<>
        <Button variant="secondary" onClick={onClose}>Cancel</Button>
        <Button type="submit" form="create-bank" disabled={!name.trim() || create.isPending}>Create bank</Button>
      </>}>
      <form id="create-bank" onSubmit={submit} className="space-y-4">
        <Field label="Name"><input className={INPUT} value={name} onChange={(e) => setName(e.target.value)} maxLength={200} required /></Field>
        <Field label="Description" hint="Optional">
          <textarea className={INPUT} rows={3} value={description} onChange={(e) => setDescription(e.target.value)} maxLength={2000} />
        </Field>
        {create.error ? <Alert>{create.error instanceof ApiError ? create.error.message : 'Could not create the bank.'}</Alert> : null}
      </form>
    </Modal>
  );
}
