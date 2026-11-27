import type { ReactNode } from 'react';
import { NavLink } from 'react-router';
import { Brand, Button } from '@/components/ui';
import { useLogout, useMe } from '@/features/auth/session';

const TABS = [
  { to: '/author/banks', label: 'Library' },
  { to: '/author/papers', label: 'Papers' },
];

/** Examiner workspace frame: dark top bar with section tabs, then a wide content area. */
export function ExaminerShell({ children, actions }: { children: ReactNode; actions?: ReactNode }) {
  const me = useMe();
  const logout = useLogout();
  return (
    <div className="min-h-screen bg-slate-100">
      <header className="flex h-14 items-center gap-8 bg-slate-900 px-6">
        <Brand />
        <nav className="flex h-full gap-1" aria-label="Workspace">
          {TABS.map((tab) => (
            <NavLink key={tab.to} to={tab.to}
              className={({ isActive }) => `flex h-full items-center border-b-2 px-3 text-sm font-semibold transition-colors
                ${isActive ? 'border-emerald-500 text-white' : 'border-transparent text-slate-400 hover:text-slate-200'}`}>
              {tab.label}
            </NavLink>
          ))}
        </nav>
        <div className="ml-auto flex items-center gap-3 text-sm text-slate-300">
          <span>{me.data?.fullName}</span>
          <Button variant="dark" onClick={() => logout.mutate()}>Sign out</Button>
        </div>
      </header>
      {actions ? <div className="border-b border-slate-200 bg-white px-6 py-3">{actions}</div> : null}
      <main className="mx-auto w-full max-w-7xl px-6 py-6">{children}</main>
    </div>
  );
}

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
