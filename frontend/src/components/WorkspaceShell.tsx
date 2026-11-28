import type { ReactNode } from 'react';
import { NavLink } from 'react-router';
import { Brand, Button, ThemeToggle } from '@/components/ui';
import { useLogout, useMe } from '@/features/auth/session';
import type { Role } from '@/lib/api/types';

const TABS: Record<Role, { to: string; label: string }[]> = {
  EXAMINER: [
    { to: '/author/banks', label: 'Library' },
    { to: '/author/papers', label: 'Papers' },
    { to: '/author/exams', label: 'Exams' },
    { to: '/review', label: 'Review' },
  ],
  ADMIN: [
    { to: '/admin/users', label: 'Users' },
    { to: '/admin/cohorts', label: 'Cohorts' },
    { to: '/live', label: 'Live' },
    { to: '/review', label: 'Review' },
    { to: '/admin/audit', label: 'Audit' },
    { to: '/admin/privacy', label: 'Privacy' },
  ],
  PROCTOR: [
    { to: '/live', label: 'Live' },
    { to: '/review', label: 'Review' },
  ],
  STUDENT: [],
};

/** Staff workspace frame: the reference top bar (canvas, hairline border) with the role's tabs, then the content. */
export function ExaminerShell({ children }: { children: ReactNode }) {
  const me = useMe();
  const logout = useLogout();
  const tabs = me.data ? TABS[me.data.role] : [];
  return (
    <div className="min-h-screen bg-canvas text-fg">
      <header className="flex h-16 items-center gap-8 border-b border-line bg-canvas px-6">
        <Brand />
        <nav className="flex h-full gap-1" aria-label="Workspace">
          {tabs.map((tab) => (
            <NavLink key={tab.to} to={tab.to}
              className={({ isActive }) => `flex h-full items-center border-b-2 px-3 text-caption font-semibold transition-colors
                ${isActive ? 'border-accent text-fg' : 'border-transparent text-fg-subtle hover:text-fg'}`}>
              {tab.label}
            </NavLink>
          ))}
        </nav>
        <div className="ml-auto flex items-center gap-4 text-caption text-fg-muted">
          <span>{me.data?.fullName}</span>
          <ThemeToggle />
          <Button variant="secondary" onClick={() => logout.mutate()}>Sign out</Button>
        </div>
      </header>
      <main className="mx-auto w-full max-w-7xl px-6 py-6">{children}</main>
    </div>
  );
}

/** The same frame under a role-neutral name for admin and reviewer pages. */
export const WorkspaceShell = ExaminerShell;

/** Page title row with optional breadcrumb and actions. */
export function PageHeading({ title, crumb, actions }: { title: ReactNode; crumb?: ReactNode; actions?: ReactNode }) {
  return (
    <div className="mb-5 flex flex-wrap items-end justify-between gap-3">
      <div>
        {crumb ? <div className="mb-1 text-xs text-slate-500">{crumb}</div> : null}
        <h1 className="text-2xl font-bold text-slate-900">{title}</h1>
      </div>
      {actions ? <div className="flex flex-wrap gap-2">{actions}</div> : null}
    </div>
  );
}

/** Underlined tab strip for sub-pages (e.g. an exam's Overview / Candidates / Results). */
export function Tabs<T extends string>({ tabs, value, onChange }: { tabs: { id: T; label: string }[]; value: T; onChange: (id: T) => void }) {
  return (
    <div role="tablist" className="mb-5 flex gap-1 border-b border-slate-200">
      {tabs.map((tab) => (
        <button key={tab.id} type="button" role="tab" aria-selected={tab.id === value} onClick={() => onChange(tab.id)}
          className={`-mb-px border-b-2 px-4 py-2 text-sm font-semibold ${tab.id === value
            ? 'border-emerald-600 text-emerald-700' : 'border-transparent text-slate-600 hover:text-slate-900'}`}>
          {tab.label}
        </button>
      ))}
    </div>
  );
}
