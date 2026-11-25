import type { AnswerPayload, Item } from '@/lib/api/types';

/**
 * One item (PRD ATT-7). Option rows are fully clickable (SPT-3) and every control is a native input, so the whole
 * exam is keyboard-operable (ACC-3). Option IDs are the per-attempt opaque ones; nothing here knows the key.
 */
export function QuestionView({
  item,
  number,
  payload,
  readOnly,
  onAnswer,
}: {
  item: Item;
  number: number;
  payload: AnswerPayload | undefined;
  readOnly: boolean;
  onAnswer: (payload: AnswerPayload) => void;
}) {
  const group = `q-${item.itemKey}`;
  return (
    <fieldset className="space-y-4" disabled={readOnly}>
      <legend className="mb-2 select-none text-base font-medium text-slate-900">
        <span className="mr-2 text-slate-500">Q{number}.</span>
        <span className="whitespace-pre-wrap">{item.stem}</span>
      </legend>
      <p className="text-xs text-slate-500">
        {item.marks} mark{item.marks === 1 ? '' : 's'}
        {item.negativeMarks > 0 ? ` · −${item.negativeMarks} if wrong` : ''}
        {item.type === 'MCQ_MULTI' ? ' · select all that apply' : ''}
      </p>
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
                <label
                  className={`flex cursor-pointer select-none items-start gap-3 rounded-md p-3 ring-1
                    ${selected ? 'bg-indigo-50 ring-indigo-400' : 'bg-white ring-slate-200 hover:bg-slate-50'}`}
                >
                  <input
                    type={item.type === 'MCQ_SINGLE' ? 'radio' : 'checkbox'}
                    name={group}
                    checked={selected}
                    onChange={toggle}
                    className="mt-1 h-4 w-4"
                  />
                  <span className="whitespace-pre-wrap">{option.text}</span>
                </label>
              </li>
            );
          })}
          {item.type === 'MCQ_SINGLE' && payload?.kind === 'CHOICE' && payload.optionIds.length > 0 && !readOnly ? (
            <li>
              <button type="button" className="text-sm text-indigo-700 underline" onClick={() => onAnswer({ kind: 'CHOICE', optionIds: [] })}>
                Clear answer
              </button>
            </li>
          ) : null}
        </ul>
      ) : null}
      {item.type === 'TRUE_FALSE' ? (
        <div className="flex gap-3">
          {[true, false].map((value) => {
            const selected = payload?.kind === 'TRUE_FALSE' && payload.value === value;
            return (
              <label
                key={String(value)}
                className={`flex cursor-pointer select-none items-center gap-2 rounded-md px-4 py-3 ring-1
                  ${selected ? 'bg-indigo-50 ring-indigo-400' : 'bg-white ring-slate-200'}`}
              >
                <input type="radio" name={group} checked={selected} onChange={() => onAnswer({ kind: 'TRUE_FALSE', value })} />
                {value ? 'True' : 'False'}
              </label>
            );
          })}
        </div>
      ) : null}
      {item.type === 'FILL_BLANK' ? (
        <div className="space-y-2">
          {Array.from({ length: item.blankCount }, (_, i) => {
            const blanks = payload?.kind === 'FILL_BLANK' ? payload.blanks : Array<string>(item.blankCount).fill('');
            return (
              <label key={i} className="block text-sm">
                Blank {i + 1}
                <input
                  type="text"
                  maxLength={500}
                  value={blanks[i] ?? ''}
                  onChange={(e) => {
                    const next = Array.from({ length: item.blankCount }, (_, j) => (j === i ? e.target.value : blanks[j] ?? ''));
                    onAnswer({ kind: 'FILL_BLANK', blanks: next });
                  }}
                  className="mt-1 block w-full rounded-md px-3 py-2 ring-1 ring-slate-300 focus:ring-2 focus:ring-indigo-600"
                />
              </label>
            );
          })}
        </div>
      ) : null}
      {item.type === 'CODE' ? <p className="text-sm text-slate-600">Coding questions arrive in a later release.</p> : null}
    </fieldset>
  );
}
