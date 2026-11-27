import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useState, type FormEvent } from 'react';
import { Link, useParams } from 'react-router';
import { PageHeading, WorkspaceShell } from '@/components/WorkspaceShell';
import { Alert, Button, Field, INPUT, Modal, Spinner, Table } from '@/components/ui';
import { ApiError } from '@/lib/api/client';
import { formatDateTime } from '@/lib/time/serverClock';
import { adminApi, type AdminUser } from './api';

/** PRD USR-3: cohorts group students; exams target cohorts. */
export function CohortsPage() {
  const cohorts = useQuery({ queryKey: ['admin', 'cohorts'], queryFn: adminApi.cohorts });
  const [creating, setCreating] = useState(false);
  return (
    <WorkspaceShell>
      <PageHeading title="Cohorts" actions={<Button onClick={() => setCreating(true)}>New cohort</Button>} />
      {cohorts.isPending ? <Spinner /> : null}
      {cohorts.data?.length === 0 ? <Alert tone="info">No cohorts yet.</Alert> : null}
      {cohorts.data && cohorts.data.length > 0 ? (
        <Table head={['Code', 'Name', 'Members', 'Created']}>
          {cohorts.data.map((c) => (
            <tr key={c.id} className="hover:bg-slate-50">
              <td className="px-4 py-3 font-semibold"><Link to={`/admin/cohorts/${c.id}`} className="text-emerald-700 hover:underline">{c.code}</Link></td>
              <td className="px-4 py-3">{c.name}</td>
              <td className="px-4 py-3">{c.memberCount}</td>
              <td className="px-4 py-3 text-slate-600">{formatDateTime(c.createdAt)}</td>
            </tr>
          ))}
        </Table>
      ) : null}
      {creating ? <CreateCohortDialog onClose={() => setCreating(false)} /> : null}
    </WorkspaceShell>
  );
}

function CreateCohortDialog({ onClose }: { onClose: () => void }) {
  const client = useQueryClient();
  const [code, setCode] = useState('');
  const [name, setName] = useState('');
  const [error, setError] = useState<string | null>(null);
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    try {
      await adminApi.createCohort({ code: code.trim(), name: name.trim() });
      await client.invalidateQueries({ queryKey: ['admin', 'cohorts'] });
      onClose();
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Creating the cohort failed.');
    }
  };
  return (
    <Modal title="New cohort" onClose={onClose}
      actions={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button type="submit" form="create-cohort">Create</Button></>}>
      <form id="create-cohort" className="space-y-4" onSubmit={(e) => void submit(e)}>
        <Field label="Code" hint="Short and unique, e.g. CSE-2026-A"><input className={INPUT} required maxLength={32} value={code} onChange={(e) => setCode(e.target.value)} /></Field>
        <Field label="Name"><input className={INPUT} required maxLength={200} value={name} onChange={(e) => setName(e.target.value)} /></Field>
        {error ? <Alert>{error}</Alert> : null}
      </form>
    </Modal>
  );
}

/** Members are students only; changes after an exam was published reach it on the next sync (PRD EXM-6). */
export function CohortDetailPage() {
  const { cohortId = '' } = useParams();
  const client = useQueryClient();
  const cohort = useQuery({ queryKey: ['admin', 'cohorts', cohortId], queryFn: () => adminApi.cohort(cohortId) });
  const [q, setQ] = useState('');
  const [results, setResults] = useState<AdminUser[]>([]);
  const [error, setError] = useState<string | null>(null);
  const members = cohort.data?.members ?? [];
  const save = async (ids: string[]) => {
    setError(null);
    try {
      client.setQueryData(['admin', 'cohorts', cohortId], await adminApi.setMembers(cohortId, ids));
      await client.invalidateQueries({ queryKey: ['admin', 'cohorts'], exact: true });
    } catch (e) {
      setError(e instanceof ApiError ? e.message : 'Saving members failed.');
    }
  };
  const search = async () => setResults((await adminApi.users({ role: 'STUDENT', q: q.trim() })).items);
  if (cohort.isPending) {
    return <WorkspaceShell><Spinner /></WorkspaceShell>;
  }
  return (
    <WorkspaceShell>
      <PageHeading crumb={<Link to="/admin/cohorts" className="hover:underline">Cohorts</Link>} title={`${cohort.data?.code} · ${cohort.data?.name}`} />
      {error ? <div className="mb-4"><Alert>{error}</Alert></div> : null}
      <div className="grid gap-6 lg:grid-cols-[1fr_22rem]">
        <Table head={['Member', 'Email', 'ID', '']}>
          {members.map((m) => (
            <tr key={m.id}>
              <td className="px-4 py-2 font-medium">{m.fullName}</td>
              <td className="px-4 py-2 text-slate-600">{m.email}</td>
              <td className="px-4 py-2 text-slate-600">{m.externalId ?? '—'}</td>
              <td className="px-4 py-2 text-right">
                <button type="button" className="text-sm text-slate-500 hover:text-red-700" onClick={() => void save(members.filter((x) => x.id !== m.id).map((x) => x.id))}>Remove</button>
              </td>
            </tr>
          ))}
        </Table>
        <div className="rounded-md border border-slate-200 bg-white p-4">
          <h2 className="mb-3 font-semibold">Add students</h2>
          <form className="mb-3 flex gap-2" onSubmit={(e) => { e.preventDefault(); void search(); }}>
            <input className={INPUT} value={q} onChange={(e) => setQ(e.target.value)} placeholder="Name, email or ID" aria-label="Search students" />
            <Button type="submit" variant="secondary">Search</Button>
          </form>
          <ul className="divide-y divide-slate-100 text-sm">
            {results.filter((r) => !members.some((m) => m.id === r.id)).map((r) => (
              <li key={r.id} className="flex items-center justify-between py-2">
                <span>{r.fullName}<span className="block text-xs text-slate-500">{r.email}</span></span>
                <button type="button" className="font-medium text-emerald-700 hover:underline" onClick={() => void save([...members.map((m) => m.id), r.id])}>Add</button>
              </li>
            ))}
          </ul>
        </div>
      </div>
    </WorkspaceShell>
  );
}
