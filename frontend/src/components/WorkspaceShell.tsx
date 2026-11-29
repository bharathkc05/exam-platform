import { AppShell, PageHeading } from '@/components/AppShell';

/**
 * Staff pages use the same frame as every other signed-in page (reference Dashboard.png); these names stay so the
 * staff screens need no import changes.
 */
export const ExaminerShell = AppShell;
export const WorkspaceShell = AppShell;
export { PageHeading };

/** Underlined tab strip for sub-pages (e.g. an exam's Overview / Candidates / Results), green like the top bar. */
export function Tabs<T extends string>({ tabs, value, onChange }: { tabs: { id: T; label: string }[]; value: T; onChange: (id: T) => void }) {
  return (
    <div role="tablist" className="mb-8 flex gap-1 overflow-x-auto border-b border-line">
      {tabs.map((tab) => (
        <button key={tab.id} type="button" role="tab" aria-selected={tab.id === value} onClick={() => onChange(tab.id)}
          className={`-mb-px shrink-0 border-b-[3px] px-4 py-2.5 text-note transition-colors ${tab.id === value
            ? 'border-accent font-semibold text-fg' : 'border-transparent text-fg-muted hover:text-fg'}`}>
          {tab.label}
        </button>
      ))}
    </div>
  );
}
