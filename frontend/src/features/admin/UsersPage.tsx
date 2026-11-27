import { useInfiniteQuery, useQueryClient } from '@tanstack/react-query';
import { useState, type FormEvent } from 'react';
import { PageHeading, WorkspaceShell } from '@/components/WorkspaceShell';
import { Alert, Button, Field, INPUT, Modal, Spinner, Table, Tag } from '@/components/ui';
import { useMe } from '@/features/auth/session';
import { ApiError } from '@/lib/api/client';
import type { Role } from '@/lib/api/types';
import { formatDateTime } from '@/lib/time/serverClock';
import { adminApi, type AdminUser, type ImportReport, type Link, type UserStatus } from './api';

const ROLES: Role[] = ['STUDENT', 'EXAMINER', 'PROCTOR', 'ADMIN'];
const STATUS_TONE: Record<UserStatus, 'green' | 'amber' | 'neutral' | 'red'> = {
  ACTIVE: 'green', INVITED: 'amber', DEACTIVATED: 'red', ANONYMIZED: 'neutral',
};

/** PRD USR-1/2/4/5, AUTH-7: user administration with CSV import and in-app invite / reset links. */
export function UsersPage() {
  const [filter, setFilter] = useState<{ role?: Role; status?: UserStatus; q?: string }>({});
  const [search, setSearch] = useState('');
  const [dialog, setDialog] = useState<'create' | 'import' | AdminUser | null>(null);
  const users = useInfiniteQuery({
    queryKey: ['admin', 'users', filter],
    queryFn: ({ pageParam }) => adminApi.users({ ...filter, cursor: pageParam }),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (last) => last.nextCursor ?? undefined,
  });
  const rows = users.data?.pages.flatMap((p) => p.items) ?? [];

  return (
    <WorkspaceShell>
      <PageHeading title="Users" actions={<>
        <Button variant="secondary" onClick={() => setDialog('import')}>Import CSV</Button>
        <Button onClick={() => setDialog('create')}>New user</Button>
      </>} />
      <form className="mb-4 flex flex-wrap gap-3" onSubmit={(e) => { e.preventDefault(); setFilter({ ...filter, q: search.trim() || undefined }); }}>
        <input className={`${INPUT} max-w-xs`} placeholder="Name, email or ID" value={search} onChange={(e) => setSearch(e.target.value)} aria-label="Search users" />
        <select className={`${INPUT} w-40`} aria-label="Role" value={filter.role ?? ''} onChange={(e) => setFilter({ ...filter, role: (e.target.value || undefined) as Role | undefined })}>
          <option value="">Any role</option>
          {ROLES.map((r) => <option key={r} value={r}>{r.toLowerCase()}</option>)}
        </select>
        <select className={`${INPUT} w-40`} aria-label="Status" value={filter.status ?? ''} onChange={(e) => setFilter({ ...filter, status: (e.target.value || undefined) as UserStatus | undefined })}>
          <option value="">Any status</option>
          {(['ACTIVE', 'INVITED', 'DEACTIVATED'] as UserStatus[]).map((s) => <option key={s} value={s}>{s.toLowerCase()}</option>)}
        </select>
        <Button type="submit" variant="secondary">Search</Button>
      </form>
      {users.isPending ? <Spinner /> : null}
      {users.isError ? <Alert>Could not load users.</Alert> : null}
      {rows.length > 0 ? (
        <Table head={['Name', 'Email', 'ID', 'Role', 'Status', 'Created', '']}>
          {rows.map((u) => (
            <tr key={u.id} className="hover:bg-slate-50">
              <td className="px-4 py-3 font-medium">{u.fullName}</td>
              <td className="px-4 py-3 text-slate-600">{u.email}</td>
              <td className="px-4 py-3 text-slate-600">{u.externalId ?? '—'}</td>
              <td className="px-4 py-3">{u.role.toLowerCase()}</td>
              <td className="px-4 py-3"><Tag tone={STATUS_TONE[u.status]}>{u.status.toLowerCase()}</Tag></td>
              <td className="px-4 py-3 text-slate-600">{formatDateTime(u.createdAt)}</td>
              <td className="px-4 py-3 text-right"><button type="button" className="text-sm font-medium text-emerald-700 hover:underline" onClick={() => setDialog(u)}>Manage</button></td>
            </tr>
          ))}
        </Table>
      ) : users.data ? <Alert tone="info">No users match.</Alert> : null}
      {users.hasNextPage ? <div className="mt-4 text-center"><Button variant="secondary" onClick={() => void users.fetchNextPage()}>Load more</Button></div> : null}
      {dialog === 'create' ? <CreateUserDialog onClose={() => setDialog(null)} /> : null}
      {dialog === 'import' ? <ImportDialog onClose={() => setDialog(null)} /> : null}
      {dialog && typeof dialog === 'object' ? <ManageUserDialog user={dialog} onClose={() => setDialog(null)} /> : null}
    </WorkspaceShell>
  );
}

function LinkBox({ link, label }: { link: Link; label: string }) {
  const [copied, setCopied] = useState(false);
  return (
    <div className="rounded border border-emerald-200 bg-emerald-50 p-3 text-sm">
      <p className="mb-2 font-medium text-emerald-900">{label} (valid until {formatDateTime(link.expiresAt)}). Give it to the user privately.</p>
      <div className="flex gap-2">
        <input className={INPUT} readOnly value={link.url} aria-label={label} onFocus={(e) => e.target.select()} />
        <Button variant="secondary" onClick={() => void navigator.clipboard.writeText(link.url).then(() => setCopied(true))}>{copied ? 'Copied' : 'Copy'}</Button>
      </div>
    </div>
  );
}

function CreateUserDialog({ onClose }: { onClose: () => void }) {
  const client = useQueryClient();
  const [form, setForm] = useState({ email: '', fullName: '', role: 'STUDENT' as Role, externalId: '', cohorts: '' });
  const [invite, setInvite] = useState<Link | null>(null);
  const [error, setError] = useState<string | null>(null);
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setError(null);
    try {
      const created = await adminApi.createUser({
        email: form.email.trim(), fullName: form.fullName.trim(), role: form.role, externalId: form.externalId.trim() || null,
        cohortCodes: form.cohorts.split(/[,\s]+/).map((c) => c.trim()).filter(Boolean),
      });
      setInvite(created.invite);
      await client.invalidateQueries({ queryKey: ['admin', 'users'] });
    } catch (err) {
      setError(err instanceof ApiError ? [err.message, ...err.errors.map((x) => x.message)].join(' · ') : 'Creating the user failed.');
    }
  };
  return (
    <Modal title="New user" onClose={onClose}
      actions={invite ? <Button onClick={onClose}>Done</Button> : <>
        <Button variant="secondary" onClick={onClose}>Cancel</Button>
        <Button type="submit" form="create-user">Create and invite</Button>
      </>}>
      {invite ? <LinkBox link={invite} label="Invite link" /> : (
        <form id="create-user" className="space-y-4" onSubmit={(e) => void submit(e)}>
          <Field label="Full name"><input className={INPUT} required value={form.fullName} onChange={(e) => setForm({ ...form, fullName: e.target.value })} /></Field>
          <Field label="Email"><input type="email" className={INPUT} required value={form.email} onChange={(e) => setForm({ ...form, email: e.target.value })} /></Field>
          <div className="grid grid-cols-2 gap-4">
            <Field label="Role">
              <select className={INPUT} value={form.role} onChange={(e) => setForm({ ...form, role: e.target.value as Role })}>
                {ROLES.map((r) => <option key={r} value={r}>{r.toLowerCase()}</option>)}
              </select>
            </Field>
            <Field label="External ID" hint="e.g. roll number"><input className={INPUT} value={form.externalId} onChange={(e) => setForm({ ...form, externalId: e.target.value })} /></Field>
          </div>
          {form.role === 'STUDENT' ? (
            <Field label="Cohort codes" hint="Comma separated"><input className={INPUT} value={form.cohorts} onChange={(e) => setForm({ ...form, cohorts: e.target.value })} /></Field>
          ) : null}
          {error ? <Alert>{error}</Alert> : null}
        </form>
      )}
    </Modal>
  );
}

/** PRD USR-5 / AUTH-7: role, status (deactivation is immediate unless an attempt is running), default accommodation, links. */
function ManageUserDialog({ user, onClose }: { user: AdminUser; onClose: () => void }) {
  const client = useQueryClient();
  const me = useMe();
  const self = me.data?.id === user.id;
  const [role, setRole] = useState<Role>(user.role);
  const [extra, setExtra] = useState(user.defaultExtraTimePct);
  const [a11y, setA11y] = useState(user.defaultAccessibilityMode);
  const [link, setLink] = useState<{ link: Link; label: string } | null>(null);
  const [message, setMessage] = useState<{ tone: 'success' | 'error'; text: string } | null>(null);
  const call = async (fn: () => Promise<unknown>, ok: string) => {
    setMessage(null);
    try {
      await fn();
      await client.invalidateQueries({ queryKey: ['admin', 'users'] });
      setMessage({ tone: 'success', text: ok });
    } catch (e) {
      setMessage({ tone: 'error', text: e instanceof ApiError ? e.message : 'The change failed.' });
    }
  };
  return (
    <Modal title={user.fullName} onClose={onClose} wide actions={<Button variant="secondary" onClick={onClose}>Close</Button>}>
      <div className="space-y-5">
        <p className="text-sm text-slate-600">{user.email} · {user.status.toLowerCase()}</p>
        {message ? <Alert tone={message.tone}>{message.text}</Alert> : null}
        <div className="flex flex-wrap items-end gap-3">
          <Field label="Role" className="w-44">
            <select className={INPUT} value={role} disabled={self} onChange={(e) => setRole(e.target.value as Role)}>
              {ROLES.map((r) => <option key={r} value={r}>{r.toLowerCase()}</option>)}
            </select>
          </Field>
          <Button variant="secondary" disabled={self || role === user.role}
            onClick={() => void call(() => adminApi.updateUser(user.id, { role }), 'Role changed; the user signs in again.')}>Change role</Button>
        </div>
        {user.role === 'STUDENT' ? (
          <div className="flex flex-wrap items-end gap-3">
            <Field label="Default extra time (%)" className="w-44">
              <input type="number" min="0" max="100" className={INPUT} value={extra} onChange={(e) => setExtra(Number(e.target.value))} />
            </Field>
            <label className="mb-2 flex items-center gap-2 text-sm">
              <input type="checkbox" className="h-4 w-4 accent-emerald-600" checked={a11y} onChange={(e) => setA11y(e.target.checked)} />
              Accessibility mode by default
            </label>
            <Button variant="secondary" onClick={() => void call(() => adminApi.updateUser(user.id, { defaultExtraTimePct: extra, defaultAccessibilityMode: a11y }), 'Defaults saved; they apply to exams published from now on.')}>
              Save defaults
            </Button>
          </div>
        ) : null}
        <div className="flex flex-wrap gap-2 border-t border-slate-200 pt-4">
          {user.status === 'INVITED' ? (
            <Button variant="secondary" onClick={() => void adminApi.actionLink(user.id, 'INVITE').then((l) => setLink({ link: l, label: 'New invite link' }))}>New invite link</Button>
          ) : null}
          {user.status === 'ACTIVE' ? (
            <Button variant="secondary" onClick={() => void adminApi.actionLink(user.id, 'PASSWORD_RESET').then((l) => setLink({ link: l, label: 'Password reset link' }))}>Password reset link</Button>
          ) : null}
          {user.status === 'ACTIVE' || user.status === 'INVITED' ? (
            <Button variant="danger" disabled={self}
              onClick={() => void call(() => adminApi.updateUser(user.id, { status: 'DEACTIVATED' }),
                'Deactivated. New sign-ins are blocked; if an exam is running, the session ends when it finishes.')}>Deactivate</Button>
          ) : null}
          {user.status === 'DEACTIVATED' ? (
            <Button variant="secondary" onClick={() => void call(() => adminApi.updateUser(user.id, { status: 'ACTIVE' }), 'Reactivated.')}>Reactivate</Button>
          ) : null}
        </div>
        {link ? <LinkBox link={link.link} label={link.label} /> : null}
      </div>
    </Modal>
  );
}

/** PRD USR-1: validate first, then import everything or only the valid rows; invite links are returned. */
function ImportDialog({ onClose }: { onClose: () => void }) {
  const client = useQueryClient();
  const [file, setFile] = useState<File | null>(null);
  const [report, setReport] = useState<ImportReport | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const run = async (mode: 'validate' | 'commit' | 'commitValid') => {
    if (!file) {
      return;
    }
    setBusy(true);
    setError(null);
    try {
      const result = await adminApi.importUsers(file, mode);
      setReport(result);
      if (result.committed) {
        await client.invalidateQueries({ queryKey: ['admin', 'users'] });
      }
    } catch (e) {
      setError(e instanceof ApiError ? e.message : 'The import failed.');
    } finally {
      setBusy(false);
    }
  };
  const issues = report?.report.issues ?? [];
  return (
    <Modal title="Import users from CSV" onClose={onClose} wide
      actions={report?.committed ? <Button onClick={onClose}>Done</Button> : <>
        <Button variant="secondary" onClick={onClose}>Cancel</Button>
        {report && issues.length > 0 && report.report.validRows.length > 0 ? (
          <Button variant="secondary" disabled={busy} onClick={() => void run('commitValid')}>Import {report.report.validRows.length} valid rows</Button>
        ) : null}
        {report && issues.length === 0 ? <Button disabled={busy} onClick={() => void run('commit')}>Import {report.report.totalRows} users</Button> : null}
        {!report ? <Button disabled={!file || busy} onClick={() => void run('validate')}>Check file</Button> : null}
      </>}>
      <div className="space-y-4">
        <p className="text-sm text-slate-600">Columns: <code>name, email, role, externalId, cohort codes</code>. Nothing is imported until you confirm.</p>
        {!report?.committed ? (
          <input type="file" accept=".csv,text/csv" aria-label="CSV file" className="text-sm"
            onChange={(e) => { setFile(e.target.files?.[0] ?? null); setReport(null); }} />
        ) : null}
        {error ? <Alert>{error}</Alert> : null}
        {report && !report.committed ? (
          issues.length === 0 ? <Alert tone="success">All {report.report.totalRows} rows are valid.</Alert> : (
            <div>
              <Alert>{issues.length} problem{issues.length === 1 ? '' : 's'} in {report.report.totalRows} rows.</Alert>
              <ul className="mt-2 max-h-48 overflow-y-auto text-sm">
                {issues.map((i, k) => <li key={k} className="py-0.5"><span className="font-mono">row {i.row}</span> · {i.field}: {i.message}</li>)}
              </ul>
            </div>
          )
        ) : null}
        {report?.committed ? (
          <div>
            <Alert tone="success">Imported {report.invites.length} users. Share each invite link privately.</Alert>
            <Table head={['Row', 'Email', 'Invite link']}>
              {report.invites.map((i) => (
                <tr key={i.userId}><td className="px-4 py-2">{i.row}</td><td className="px-4 py-2">{i.email}</td>
                  <td className="max-w-xs truncate px-4 py-2 font-mono text-xs">{i.inviteUrl}</td></tr>
              ))}
            </Table>
          </div>
        ) : null}
      </div>
    </Modal>
  );
}
