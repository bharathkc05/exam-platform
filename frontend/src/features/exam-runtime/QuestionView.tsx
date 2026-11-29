import { useRef, useState, type CSSProperties, type KeyboardEvent, type PointerEvent } from 'react';
import { BookmarkIcon } from '@/components/ui/icons';
import type { AnswerPayload, Item, QuestionType } from '@/lib/api/types';
import { Spotlight } from './Spotlight';

/** Type names in the question list (reference 4 "TYPE" column). */
export const TYPE_LABEL: Record<QuestionType, string> = {
  MCQ_SINGLE: 'Multiple Choice',
  MCQ_MULTI: 'Multiple Answers',
  TRUE_FALSE: 'True or False',
  FILL_BLANK: 'Fill in the Blank',
  CODE: 'Coding',
};

const PANE_KEY = 'ep-question-pane';
const PANE_MIN = 320;
const PANE_DEFAULT = 536;

function savedPaneWidth(): number {
  try {
    const value = Number(window.localStorage.getItem(PANE_KEY));
    return Number.isFinite(value) && value >= PANE_MIN ? value : PANE_DEFAULT;
  } catch {
    return PANE_DEFAULT;
  }
}

/**
 * One item as the split workspace of reference 5: the statement on the left with its bookmark (mark for review,
 * ATT-7), the answer on the right, and a draggable divider between them (arrow keys move it too). Option cards are
 * fully clickable (SPT-3) and every control is a native input, so the exam is keyboard-operable (ACC-3). Option IDs
 * are the per-attempt opaque ones; nothing here knows the key. The spotlight covers MCQ and true/false only (SPT-1).
 */
export function QuestionView({
  item,
  number,
  payload,
  readOnly,
  onAnswer,
  marked = false,
  onToggleMark,
  spotlight = { enabled: false, radius: 120 },
}: {
  item: Item;
  number: number;
  payload: AnswerPayload | undefined;
  readOnly: boolean;
  onAnswer: (payload: AnswerPayload) => void;
  marked?: boolean;
  onToggleMark?: () => void;
  spotlight?: { enabled: boolean; radius: number };
}) {
  const spotlighted = spotlight.enabled && (item.type === 'MCQ_SINGLE' || item.type === 'MCQ_MULTI' || item.type === 'TRUE_FALSE');
  const [pane, setPane] = useState(savedPaneWidth);
  const container = useRef<HTMLDivElement>(null);

  const resize = (width: number) => {
    const max = Math.max(PANE_MIN, (container.current?.clientWidth ?? 1200) * 0.65);
    const next = Math.round(Math.min(max, Math.max(PANE_MIN, width)));
    setPane(next);
    try {
      window.localStorage.setItem(PANE_KEY, String(next));
    } catch {
      // per-viewer convenience only
    }
  };
  const onDrag = (e: PointerEvent<HTMLDivElement>) => {
    if (e.buttons !== 1 || !container.current) {
      return;
    }
    resize(e.clientX - container.current.getBoundingClientRect().left);
  };
  const onKey = (e: KeyboardEvent<HTMLDivElement>) => {
    if (e.key === 'ArrowLeft' || e.key === 'ArrowRight') {
      e.preventDefault();
      resize(pane + (e.key === 'ArrowLeft' ? -24 : 24));
    }
  };

  return (
    <Spotlight enabled={spotlighted} radius={spotlight.radius}>
      <div ref={container} className="flex min-h-full flex-col lg:h-full lg:flex-row" style={{ '--pane': `${pane}px` } as CSSProperties}>
        <section className="no-select shrink-0 overflow-y-auto border-b border-line px-[27px] py-5 lg:w-[var(--pane)] lg:border-b-0"
          aria-labelledby={`stem-title-${item.itemKey}`}>
          <div className="flex items-start gap-3">
            {onToggleMark ? (
              <button type="button" onClick={onToggleMark} aria-pressed={marked}
                aria-label={marked ? 'Remove the review mark' : 'Mark for review'}
                title={marked ? 'Marked for review' : 'Mark for review'}
                className={`mt-1 shrink-0 rounded-field p-0.5 hover:bg-fg/10 ${marked ? 'text-warning' : 'text-fg'}`}>
                <BookmarkIcon size={24} filled={marked} />
              </button>
            ) : null}
            <h2 id={`stem-title-${item.itemKey}`} className="text-title font-bold text-fg">Question {number}</h2>
          </div>
          <p className="mt-2 text-caption text-fg-subtle">
            {item.marks} mark{item.marks === 1 ? '' : 's'}
            {item.negativeMarks > 0 ? <span className="text-danger"> · −{item.negativeMarks} if wrong</span> : null}
          </p>
          <p className="mt-4 whitespace-pre-wrap text-body text-fg">{item.stem}</p>
        </section>
        <div role="separator" aria-orientation="vertical" aria-label="Resize the question pane" tabIndex={0}
          aria-valuenow={pane} aria-valuemin={PANE_MIN}
          onPointerDown={(e) => e.currentTarget.setPointerCapture(e.pointerId)} onPointerMove={onDrag} onKeyDown={onKey}
          className="hidden w-[3px] shrink-0 cursor-col-resize bg-line-strong hover:bg-accent focus-visible:bg-accent lg:block" />
        <section className="min-w-0 flex-1 overflow-y-auto px-[27px] py-5">
          <AnswerPanel item={item} payload={payload} readOnly={readOnly} onAnswer={onAnswer} />
        </section>
      </div>
    </Spotlight>
  );
}

const OPTION = `no-select flex cursor-pointer items-center gap-3.5 rounded-field border px-[18px] py-[17px] text-body text-fg
  transition-colors has-[:focus-visible]:outline has-[:focus-visible]:outline-2 has-[:focus-visible]:outline-accent
  has-[:disabled]:cursor-not-allowed`;

/** A round (radio) or square (checkbox) indicator drawn over the hidden native input. */
function Indicator({ selected, square }: { selected: boolean; square: boolean }) {
  return (
    <span aria-hidden className={`flex h-[22px] w-[22px] shrink-0 items-center justify-center border
      ${square ? 'rounded-[4px]' : 'rounded-full'} ${selected ? 'border-accent' : 'border-control'}`}>
      {selected ? <span className={`h-3 w-3 bg-accent ${square ? 'rounded-[2px]' : 'rounded-full'}`} /> : null}
    </span>
  );
}

function AnswerPanel({ item, payload, readOnly, onAnswer }: {
  item: Item;
  payload: AnswerPayload | undefined;
  readOnly: boolean;
  onAnswer: (payload: AnswerPayload) => void;
}) {
  const group = `q-${item.itemKey}`;
  const hint = item.type === 'MCQ_SINGLE' || item.type === 'TRUE_FALSE' ? 'Pick ONE option'
    : item.type === 'MCQ_MULTI' ? 'Pick ONE OR MORE options'
    : item.type === 'FILL_BLANK' ? `Fill in ${item.blankCount === 1 ? 'the blank' : `all ${item.blankCount} blanks`}` : '';
  const hasChoice = payload?.kind === 'CHOICE' && payload.optionIds.length > 0;
  const hasTf = payload?.kind === 'TRUE_FALSE' && payload.value !== null;
  const card = (selected: boolean) => `${OPTION} ${selected ? 'border-accent bg-accent-tint' : 'border-line-strong hover:border-control'}`;
  return (
    <fieldset disabled={readOnly}>
      <legend className="mb-[18px] text-section font-semibold text-fg">{hint}</legend>
      {readOnly ? <p className="mb-4 text-caption text-fg-subtle">This section is locked; answers can no longer change.</p> : null}
      {item.type === 'MCQ_SINGLE' || item.type === 'MCQ_MULTI' ? (
        <ul className="space-y-[18px]">
          {item.options.map((option) => {
            const selected = payload?.kind === 'CHOICE' && payload.optionIds.includes(option.id);
            const toggle = () => {
              const current = payload?.kind === 'CHOICE' ? payload.optionIds : [];
              const next = item.type === 'MCQ_SINGLE'
                ? [option.id]
                : selected ? current.filter((id) => id !== option.id) : [...current, option.id];
              onAnswer({ kind: 'CHOICE', optionIds: next });
            };
            return (
              <li key={option.id}>
                <label className={card(selected)}>
                  <input type={item.type === 'MCQ_SINGLE' ? 'radio' : 'checkbox'} name={group} checked={selected}
                    onChange={toggle} className="sr-only" />
                  <Indicator selected={selected} square={item.type === 'MCQ_MULTI'} />
                  <span className="whitespace-pre-wrap">{option.text}</span>
                </label>
              </li>
            );
          })}
        </ul>
      ) : null}
      {item.type === 'TRUE_FALSE' ? (
        <ul className="space-y-[18px]">
          {[true, false].map((value) => {
            const selected = payload?.kind === 'TRUE_FALSE' && payload.value === value;
            return (
              <li key={String(value)}>
                <label className={card(selected)}>
                  <input type="radio" name={group} checked={selected} className="sr-only"
                    onChange={() => onAnswer({ kind: 'TRUE_FALSE', value })} />
                  <Indicator selected={selected} square={false} />
                  {value ? 'True' : 'False'}
                </label>
              </li>
            );
          })}
        </ul>
      ) : null}
      {item.type === 'FILL_BLANK' ? (
        <div className="space-y-[18px]">
          {Array.from({ length: item.blankCount }, (_, i) => {
            const blanks = payload?.kind === 'FILL_BLANK' ? payload.blanks : Array<string>(item.blankCount).fill('');
            return (
              <label key={i} className="block">
                <span className="mb-2.5 block text-body text-fg-muted">Blank {i + 1}</span>
                <input
                  type="text"
                  maxLength={500}
                  autoComplete="off"
                  spellCheck={false}
                  value={blanks[i] ?? ''}
                  onChange={(e) => {
                    const next = Array.from({ length: item.blankCount }, (_, j) => (j === i ? e.target.value : blanks[j] ?? ''));
                    onAnswer({ kind: 'FILL_BLANK', blanks: next });
                  }}
                  className="block h-[54px] w-full rounded-field border border-line-strong bg-field px-[18px] text-body text-fg
                    focus:border-accent focus:outline-none disabled:cursor-not-allowed disabled:text-fg-subtle"
                />
              </label>
            );
          })}
        </div>
      ) : null}
      {item.type === 'CODE' ? <p className="text-body text-fg-muted">Coding questions arrive in a later release.</p> : null}
      {!readOnly && (hasChoice || hasTf) ? (
        <button type="button" className="mt-[22px] text-body text-link hover:underline"
          onClick={() => onAnswer(item.type === 'TRUE_FALSE' ? { kind: 'TRUE_FALSE', value: null } : { kind: 'CHOICE', optionIds: [] })}>
          Clear Selection
        </button>
      ) : null}
    </fieldset>
  );
}
