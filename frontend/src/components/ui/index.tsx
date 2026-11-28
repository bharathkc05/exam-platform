import { useEffect, useId, useState, type ButtonHTMLAttributes, type ReactNode } from 'react';
import { Link } from 'react-router';
import { useTheme } from '@/lib/theme';
import { ChevronDownIcon, MoonIcon, SunIcon } from './icons';

/**
 * Shared primitives on the design system tokens (src/index.css, references 1-5): near-black canvas, flat bordered
 * panels, one green call to action with dark text, white-outline secondary actions. Every interactive element keeps a
 * visible focus ring for keyboard users (ACC-3, NFR-8).
 */

type Variant = 'primary' | 'secondary' | 'inverse' | 'danger' | 'dark';
type Size = 'sm' | 'md' | 'lg';

const VARIANTS: Record<Variant, string> = {
  // Reference: "Continue", "Grant Access", "Solve".
  primary: 'bg-accent text-accent-fg hover:bg-accent-hover disabled:bg-disabled disabled:text-disabled-fg',
  // Reference: "Back", "Sample Test" (outline in the foreground color).
  secondary: 'border border-fg text-fg hover:bg-fg/10 disabled:border-disabled disabled:text-disabled-fg',
  // Reference: "Submit Test", "Save & Proceed" (filled in the foreground color).
  inverse: 'bg-inverse text-inverse-fg hover:opacity-90 disabled:bg-disabled disabled:text-disabled-fg',
  danger: 'bg-danger text-white hover:opacity-90 disabled:bg-disabled disabled:text-disabled-fg',
  /** @deprecated kept for screens not yet rebuilt; same as secondary. */
  dark: 'border border-fg text-fg hover:bg-fg/10 disabled:border-disabled disabled:text-disabled-fg',
};

const SIZES: Record<Size, string> = {
  sm: 'h-9 px-4 text-body',
  md: 'h-11 px-[22px] text-body',
  lg: 'h-[54px] px-[22px] text-body',
};

const BASE = `inline-flex shrink-0 items-center justify-center gap-2 rounded-field font-semibold transition-colors
  disabled:cursor-not-allowed`;

export function Button({
  variant = 'primary',
  size = 'sm',
  className = '',
  ...props
}: ButtonHTMLAttributes<HTMLButtonElement> & { variant?: Variant; size?: Size }) {
  return <button type="button" className={`${BASE} ${SIZES[size]} ${VARIANTS[variant]} ${className}`} {...props} />;
}

/** Navigation styled as a button (a link must not wrap a button). */
export function LinkButton({ to, variant = 'primary', size = 'sm', children }: {
  to: string;
  variant?: Variant;
  size?: Size;
  children: ReactNode;
}) {
  return (
    <Link to={to} className={`${BASE} ${SIZES[size]} ${VARIANTS[variant]}`}>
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
    <section className={`rounded-box border border-line bg-surface ${className}`}>
      {title ? (
        <header className="flex items-center justify-between border-b border-line px-5 py-4">
          <h2 className="text-body font-semibold text-fg">{title}</h2>
          {actions}
        </header>
      ) : null}
      <div className="p-5">{children}</div>
    </section>
  );
}

export function Alert({ tone = 'error', children }: { tone?: 'error' | 'info' | 'success' | 'warning'; children: ReactNode }) {
  const tones = {
    error: 'border-danger/50 bg-danger-tint',
    info: 'border-info/40 bg-info-tint',
    success: 'border-accent/40 bg-accent-tint',
    warning: 'border-warning/50 bg-warning-tint',
  };
  return (
    <div role={tone === 'error' ? 'alert' : 'status'} className={`rounded-field border px-4 py-3 text-caption text-fg ${tones[tone]}`}>
      {children}
    </div>
  );
}

export function Spinner({ label = 'Loading' }: { label?: string }) {
  return (
    <div role="status" className="flex items-center gap-2 text-caption text-fg-muted">
      <span className="h-4 w-4 animate-spin rounded-full border-2 border-line-strong border-t-accent" aria-hidden />
      {label}…
    </div>
  );
}

export function Tag({ children, tone = 'neutral' }: { children: ReactNode; tone?: 'neutral' | 'green' | 'amber' | 'red' }) {
  const tones = {
    neutral: 'bg-raised text-fg-muted',
    green: 'bg-accent-tint text-accent-text',
    amber: 'bg-warning-tint text-warning',
    red: 'bg-danger-tint text-danger',
  };
  return <span className={`inline-flex items-center rounded-full px-2.5 py-0.5 text-caption font-medium ${tones[tone]}`}>{children}</span>;
}

/** The product mark: a neutral logotype of this platform (never another company's brand). */
export function Brand({ size = 'md' }: { size?: 'md' | 'lg' }) {
  const box = size === 'lg' ? 'h-9 w-9 text-body' : 'h-7 w-7 text-caption';
  return (
    <span className={`flex items-center gap-2 font-bold tracking-tight text-fg ${size === 'lg' ? 'text-section' : 'text-body'}`}>
      <span className={`flex items-center justify-center rounded-field bg-accent font-bold text-accent-fg ${box}`} aria-hidden>
        {'</>'}
      </span>
      ExamPlatform
    </span>
  );
}

/** The sun/moon switch shown at the top right of every reference screen. */
export function ThemeToggle({ className = '' }: { className?: string }) {
  const [theme, setTheme] = useTheme();
  const next = theme === 'dark' ? 'light' : 'dark';
  return (
    <button type="button" onClick={() => setTheme(next)} aria-label={`Switch to ${next} theme`}
      className={`inline-flex h-9 w-9 items-center justify-center rounded-full text-fg hover:bg-fg/10 ${className}`}>
      {theme === 'dark' ? <SunIcon /> : <MoonIcon />}
    </button>
  );
}

/** The step the dots showed last, so moving to the next page animates from there instead of jumping. */
let lastStepShown: number | null = null;

/**
 * Progress through a short multi-step flow (references 1-3): one pill per step, filled up to the current one
 * (step 1 one pill, step 2 two, step 3 three). Each page change animates the fill from the previous step.
 */
export function StepDots({ total, current, label }: { total: number; current: number; label?: string }) {
  const [shown, setShown] = useState(lastStepShown ?? current);
  useEffect(() => {
    const frame = requestAnimationFrame(() => setShown(current));
    lastStepShown = current;
    return () => cancelAnimationFrame(frame);
  }, [current]);
  return (
    <div className="flex items-center gap-2.5" role="img" aria-label={label ?? `Step ${current} of ${total}`}>
      {Array.from({ length: total }, (_, i) => (
        <span key={i} data-filled={i < shown}
          className={`h-3 w-[26px] rounded-full transition-colors duration-500 ease-out motion-reduce:transition-none
            ${i < shown ? 'bg-dot-active' : 'bg-dot'}`} />
      ))}
    </div>
  );
}

/**
 * A card that opens and closes from its header (reference 1 "Section Details", reference 3 permission rows).
 * The header is a real button with aria-expanded, so it works from the keyboard.
 */
export function Collapsible({ title, open, onToggle, children, className = '', headerClassName = '', after,
  disabled = false }: {
  title: ReactNode;
  open: boolean;
  onToggle: () => void;
  children: ReactNode;
  className?: string;
  headerClassName?: string;
  /** Shown next to the title, e.g. a check badge. */
  after?: ReactNode;
  /** A row that cannot be opened yet (an earlier step is not done). */
  disabled?: boolean;
}) {
  const id = useId();
  return (
    <section className={`overflow-hidden ${className}`}>
      <h3>
        <button type="button" aria-expanded={open} aria-controls={id} onClick={onToggle} disabled={disabled}
          className={`flex w-full items-center gap-3 text-left disabled:cursor-not-allowed ${headerClassName}`}>
          <span className="flex min-w-0 flex-1 items-center gap-2.5">{title}{after}</span>
          <ChevronDownIcon className={`shrink-0 transition-transform duration-200 ${open ? 'rotate-180' : ''}`} />
        </button>
      </h3>
      <div id={id} hidden={!open}>{children}</div>
    </section>
  );
}

/** Top bar of the in-app screens (reference 4): canvas background, hairline bottom border. */
export function AppHeader({ children }: { children?: ReactNode }) {
  return (
    <header className="flex h-16 items-center justify-between border-b border-line bg-canvas px-6">
      <Brand />
      <div className="flex items-center gap-4 text-caption text-fg-muted">
        {children}
        <ThemeToggle />
      </div>
    </header>
  );
}

export function Page({ children, header }: { children: ReactNode; header?: ReactNode }) {
  return (
    <div className="min-h-screen bg-canvas text-fg">
      {header ?? <AppHeader />}
      <main className="mx-auto w-full max-w-5xl px-6 py-8">{children}</main>
    </div>
  );
}

/** Shared input styling for forms (reference 2): black field, grey hairline, 6 px radius, 44 px tall. */
export const INPUT = `block h-11 w-full rounded-field border border-control bg-field px-[15px] text-body text-fg
  focus:border-fg focus:outline-none disabled:cursor-not-allowed disabled:border-line-strong disabled:text-fg-subtle`;

/** A labelled form control with an optional error message (announced to screen readers). */
export function Field({ label, error, hint, required = false, children, className = '' }: {
  label: string;
  error?: string | null;
  hint?: string;
  required?: boolean;
  children: ReactNode;
  className?: string;
}) {
  // Hint and error sit outside the <label> so they do not become part of the control's accessible name.
  return (
    <div className={className}>
      <label className="block">
        <span className="mb-2.5 block text-body text-fg-muted">
          {label}
          {required ? <span className="ml-1 text-danger" aria-hidden>*</span> : null}
        </span>
        {children}
      </label>
      {hint && !error ? <span className="mt-1.5 block text-caption text-fg-subtle">{hint}</span> : null}
      {error ? <span role="alert" className="mt-1.5 block text-caption text-danger">{error}</span> : null}
    </div>
  );
}

/**
 * A required agreement (reference 2): checkbox and text on a raised panel. The whole panel is the label, so the text
 * toggles the box too.
 */
export function CheckboxPanel({ checked, onChange, disabled = false, children }: {
  checked: boolean;
  onChange: (checked: boolean) => void;
  disabled?: boolean;
  children: ReactNode;
}) {
  return (
    <label className={`flex items-start gap-3.5 rounded-panel bg-raised px-[18px] py-[19px] text-note text-fg-muted
      ${disabled ? 'cursor-not-allowed opacity-60' : 'cursor-pointer'}`}>
      <input type="checkbox" checked={checked} disabled={disabled} onChange={(e) => onChange(e.target.checked)}
        className="mt-px h-6 w-6 shrink-0 cursor-[inherit] rounded-[4px] border-control accent-accent" />
      <span>{children}</span>
    </label>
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
      className="fixed inset-0 z-40 flex items-center justify-center bg-black/60 p-4">
      <div className={`flex max-h-[90vh] w-full flex-col rounded-box border border-line bg-surface text-fg shadow-2xl ${wide ? 'max-w-3xl' : 'max-w-md'}`}>
        <header className="flex items-center justify-between border-b border-line px-6 py-4">
          <h2 className="text-body font-semibold text-fg">{title}</h2>
          <button type="button" onClick={onClose} aria-label="Close" className="text-xl leading-none text-fg-subtle hover:text-fg">×</button>
        </header>
        <div className="overflow-y-auto px-6 py-4">{children}</div>
        {actions ? <footer className="flex justify-end gap-2 border-t border-line px-6 py-3">{actions}</footer> : null}
      </div>
    </div>
  );
}

/** A data table in the reference style: surface header, uppercase caption heads, hairline row dividers. */
export function Table({ head, children }: { head: ReactNode[]; children: ReactNode }) {
  return (
    <div className="overflow-x-auto rounded-box border border-line bg-canvas">
      <table className="min-w-full text-body">
        <thead className="table-head text-left">
          <tr className="border-b border-line">{head.map((h, i) => <th key={i} scope="col" className="px-[18px] py-3 font-normal">{h}</th>)}</tr>
        </thead>
        <tbody className="divide-y divide-line">{children}</tbody>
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
      <div className="text-caption text-fg-muted">{body}</div>
      {children}
    </Modal>
  );
}
