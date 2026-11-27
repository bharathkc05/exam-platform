import { useQuery } from '@tanstack/react-query';
import { useParams } from 'react-router';
import { Alert, Card, LinkButton, Page, Spinner, Tag } from '@/components/ui';
import { api, ApiError } from '@/lib/api/client';
import type { AnswerPayload } from '@/lib/api/types';

/** Wire type of `GET /api/me/results/{attemptId}` (PRD RES-2). It never carries correct answers. */
interface MyResult {
  attemptId: string;
  examTitle: string;
  status: 'RELEASED' | 'UNDER_REVIEW' | 'INVALIDATED';
  visibility: 'SCORE_ONLY' | 'SECTION_BREAKDOWN' | 'FULL_REVIEW';
  total: number | null;
  max: number | null;
  submittedAt: string | null;
  receiptId: string | null;
  sections: { ordinal: number; title: string; awarded: number; max: number }[];
  items: {
    section: number;
    itemKey: string;
    type: string;
    stem: string;
    options: { id: string; text: string }[];
    answer: AnswerPayload | null;
    /** RES-2: shown only in released results; option IDs are this attempt's opaque IDs. */
    correctAnswer: { optionIds: string[]; value: boolean | null; acceptedPerBlank: string[][] } | null;
    awarded: number | null;
    max: number;
    explanation: string | null;
  }[];
}

function answerText(item: MyResult['items'][number]): string {
  const a = item.answer;
  if (!a) {
    return 'Not answered';
  }
  switch (a.kind) {
    case 'CHOICE':
      return a.optionIds.length === 0 ? 'Not answered'
        : a.optionIds.map((id) => item.options.find((o) => o.id === id)?.text ?? '?').join(', ');
    case 'TRUE_FALSE':
      return a.value === null ? 'Not answered' : a.value ? 'True' : 'False';
    case 'FILL_BLANK':
      return a.blanks.map((b, i) => `${i + 1}: ${b || '—'}`).join('  ');
  }
}

function correctText(item: MyResult['items'][number]): string | null {
  const c = item.correctAnswer;
  if (!c) {
    return null;
  }
  if (c.optionIds.length > 0) {
    return c.optionIds.map((id) => item.options.find((o) => o.id === id)?.text ?? '?').join(', ');
  }
  if (c.value !== null) {
    return c.value ? 'True' : 'False';
  }
  if (c.acceptedPerBlank.length > 0) {
    return c.acceptedPerBlank.map((accepted, i) => `${i + 1}: ${accepted.join(' / ')}`).join('  ');
  }
  return null;
}

function pct(value: number, max: number): number {
  return max > 0 ? Math.round((value / max) * 100) : 0;
}

/** PRD RES-1/RES-2, GRD-5/GRD-7: the candidate's released result at the exam's visibility level. */
export function ResultPage() {
  const { attemptId = '' } = useParams();
  const result = useQuery({
    queryKey: ['me', 'results', attemptId],
    queryFn: () => api<MyResult>(`/api/me/results/${attemptId}`),
    retry: false,
  });

  if (result.isPending) {
    return <Page><Spinner /></Page>;
  }
  if (result.isError || !result.data) {
    const notReleased = result.error instanceof ApiError && result.error.code === 'RESULTS_NOT_RELEASED';
    return (
      <Page>
        <Alert tone={notReleased ? 'info' : 'error'}>
          {notReleased ? 'Results for this test have not been released yet.' : 'Could not load this result.'}
        </Alert>
        <div className="mt-4"><LinkButton to="/" variant="secondary">Back to my tests</LinkButton></div>
      </Page>
    );
  }
  const r = result.data;
  return (
    <Page>
      <h1 className="mb-1 text-2xl font-bold text-slate-900">{r.examTitle}</h1>
      <p className="mb-6 text-sm text-slate-600">
        {r.submittedAt ? `Submitted ${new Date(r.submittedAt).toLocaleString()}` : ''}
        {r.receiptId ? ` · Receipt ${r.receiptId}` : ''}
      </p>

      {r.status === 'UNDER_REVIEW' ? <Alert tone="warning">Your result is under review and will appear once the review is complete.</Alert> : null}
      {r.status === 'INVALIDATED' ? <Alert>This attempt was invalidated after review. Contact the exam owner for details.</Alert> : null}

      {r.status === 'RELEASED' && r.total !== null && r.max !== null ? (
        <div className="space-y-6">
          <Card>
            <div className="flex items-center gap-6">
              <div className="flex h-24 w-24 items-center justify-center rounded-full border-8 border-emerald-500 text-xl font-bold text-slate-900"
                aria-label={`Score ${pct(r.total, r.max)} percent`}>
                {pct(r.total, r.max)}%
              </div>
              <div>
                <p className="text-sm text-slate-600">Your score</p>
                <p className="text-3xl font-bold text-slate-900">{r.total} <span className="text-lg font-medium text-slate-500">/ {r.max}</span></p>
              </div>
            </div>
          </Card>

          {r.sections.length > 0 ? (
            <Card title="Sections">
              <ul className="space-y-3">
                {r.sections.map((s) => (
                  <li key={s.ordinal}>
                    <div className="mb-1 flex justify-between text-sm"><span>{s.title}</span><span className="font-semibold">{s.awarded} / {s.max}</span></div>
                    <div className="h-2 rounded bg-slate-100" aria-hidden>
                      <div className="h-2 rounded bg-emerald-500" style={{ width: `${Math.max(0, pct(s.awarded, s.max))}%` }} />
                    </div>
                  </li>
                ))}
              </ul>
            </Card>
          ) : null}

          {r.items.length > 0 ? (
            <Card title="Question review">
              <ol className="divide-y divide-slate-200">
                {r.items.map((item, i) => (
                  <li key={item.itemKey} className="py-4">
                    <div className="mb-1 flex items-start justify-between gap-4">
                      <p className="whitespace-pre-wrap text-sm text-slate-900"><span className="font-semibold">Q{i + 1}.</span> {item.stem}</p>
                      <Tag tone={item.awarded === null ? 'neutral' : item.awarded >= item.max ? 'green' : item.awarded > 0 ? 'amber' : 'red'}>
                        {item.awarded ?? 0} / {item.max}
                      </Tag>
                    </div>
                    <p className="text-sm text-slate-700"><span className="text-slate-500">Your answer:</span> {answerText(item)}</p>
                    {correctText(item) ? (
                      <p className="text-sm text-emerald-800"><span className="text-slate-500">Correct answer:</span> {correctText(item)}</p>
                    ) : null}
                    {item.explanation ? <p className="text-xs text-slate-500">{item.explanation}</p> : null}
                  </li>
                ))}
              </ol>
            </Card>
          ) : null}
        </div>
      ) : null}
      <div className="mt-6"><LinkButton to="/" variant="secondary">Back to my tests</LinkButton></div>
    </Page>
  );
}
