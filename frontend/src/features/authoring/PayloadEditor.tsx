import { Button, Field, INPUT } from '@/components/ui';
import type { MatchMode, Payload } from './model';

type ErrorFor = (field: string) => string | null;

const MODES: Record<MatchMode, string> = {
  EXACT: 'Exact (case-sensitive)',
  CASE_INSENSITIVE: 'Ignore case',
  REGEX: 'Regular expression',
};

/** Type-specific answer editing (PRD QB-2): options with the correct one(s), true/false, or blanks. */
export function PayloadEditor({ payload, onChange, readOnly, errorFor }: {
  payload: Payload;
  onChange: (payload: Payload) => void;
  readOnly: boolean;
  errorFor: ErrorFor;
}) {
  switch (payload.kind) {
    case 'MCQ':
      return <McqEditor payload={payload} onChange={onChange} readOnly={readOnly} errorFor={errorFor} />;
    case 'TRUE_FALSE':
      return (
        <fieldset disabled={readOnly}>
          <legend className="mb-2 text-sm font-medium text-slate-800">Correct answer</legend>
          <div className="flex gap-3">
            {[true, false].map((value) => (
              <label key={String(value)} className={`flex cursor-pointer items-center gap-2 rounded border px-4 py-2 text-sm
                ${payload.correct === value ? 'border-emerald-500 bg-emerald-50' : 'border-slate-300'}`}>
                <input type="radio" name="tf-correct" checked={payload.correct === value} className="accent-emerald-600"
                  onChange={() => onChange({ kind: 'TRUE_FALSE', correct: value })} />
                {value ? 'True' : 'False'}
              </label>
            ))}
          </div>
        </fieldset>
      );
    case 'FILL_BLANK':
      return <BlanksEditor payload={payload} onChange={onChange} readOnly={readOnly} errorFor={errorFor} />;
  }
}

function McqEditor({ payload, onChange, readOnly, errorFor }: {
  payload: Extract<Payload, { kind: 'MCQ' }>;
  onChange: (payload: Payload) => void;
  readOnly: boolean;
  errorFor: ErrorFor;
}) {
  const single = payload.mode === 'SINGLE';
  const set = (options: typeof payload.options) => onChange({ ...payload, options });
  return (
    <fieldset disabled={readOnly} className="space-y-2">
      <legend className="mb-1 text-sm font-medium text-slate-800">
        Options <span className="font-normal text-slate-500">— {single ? 'select the one correct option' : 'tick every correct option'}</span>
      </legend>
      {payload.options.map((option, i) => (
        <div key={option.id ?? `new-${i}`} className="flex items-start gap-3">
          <input
            type={single ? 'radio' : 'checkbox'}
            name="mcq-correct"
            aria-label={`Option ${i + 1} is correct`}
            className="mt-3 h-4 w-4 accent-emerald-600"
            checked={option.correct}
            onChange={() => set(payload.options.map((o, j) => ({
              ...o,
              correct: single ? j === i : j === i ? !o.correct : o.correct,
            })))}
          />
          <div className="flex-1">
            <textarea className={INPUT} rows={2} value={option.text} aria-label={`Option ${i + 1}`}
              placeholder={`Option ${i + 1}`}
              onChange={(e) => set(payload.options.map((o, j) => (j === i ? { ...o, text: e.target.value } : o)))} />
            {errorFor(`payload.options[${i}].text`) ? <p role="alert" className="mt-1 text-xs text-red-700">{errorFor(`payload.options[${i}].text`)}</p> : null}
          </div>
          <button type="button" aria-label={`Remove option ${i + 1}`} disabled={payload.options.length <= 2}
            className="mt-2 rounded px-2 py-1 text-slate-500 hover:bg-slate-100 hover:text-red-700 disabled:opacity-30"
            onClick={() => set(payload.options.filter((_, j) => j !== i))}>✕</button>
        </div>
      ))}
      {errorFor('payload.options') ? <p role="alert" className="text-xs text-red-700">{errorFor('payload.options')}</p> : null}
      {payload.options.length < 10 ? (
        <Button variant="secondary" onClick={() => set([...payload.options, { id: null, text: '', correct: false }])}>Add option</Button>
      ) : null}
    </fieldset>
  );
}

function BlanksEditor({ payload, onChange, readOnly, errorFor }: {
  payload: Extract<Payload, { kind: 'FILL_BLANK' }>;
  onChange: (payload: Payload) => void;
  readOnly: boolean;
  errorFor: ErrorFor;
}) {
  const set = (blanks: typeof payload.blanks) => onChange({ kind: 'FILL_BLANK', blanks });
  return (
    <fieldset disabled={readOnly} className="space-y-3">
      <legend className="mb-1 text-sm font-medium text-slate-800">
        Blanks <span className="font-normal text-slate-500">— candidates see one input per blank, in order</span>
      </legend>
      {payload.blanks.map((blank, i) => (
        <div key={i} className="rounded border border-slate-200 p-3">
          <div className="mb-2 flex items-center justify-between">
            <span className="text-sm font-semibold text-slate-800">Blank {i + 1}</span>
            <button type="button" disabled={payload.blanks.length <= 1} aria-label={`Remove blank ${i + 1}`}
              className="text-sm text-slate-500 hover:text-red-700 disabled:opacity-30"
              onClick={() => set(payload.blanks.filter((_, j) => j !== i))}>Remove</button>
          </div>
          <div className="grid gap-3 md:grid-cols-[1fr_14rem]">
            <Field label="Accepted answers" hint="One per line" error={errorFor(`payload.blanks[${i}].accepted`)}>
              <textarea className={INPUT} rows={3} value={blank.accepted.join('\n')}
                onChange={(e) => set(payload.blanks.map((b, j) => (j === i ? { ...b, accepted: e.target.value.split('\n') } : b)))} />
            </Field>
            <div className="space-y-2">
              <Field label="Matching">
                <select className={INPUT} value={blank.mode}
                  onChange={(e) => set(payload.blanks.map((b, j) => (j === i ? { ...b, mode: e.target.value as MatchMode } : b)))}>
                  {(Object.keys(MODES) as MatchMode[]).map((m) => <option key={m} value={m}>{MODES[m]}</option>)}
                </select>
              </Field>
              <label className="flex items-center gap-2 text-sm">
                <input type="checkbox" className="h-4 w-4 accent-emerald-600" checked={blank.trimWhitespace}
                  onChange={(e) => set(payload.blanks.map((b, j) => (j === i ? { ...b, trimWhitespace: e.target.checked } : b)))} />
                Trim spaces
              </label>
              <label className="flex items-center gap-2 text-sm">
                <input type="checkbox" className="h-4 w-4 accent-emerald-600" checked={blank.collapseWhitespace}
                  onChange={(e) => set(payload.blanks.map((b, j) => (j === i ? { ...b, collapseWhitespace: e.target.checked } : b)))} />
                Collapse inner spaces
              </label>
            </div>
          </div>
          {blank.mode === 'REGEX' ? (
            <p className="mt-2 text-xs text-slate-500">Patterns must match the whole answer. Unsafe patterns (nested repeats, back-references) are rejected on save.</p>
          ) : null}
        </div>
      ))}
      {payload.blanks.length < 5 ? (
        <Button variant="secondary" onClick={() => set([...payload.blanks, { accepted: [], mode: 'CASE_INSENSITIVE', trimWhitespace: true, collapseWhitespace: true }])}>
          Add blank
        </Button>
      ) : null}
    </fieldset>
  );
}
