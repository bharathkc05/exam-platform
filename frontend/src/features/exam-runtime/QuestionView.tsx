import type { AnswerPayload, Item } from '@/lib/api/types';
import { Spotlight } from './Spotlight';

/**
 * One item as a split view: statement on the left, answer on the right (PRD ATT-7). Option rows are fully clickable
 * (SPT-3) and every control is a native input, so the exam is keyboard-operable (ACC-3). Option IDs are the
 * per-attempt opaque ones; nothing here knows the key. The spotlight applies to MCQ and true/false only (SPT-1).
 */
export function QuestionView({
  item,
  number,
  payload,
  readOnly,
  onAnswer,
  spotlight = { enabled: false, radius: 120 },
}: {
  item: Item;
  number: number;
  payload: AnswerPayload | undefined;
  readOnly: boolean;
  onAnswer: (payload: AnswerPayload) => void;
  spotlight?: { enabled: boolean; radius: number };
}) {
  const spotlighted = spotlight.enabled && (item.type === 'MCQ_SINGLE' || item.type === 'MCQ_MULTI' || item.type === 'TRUE_FALSE');
  return (
    <Spotlight enabled={spotlighted} radius={spotlight.radius}>
      <div className="grid min-h-full grid-cols-1 lg:grid-cols-2">
        <section className="no-select border-b border-slate-200 p-6 lg:border-b-0 lg:border-r" aria-labelledby={`stem-${item.itemKey}`}>
          <div className="mb-3 flex items-center gap-2 text-xs font-semibold uppercase tracking-wide text-slate-500">
            <span>Question {number}</span>
            <span aria-hidden>·</span>
            <span>{item.marks} mark{item.marks === 1 ? '' : 's'}</span>
            {item.negativeMarks > 0 ? <span className="text-red-700">−{item.negativeMarks} if wrong</span> : null}
          </div>
          <p id={`stem-${item.itemKey}`} className="whitespace-pre-wrap text-[15px] leading-relaxed text-slate-900">{item.stem}</p>
        </section>
        <section className="p-6">
          <AnswerPanel item={item} payload={payload} readOnly={readOnly} onAnswer={onAnswer} />
        </section>
      </div>
    </Spotlight>
  );
}

function AnswerPanel({ item, payload, readOnly, onAnswer }: {
  item: Item;
  payload: AnswerPayload | undefined;
  readOnly: boolean;
  onAnswer: (payload: AnswerPayload) => void;
}) {
  const group = `q-${item.itemKey}`;
  const hint = item.type === 'MCQ_SINGLE' ? 'Pick one option'
    : item.type === 'MCQ_MULTI' ? 'Pick one or more options'
    : item.type === 'TRUE_FALSE' ? 'Pick one option'
    : item.type === 'FILL_BLANK' ? `Fill in ${item.blankCount} blank${item.blankCount === 1 ? '' : 's'}` : '';
  const hasChoice = payload?.kind === 'CHOICE' && payload.optionIds.length > 0;
  const hasTf = payload?.kind === 'TRUE_FALSE' && payload.value !== null;
  return (
    <fieldset disabled={readOnly} className="space-y-3">
      <legend className="mb-3 flex w-full items-center justify-between text-sm font-semibold text-slate-700">
        <span>{hint}</span>
      </legend>
      {item.type === 'MCQ_SINGLE' || item.type === 'MCQ_MULTI' ? (
        <ul className="space-y-2">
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
                <label className={`no-select flex cursor-pointer items-start gap-3 rounded border px-4 py-3 text-[15px] transition-colors
                  ${selected ? 'border-emerald-500 bg-emerald-50' : 'border-slate-300 bg-white hover:border-slate-400'}`}>
                  <input
                    type={item.type === 'MCQ_SINGLE' ? 'radio' : 'checkbox'}
                    name={group}
                    checked={selected}
                    onChange={toggle}
                    className="mt-1 h-4 w-4 accent-emerald-600"
                  />
                  <span className="whitespace-pre-wrap">{option.text}</span>
                </label>
              </li>
            );
          })}
        </ul>
      ) : null}
      {item.type === 'TRUE_FALSE' ? (
        <ul className="space-y-2">
          {[true, false].map((value) => {
            const selected = payload?.kind === 'TRUE_FALSE' && payload.value === value;
            return (
              <li key={String(value)}>
                <label className={`no-select flex cursor-pointer items-center gap-3 rounded border px-4 py-3
                  ${selected ? 'border-emerald-500 bg-emerald-50' : 'border-slate-300 bg-white hover:border-slate-400'}`}>
                  <input type="radio" name={group} checked={selected} className="h-4 w-4 accent-emerald-600"
                    onChange={() => onAnswer({ kind: 'TRUE_FALSE', value })} />
                  {value ? 'True' : 'False'}
                </label>
              </li>
            );
          })}
        </ul>
      ) : null}
      {item.type === 'FILL_BLANK' ? (
        <div className="space-y-3">
          {Array.from({ length: item.blankCount }, (_, i) => {
            const blanks = payload?.kind === 'FILL_BLANK' ? payload.blanks : Array<string>(item.blankCount).fill('');
            return (
              <label key={i} className="block text-sm font-medium text-slate-700">
                Blank {i + 1}
                <input
                  type="text"
                  maxLength={500}
                  value={blanks[i] ?? ''}
                  onChange={(e) => {
                    const next = Array.from({ length: item.blankCount }, (_, j) => (j === i ? e.target.value : blanks[j] ?? ''));
                    onAnswer({ kind: 'FILL_BLANK', blanks: next });
                  }}
                  className="mt-1 block w-full rounded border border-slate-300 px-3 py-2 font-normal focus:border-emerald-500 focus:outline-none focus:ring-2 focus:ring-emerald-200"
                />
              </label>
            );
          })}
        </div>
      ) : null}
      {item.type === 'CODE' ? <p className="text-sm text-slate-600">Coding questions arrive in a later release.</p> : null}
      {!readOnly && (hasChoice || hasTf) ? (
        <button type="button" className="text-sm font-medium text-emerald-700 hover:underline"
          onClick={() => onAnswer(item.type === 'TRUE_FALSE' ? { kind: 'TRUE_FALSE', value: null } : { kind: 'CHOICE', optionIds: [] })}>
          Clear selection
        </button>
      ) : null}
    </fieldset>
  );
}
