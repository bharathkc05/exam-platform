import { useState, type FormEvent } from 'react';
import { Link } from 'react-router';
import { Alert, Button, Field, INPUT, Modal, Spinner, Table, Tag } from '@/components/ui';
import { useMe } from '@/features/auth/session';
import { ApiError } from '@/lib/api/client';
import { useBanks, useCreateBank } from './api';
import { ExaminerShell, PageHeading } from '@/components/WorkspaceShell';

/** PRD QB-1: the shared question library. Every examiner can browse every bank; owners change their own. */
export function BanksPage() {
  const banks = useBanks();
  const me = useMe();
  const [creating, setCreating] = useState(false);
  const [filter, setFilter] = useState('');
  const visible = (banks.data ?? []).filter((b) => b.name.toLowerCase().includes(filter.trim().toLowerCase()));

  return (
    <ExaminerShell>
      <PageHeading title="Question library" actions={<Button onClick={() => setCreating(true)}>New bank</Button>} />
      <div className="mb-4 max-w-sm">
        <input className={INPUT} placeholder="Search banks" value={filter} onChange={(e) => setFilter(e.target.value)}
          aria-label="Search banks" />
      </div>
      {banks.isPending ? <Spinner /> : null}
      {banks.isError ? <Alert>Could not load the question banks.</Alert> : null}
      {banks.data && visible.length === 0 ? <Alert tone="info">No banks yet. Create one to start writing questions.</Alert> : null}
      {visible.length > 0 ? (
        <Table head={['Bank', 'Description', 'Owner', 'Created']}>
          {visible.map((bank) => (
            <tr key={bank.id} className="hover:bg-slate-50">
              <td className="px-4 py-3 font-semibold">
                <Link to={`/author/banks/${bank.id}`} className="text-emerald-700 hover:underline">{bank.name}</Link>
              </td>
              <td className="max-w-md truncate px-4 py-3 text-slate-600">{bank.description ?? '—'}</td>
              <td className="px-4 py-3">{bank.ownerId === me.data?.id ? <Tag tone="green">You</Tag> : <Tag>Shared</Tag>}</td>
              <td className="px-4 py-3 text-slate-600">{new Date(bank.createdAt).toLocaleDateString()}</td>
            </tr>
          ))}
        </Table>
      ) : null}
      {creating ? <CreateBankDialog onClose={() => setCreating(false)} /> : null}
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
