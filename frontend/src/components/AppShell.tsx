import type { ReactNode } from 'react';
import { Link, NavLink } from 'react-router';
import { ThemeToggle } from '@/components/ui';
import { UserMenu } from '@/components/UserMenu';
import { useMe } from '@/features/auth/session';
import type { Role } from '@/lib/api/types';

/**
 * The frame of every signed-in page, after reference Dashboard.png: a near-black top bar (wordmark, divider, the
 * role's sections as tabs with a green underline, theme switch and the account menu), a centred content column and a
 * footer link pill. The exam workspace and the pre-test flow keep their own full-screen layouts.
 */

interface Tab {
  to: string;
  label: string;
  /** Match only this exact path (the candidate's home). */
  end?: boolean;
}

export const TABS: Record<Role, Tab[]> = {
  STUDENT: [
    { to: '/', label: 'My tests', end: true },
    { to: '/me/privacy', label: 'Privacy & data' },
  ],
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
};

/** "ExamPlatform" with the green block, as the dashboard's wordmark. */
export function Wordmark({ onDark = false }: { onDark?: boolean }) {
  return (
    <span className={`flex items-center gap-1 text-[1.1875rem] font-bold tracking-tight ${onDark ? 'text-white' : 'text-fg'}`}>
      ExamPlatform<span aria-hidden className="ml-0.5 h-[15px] w-[9px] rounded-[1px] bg-accent" />
    </span>
  );
}

export function TopBar() {
  const me = useMe();
  const tabs = me.data ? TABS[me.data.role] : [];
  return (
    <header className="sticky top-0 z-30 flex h-[62px] shrink-0 items-center gap-4 border-b border-white/10 bg-[#141416] px-4 text-white sm:gap-6 sm:px-12">
      <Link to="/" aria-label="ExamPlatform home" className="shrink-0"><Wordmark onDark /></Link>
      <span aria-hidden className="hidden h-5 w-px bg-white/30 sm:block" />
      <nav aria-label="Sections" className="flex h-full min-w-0 items-stretch overflow-x-auto [scrollbar-width:none] [&::-webkit-scrollbar]:hidden">
        {tabs.map((tab) => (
          <NavLink key={tab.to} to={tab.to} end={tab.end}
            className={({ isActive }) => `flex shrink-0 items-center border-b-[3px] px-3 text-note transition-colors sm:px-6
              ${isActive ? 'border-accent font-semibold text-white' : 'border-transparent text-white/65 hover:text-white'}`}>
            {tab.label}
          </NavLink>
        ))}
      </nav>
      <div className="ml-auto flex shrink-0 items-center gap-2 sm:gap-5">
        <ThemeToggle className="!text-white hover:!bg-white/10" />
        <UserMenu onDark />
      </div>
    </header>
  );
}

/** The footer link pill at the bottom of reference Dashboard.png. */
function Footer() {
  const me = useMe();
  const link = 'text-caption text-link hover:underline';
  return (
    <footer className="mt-auto flex justify-center px-4 pb-10 pt-6">
      <nav aria-label="Footer" className="flex flex-wrap items-center justify-center gap-x-5 gap-y-1 rounded-box bg-surface px-6 py-3">
        <Link to="/" className={link}>Home</Link>
        <Link to="/me/profile" className={link}>Profile</Link>
        {me.data?.role === 'STUDENT' ? <Link to="/me/privacy" className={link}>Privacy &amp; my data</Link> : null}
        <span className="text-caption text-fg-subtle">© ExamPlatform</span>
      </nav>
    </footer>
  );
}

/** Signed-in page frame. `width="narrow"` for forms and single records. */
export function AppShell({ children, width = 'wide' }: { children: ReactNode; width?: 'wide' | 'narrow' }) {
  return (
    <div className="flex min-h-screen flex-col bg-canvas text-fg">
      <TopBar />
      <main className={`mx-auto w-full flex-1 px-4 pb-10 pt-8 sm:px-10 sm:pt-12 ${width === 'narrow' ? 'max-w-[1100px]' : 'max-w-[1480px]'}`}>
        {children}
      </main>
      <Footer />
    </div>
  );
}

/** A signed-in page in the shell; `bare` is a centred screen without navigation (e.g. while a test loads). */
export function Page({ children, bare = false, width = 'wide' }: { children: ReactNode; bare?: boolean; width?: 'wide' | 'narrow' }) {
  if (bare) {
    return <div className="flex min-h-screen items-center justify-center bg-canvas p-6 text-fg">{children}</div>;
  }
  return <AppShell width={width}>{children}</AppShell>;
}

/** Page title row (dashboard section style): title, optional crumb and description, actions on the right. */
export function PageHeading({ title, crumb, description, actions }: {
  title: ReactNode;
  crumb?: ReactNode;
  description?: ReactNode;
  actions?: ReactNode;
}) {
  return (
    <div className="mb-8 flex flex-wrap items-end justify-between gap-4">
      <div className="min-w-0">
        {crumb ? <div className="mb-1.5 text-caption text-fg-subtle">{crumb}</div> : null}
        <h1 className="text-[1.5rem] font-semibold leading-8 tracking-tight">{title}</h1>
        {description ? <p className="mt-1.5 text-note text-fg-muted">{description}</p> : null}
      </div>
      {actions ? <div className="flex flex-wrap gap-2">{actions}</div> : null}
    </div>
  );
}

/** A titled block of the page (dashboard: "Continue Practicing", "Prep Kits"), with an optional link on the right. */
export function Section({ title, description, aside, children, className = '' }: {
  title: ReactNode;
  description?: ReactNode;
  aside?: ReactNode;
  children: ReactNode;
  className?: string;
}) {
  return (
    <section className={`mt-12 first:mt-0 ${className}`}>
      <div className="mb-5 flex flex-wrap items-end justify-between gap-3">
        <div>
          <h2 className="text-section font-semibold sm:text-[1.375rem] sm:leading-8">{title}</h2>
          {description ? <p className="mt-1 text-note text-fg-muted">{description}</p> : null}
        </div>
        {aside}
      </div>
      {children}
    </section>
  );
}
