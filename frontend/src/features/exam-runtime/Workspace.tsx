import { useEffect, useState, type ReactNode } from 'react';
import { Button, Collapsible, ThemeToggle } from '@/components/ui';
import { BookmarkIcon, CheckCircleIcon, ClockIcon, FileTextIcon, HandIcon, HelpCircleIcon, LockIcon, PanelLeftIcon } from '@/components/ui/icons';
import type { LiveStatus } from '@/lib/live/publisher';
import { formatCountdown, remainingMs } from '@/lib/time/serverClock';
import { TYPE_LABEL } from './QuestionView';
import { isAnswered, useRuntime } from './runtimeStore';

/**
 * The exam workspace chrome of references 4 and 5: the top bar (timer pill, status, theme, help and the main action),
 * the section/question list (reference 4) and the question-number rail (reference 5). The timer only displays
 * `deadline − (clientNow + offset)` (ATT-4); it never decides anything.
 */

function useTick(ms = 250): number {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const id = setInterval(() => setNow(Date.now()), ms);
    return () => clearInterval(id);
  }, [ms]);
  return now;
}

/** The green countdown pill; red in the last five minutes. */
export function TimerPill({ deadline, label, prefix }: { deadline: string | null; label: string; prefix?: string }) {
  const offset = useRuntime((s) => s.offsetMs);
  const now = useTick();
  const left = remainingMs(deadline, offset, now);
  const low = left < 5 * 60_000;
  return (
    <span role="timer" aria-label={label}
      className={`inline-flex h-[26px] items-center gap-1.5 rounded-full px-3 text-caption font-semibold tabular-nums
        ${low ? 'bg-danger-tint text-danger' : 'bg-accent-tint text-accent-text'}`}>
      <ClockIcon size={14} strokeWidth={2} />
      {prefix ? <span className="font-medium">{prefix}</span> : null}
      {formatCountdown(left)}
    </span>
  );
}

/** PRD SAV-3: All saved / Saving… / Offline — N answers pending. */
function SyncStatus() {
  const sync = useRuntime((s) => s.sync);
  const text = sync.status === 'saved' ? 'All changes saved'
    : sync.status === 'saving' ? 'Saving…'
    : `Offline: ${sync.pending} answer${sync.pending === 1 ? '' : 's'} waiting to save`;
  const dot = sync.status === 'offline' ? 'bg-warning' : sync.status === 'saving' ? 'bg-info animate-pulse' : 'bg-accent';
  return (
    <span className="hidden items-center gap-2 text-caption text-fg-muted sm:flex" role="status" aria-live="polite">
      <span className={`h-2 w-2 rounded-full ${dot}`} aria-hidden />{text}
    </span>
  );
}

/** PRD LIV-1, PRV-1: candidates always see when they are streamed live to a proctor. */
function LiveStatusBadge({ status }: { status: LiveStatus }) {
  const [dot, text] = status === 'live' ? ['bg-danger', 'Live proctored']
    : status === 'off' ? ['bg-control', 'Live feed off'] : ['bg-warning animate-pulse', 'Connecting live feed…'];
  return (
    <span className="flex items-center gap-2 text-caption text-fg-muted" role="status" aria-live="polite">
      <span className={`h-2 w-2 rounded-full ${dot}`} aria-hidden />{text}
    </span>
  );
}

const ICON_BUTTON = 'inline-flex h-9 w-9 items-center justify-center rounded-full text-fg hover:bg-fg/10 disabled:opacity-50';

export function TopBar({ action, live, onHelp, onRaiseHand, handRaised }: {
  /** "Submit Test" on the list, "Save & Proceed" on a question. */
  action: ReactNode;
  live: LiveStatus | null;
  onHelp: () => void;
  onRaiseHand: (() => void) | null;
  handRaised: boolean;
}) {
  const attempt = useRuntime((s) => s.attempt);
  const sectionTimed = Boolean(attempt?.sectionDeadline && attempt.sectionDeadline !== attempt.deadline);
  return (
    <header className="flex h-16 shrink-0 items-center justify-between gap-4 border-b border-line bg-canvas px-[14px]">
      <div className="flex min-w-0 items-center gap-3">
        <TimerPill deadline={attempt?.deadline ?? null} label="Test time left" />
        {sectionTimed ? <TimerPill deadline={attempt?.sectionDeadline ?? null} label="Section time left" prefix="Section" /> : null}
        <SyncStatus />
      </div>
      <div className="flex items-center gap-[18px]">
        {live ? <LiveStatusBadge status={live} /> : null}
        {onRaiseHand ? (
          <button type="button" onClick={onRaiseHand} disabled={handRaised} className={ICON_BUTTON}
            aria-label={handRaised ? 'Hand raised' : 'Raise hand'} title={handRaised ? 'Hand raised' : 'Raise hand'}>
            <HandIcon className={handRaised ? 'text-accent-text' : ''} />
          </button>
        ) : null}
        <ThemeToggle />
        <button type="button" onClick={onHelp} className={ICON_BUTTON} aria-label="Help" title="Help">
          <HelpCircleIcon />
        </button>
        {action}
      </div>
    </header>
  );
}

/** First line of the statement, as the question's name in the list. */
function shortStem(stem: string): string {
  const line = stem.trim().split('\n')[0] ?? '';
  return line.length > 90 ? `${line.slice(0, 87)}…` : line;
}

/**
 * Reference 4: every section as a card; the current one is open with its questions (bookmark, type, Solve). Locked
 * sections cannot reopen and later ones open only after this one is finished (ATT-3), so their cards stay closed.
 */
export function SectionOverview({ onSolve, onNextSection }: { onSolve: (index: number) => void; onNextSection: () => void }) {
  const { attempt, section, answers, marked, toggleMark } = useRuntime();
  const [open, setOpen] = useState(true);
  if (!attempt) {
    return null;
  }
  const lastSection = attempt.currentSection >= attempt.sections.length;
  return (
    <div className="mx-auto w-full max-w-[1134px] px-6 pb-16 pt-12 lg:pt-[66px]">
      <h1 className="text-title font-bold text-fg">{attempt.examTitle}</h1>
      <div className="mt-[30px] space-y-4">
        {attempt.sections.map((summary) => {
          const current = summary.status === 'CURRENT';
          const after = summary.status === 'LOCKED' ? (
            <span className="ml-1 inline-flex items-center gap-1.5 text-caption text-fg-subtle"><LockIcon size={14} />Submitted</span>
          ) : summary.status === 'UPCOMING' ? (
            <span className="ml-1 text-caption text-fg-subtle">Opens after the current section</span>
          ) : (
            <span className="ml-1 text-caption text-fg-subtle">
              {summary.itemCount} question{summary.itemCount === 1 ? '' : 's'}
              {summary.durationSeconds ? ` · ${Math.round(summary.durationSeconds / 60)} min` : ''}
            </span>
          );
          return (
            <Collapsible key={summary.ordinal} title={<span className="text-body text-fg">{summary.title}</span>} after={after}
              open={current && open} onToggle={() => setOpen((o) => !o)} disabled={!current}
              className="rounded-panel border border-line bg-canvas"
              headerClassName="h-[66px] bg-surface px-[18px] text-fg disabled:opacity-70">
              {current && section ? (
                <>
                  {section.instructions ? (
                    <p className="whitespace-pre-wrap border-t border-line px-[18px] py-3 text-note text-fg-muted">{section.instructions}</p>
                  ) : null}
                  <table className="w-full table-fixed border-t border-line text-body">
                    <thead className="table-head text-left">
                      <tr className="border-b border-line">
                        <th scope="col" className="w-[40%] px-[18px] py-[11px] font-normal">Question</th>
                        <th scope="col" className="px-[18px] py-[11px] font-normal">Type</th>
                        <th scope="col" className="w-36 px-[18px] py-[11px] text-right font-normal">Action</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-line">
                      {section.items.map((item, i) => {
                        const isMarked = Boolean(marked[item.itemKey]);
                        const answered = isAnswered(answers[item.itemKey]);
                        return (
                          <tr key={item.itemKey} className="h-16">
                            <td className="px-[18px]">
                              <div className="flex min-w-0 items-center gap-3">
                                <button type="button" onClick={() => toggleMark(item.itemKey)} aria-pressed={isMarked}
                                  aria-label={`${isMarked ? 'Remove the review mark from' : 'Mark for review:'} question ${i + 1}`}
                                  className={`shrink-0 rounded-field p-0.5 hover:bg-fg/10 ${isMarked ? 'text-warning' : 'text-fg'}`}>
                                  <BookmarkIcon size={18} filled={isMarked} />
                                </button>
                                <span className="truncate text-fg" title={item.stem}>{i + 1}. {shortStem(item.stem)}</span>
                              </div>
                            </td>
                            <td className="px-[18px] text-fg">{TYPE_LABEL[item.type]}</td>
                            <td className="px-[18px]">
                              <div className="flex items-center justify-end gap-3">
                                {answered ? (
                                  <CheckCircleIcon size={18} className="text-accent-text" role="img" aria-hidden={false}
                                    aria-label="Answered" />
                                ) : null}
                                <Button onClick={() => onSolve(i)} aria-label={`Solve question ${i + 1}`}
                                  className="h-9 w-[76px] px-0">
                                  Solve
                                </Button>
                              </div>
                            </td>
                          </tr>
                        );
                      })}
                    </tbody>
                  </table>
                </>
              ) : null}
            </Collapsible>
          );
        })}
      </div>
      {!lastSection ? (
        <div className="mt-6 flex flex-wrap items-center justify-between gap-4 rounded-panel border border-line px-[18px] py-4">
          <p className="text-note text-fg-muted">Done with this section? The next one opens once you move on, and this one locks.</p>
          <Button variant="secondary" onClick={onNextSection}>Next Section</Button>
        </div>
      ) : null}
    </div>
  );
}

/**
 * Reference 5 rail: back to the list, the section label and one number per question. States (ATT-7): current (green
 * frame), answered (green number), visited, not visited (dimmed), marked for review (amber corner).
 */
export function QuestionRail({ onList }: { onList: () => void }) {
  const { section, answers, visited, marked, currentIndex, set } = useRuntime();
  return (
    <>
      <nav aria-label="Questions" className="flex w-[72px] shrink-0 flex-col items-center gap-2 overflow-y-auto border-r border-line py-[14px]">
        <button type="button" onClick={onList} aria-label="Back to the question list" title="Question list"
          className="mb-1 inline-flex h-11 w-11 items-center justify-center rounded-field border border-line-strong text-fg hover:bg-fg/10">
          <PanelLeftIcon size={22} />
        </button>
        {section ? <span className="py-1 text-caption font-semibold text-fg-subtle">S{section.ordinal}</span> : null}
        <ol className="flex flex-col items-center gap-2">
          {section?.items.map((item, i) => {
            const answered = isAnswered(answers[item.itemKey]);
            const isMarked = Boolean(marked[item.itemKey]);
            const state = [answered ? 'answered' : visited[item.itemKey] ? 'visited' : 'not visited',
              isMarked ? 'marked for review' : null].filter(Boolean).join(', ');
            const current = i === currentIndex;
            return (
              <li key={item.itemKey}>
                <button type="button" onClick={() => set({ currentIndex: i })} aria-current={current ? 'step' : undefined}
                  aria-label={`Question ${i + 1}, ${state}`}
                  className={`relative flex h-[34px] w-[34px] items-center justify-center rounded-field text-body font-semibold
                    ${current ? 'border border-accent' : 'border border-transparent hover:bg-fg/10'}
                    ${answered ? 'text-accent-text' : visited[item.itemKey] || current ? 'text-fg' : 'text-fg-subtle'}`}>
                  {i + 1}
                  {isMarked ? <span aria-hidden className="absolute -right-0.5 -top-0.5 h-2 w-2 rounded-full bg-warning" /> : null}
                </button>
              </li>
            );
          })}
        </ol>
      </nav>
      <div className="hidden w-[60px] shrink-0 border-r border-line md:block" role="tablist" aria-label="Question panes">
        <div role="tab" aria-selected="true" title="Problem" aria-label="Problem"
          className="flex h-[54px] items-center justify-center border-b border-line text-fg">
          <FileTextIcon />
        </div>
      </div>
    </>
  );
}

/** The help dialog content: how the workspace behaves and what the rail colours mean. */
export function HelpContent({ live }: { live: boolean }) {
  return (
    <div className="space-y-4 text-note text-fg-muted">
      <ul className="list-disc space-y-1.5 pl-5">
        <li>Your answers save automatically, also while you are offline. The status next to the timer shows it.</li>
        <li>The timer is set by the server and keeps running if you disconnect or reload.</li>
        <li>Moving to the next section locks the current one; you cannot return to it.</li>
        <li>Use the bookmark to mark a question for review. It does not affect your score.</li>
        {live ? <li>Use the hand icon to send a short message to your proctor.</li> : null}
      </ul>
      <div>
        <h3 className="mb-2 text-caption font-semibold uppercase tracking-[0.06em] text-fg-subtle">Question numbers</h3>
        <dl className="grid grid-cols-[auto_1fr] items-center gap-x-3 gap-y-2">
          <dt><span className="flex h-7 w-7 items-center justify-center rounded-field border border-accent font-semibold text-fg">1</span></dt>
          <dd>The question you are on</dd>
          <dt><span className="flex h-7 w-7 items-center justify-center font-semibold text-accent-text">2</span></dt>
          <dd>Answered</dd>
          <dt><span className="flex h-7 w-7 items-center justify-center font-semibold text-fg">3</span></dt>
          <dd>Opened, not answered</dd>
          <dt><span className="flex h-7 w-7 items-center justify-center font-semibold text-fg-subtle">4</span></dt>
          <dd>Not opened yet</dd>
          <dt><span className="relative flex h-7 w-7 items-center justify-center font-semibold text-fg">5<span className="absolute right-0 top-0 h-2 w-2 rounded-full bg-warning" /></span></dt>
          <dd>Marked for review</dd>
        </dl>
      </div>
    </div>
  );
}
