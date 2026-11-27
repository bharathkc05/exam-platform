import type { ButtonHTMLAttributes, ReactNode } from 'react';
import { Link } from 'react-router';

/**
 * Shared primitives (CLAUDE.md §6). Visual language of coding-assessment platforms: dark top bar, light grey canvas,
 * flat bordered panels, one green call to action. Visible focus everywhere for keyboard users (ACC-3, NFR-8).
 */

type Variant = 'primary' | 'secondary' | 'danger' | 'dark';

const VARIANTS: Record<Variant, string> = {
  primary: 'bg-emerald-600 text-white hover:bg-emerald-700 disabled:bg-emerald-300',
  secondary: 'bg-white text-slate-800 border border-slate-300 hover:bg-slate-50 disabled:text-slate-400',
  danger: 'bg-red-600 text-white hover:bg-red-700 disabled:bg-red-300',
  dark: 'bg-white/10 text-white border border-white/20 hover:bg-white/20 disabled:text-white/40',
};

const BASE = `inline-flex items-center justify-center gap-2 rounded px-4 py-2 text-sm font-semibold transition-colors
  focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-emerald-500
  disabled:cursor-not-allowed`;

export function Button({
  variant = 'primary',
  className = '',
  ...props
}: ButtonHTMLAttributes<HTMLButtonElement> & { variant?: Variant }) {
  return <button type="button" className={`${BASE} ${VARIANTS[variant]} ${className}`} {...props} />;
}

/** Navigation styled as a button (a link must not wrap a button). */
export function LinkButton({ to, variant = 'primary', children }: { to: string; variant?: Variant; children: ReactNode }) {
  return (
    <Link to={to} className={`${BASE} ${VARIANTS[variant]}`}>
      {children}
    </Link>
  );
}

export function Card({ title, actions, children, className = '' }: {
  title?: ReactNode;
  actions?: ReactNode;
  children: ReactNode;
  className?: string;
}) {
  return (
    <section className={`rounded-md border border-slate-200 bg-white ${className}`}>
      {title ? (
        <header className="flex items-center justify-between border-b border-slate-200 px-5 py-3">
          <h2 className="text-base font-semibold text-slate-900">{title}</h2>
          {actions}
        </header>
      ) : null}
      <div className="p-5">{children}</div>
    </section>
  );
}

export function Alert({ tone = 'error', children }: { tone?: 'error' | 'info' | 'success' | 'warning'; children: ReactNode }) {
  const tones = {
    error: 'border-red-200 bg-red-50 text-red-900',
    info: 'border-sky-200 bg-sky-50 text-sky-900',
    success: 'border-emerald-200 bg-emerald-50 text-emerald-900',
    warning: 'border-amber-200 bg-amber-50 text-amber-900',
  };
  return (
    <div role={tone === 'error' ? 'alert' : 'status'} className={`rounded border px-4 py-3 text-sm ${tones[tone]}`}>
      {children}
    </div>
  );
}

export function Spinner({ label = 'Loading' }: { label?: string }) {
  return (
    <div role="status" className="flex items-center gap-2 text-sm text-slate-600">
      <span className="h-4 w-4 animate-spin rounded-full border-2 border-slate-300 border-t-emerald-600" aria-hidden />
      {label}…
    </div>
  );
}

export function Tag({ children, tone = 'neutral' }: { children: ReactNode; tone?: 'neutral' | 'green' | 'amber' | 'red' }) {
  const tones = {
    neutral: 'bg-slate-100 text-slate-700',
    green: 'bg-emerald-50 text-emerald-800',
    amber: 'bg-amber-50 text-amber-800',
    red: 'bg-red-50 text-red-800',
  };
  return <span className={`inline-flex items-center rounded px-2 py-0.5 text-xs font-medium ${tones[tone]}`}>{children}</span>;
}

/** The product mark: a neutral logotype of this platform (not another company's brand). */
export function Brand({ light = true }: { light?: boolean }) {
  return (
    <span className={`flex items-center gap-2 font-bold tracking-tight ${light ? 'text-white' : 'text-slate-900'}`}>
      <span className="flex h-7 w-7 items-center justify-center rounded bg-emerald-500 text-sm text-white" aria-hidden>
        {'</>'}
      </span>
      ExamPlatform
    </span>
  );
}

export function AppHeader({ children }: { children?: ReactNode }) {
  return (
    <header className="flex h-14 items-center justify-between bg-slate-900 px-6">
      <Brand />
      <div className="flex items-center gap-3 text-sm text-slate-300">{children}</div>
    </header>
  );
}

export function Page({ children, header }: { children: ReactNode; header?: ReactNode }) {
  return (
    <div className="min-h-screen bg-slate-100">
      {header ?? <AppHeader />}
      <main className="mx-auto w-full max-w-5xl px-6 py-8">{children}</main>
    </div>
  );
}

/** Shared input styling for forms. */
export const INPUT = `block w-full rounded border border-slate-300 bg-white px-3 py-2 text-sm text-slate-900
  focus:border-emerald-500 focus:outline-none focus:ring-2 focus:ring-emerald-200 disabled:bg-slate-50 disabled:text-slate-500`;

/** A labelled form control with an optional error message (announced to screen readers). */
export function Field({ label, error, hint, children, className = '' }: {
  label: string;
  error?: string | null;
  hint?: string;
  children: ReactNode;
  className?: string;
}) {
  // Hint and error sit outside the <label> so they do not become part of the control's accessible name.
  return (
    <div className={`text-sm ${className}`}>
      <label className="block">
        <span className="mb-1 block font-medium text-slate-800">{label}</span>
        {children}
      </label>
      {hint && !error ? <span className="mt-1 block text-xs text-slate-500">{hint}</span> : null}
      {error ? <span role="alert" className="mt-1 block text-xs text-red-700">{error}</span> : null}
    </div>
  );
}

/** Modal dialog with a title bar, body and action row; Escape closes it. */
export function Modal({ title, children, actions, onClose, wide = false }: {
  title: string;
  children: ReactNode;
  actions?: ReactNode;
  onClose: () => void;
  wide?: boolean;
}) {
  return (
    <div role="dialog" aria-modal="true" aria-label={title}
      onKeyDown={(e) => e.key === 'Escape' && onClose()}
      className="fixed inset-0 z-40 flex items-center justify-center bg-slate-900/60 p-4">
      <div className={`flex max-h-[90vh] w-full flex-col rounded-md bg-white shadow-xl ${wide ? 'max-w-3xl' : 'max-w-md'}`}>
        <header className="flex items-center justify-between border-b border-slate-200 px-6 py-4">
          <h2 className="text-base font-semibold text-slate-900">{title}</h2>
          <button type="button" onClick={onClose} aria-label="Close" className="text-xl leading-none text-slate-500 hover:text-slate-800">×</button>
        </header>
        <div className="overflow-y-auto px-6 py-4">{children}</div>
        {actions ? <footer className="flex justify-end gap-2 border-t border-slate-200 px-6 py-3">{actions}</footer> : null}
      </div>
    </div>
  );
}

/** A plain data table in the platform style: grey header row, row dividers, hover. */
export function Table({ head, children }: { head: ReactNode[]; children: ReactNode }) {
  return (
    <div className="overflow-x-auto rounded-md border border-slate-200 bg-white">
      <table className="min-w-full divide-y divide-slate-200 text-sm">
        <thead className="bg-slate-50 text-left text-xs font-semibold uppercase tracking-wide text-slate-600">
          <tr>{head.map((h, i) => <th key={i} scope="col" className="px-4 py-3">{h}</th>)}</tr>
        </thead>
        <tbody className="divide-y divide-slate-100">{children}</tbody>
      </table>
    </div>
  );
}

/** A confirmation step in the platform style (instead of the browser's native confirm). */
export function ConfirmDialog({ title, body, confirmLabel, danger = false, onConfirm, onCancel, children }: {
  title: string;
  body: ReactNode;
  confirmLabel: string;
  danger?: boolean;
  onConfirm: () => void;
  onCancel: () => void;
  children?: ReactNode;
}) {
  return (
    <Modal title={title} onClose={onCancel}
      actions={<>
        <Button variant="secondary" onClick={onCancel}>Cancel</Button>
        <Button variant={danger ? 'danger' : 'primary'} onClick={onConfirm}>{confirmLabel}</Button>
      </>}>
      <div className="text-sm text-slate-700">{body}</div>
      {children}
    </Modal>
  );
}
