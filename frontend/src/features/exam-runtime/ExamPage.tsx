import { useEffect, useState, type FormEvent, type ReactNode } from 'react';
import { useParams } from 'react-router';
import { Alert, Button, Card, LinkButton, Page, Spinner } from '@/components/ui';
import { formatRemaining, remainingMs } from '@/lib/time/serverClock';
import { QuestionView } from './QuestionView';
import { isAnswered, useRuntime } from './runtimeStore';
import { useExamRuntime } from './useExamRuntime';

/** The candidate's exam screen (PRD ATT-1..9, SAV-3, ACC-3). Lockdown overlays and the watermark arrive in M6. */
export function ExamPage() {
  const { attemptId = '' } = useParams();
  const runtime = useExamRuntime(attemptId);
  const phase = useRuntime((s) => s.phase);
  const message = useRuntime((s) => s.message);
  const accessibility = useRuntime((s) => s.attempt?.display.accessibilityMode ?? false);

  return (
    <div className={accessibility ? 'accessibility-mode' : ''}>
      {phase === 'loading' ? <Page><Spinner /></Page> : null}
      {phase === 'start' ? <StartScreen onStart={runtime.start} message={message} /> : null}
      {phase === 'running' || phase === 'paused' ? <Runtime runtime={runtime} /> : null}
      {phase === 'ended' ? <EndedScreen /> : null}
      {phase === 'needs-check' ? (
        <StatusScreen title="System check needed" body={message ?? 'Run the system check before starting.'}
          action={<LinkButton to={`/attempts/${attemptId}/check`}>Open system check</LinkButton>} />
      ) : null}
      {phase === 'elsewhere' ? (
        <StatusScreen title="Exam open on another device"
          body="Close it there, or wait about a minute after it stopped responding, then try again. A proctor can also release it."
          action={<Button onClick={() => void runtime.start()}>Try again</Button>} />
      ) : null}
      {phase === 'revoked' ? (
        <StatusScreen title="This exam continued on another device"
          body="Your answers saved here are kept. Continue on the device where the exam is open now." />
      ) : null}
      {phase === 'error' ? <StatusScreen title="Something went wrong" body={message ?? 'Reload the page to try again.'} /> : null}
    </div>
  );
}

function StatusScreen({ title, body, action }: { title: string; body: string; action?: ReactNode }) {
  return (
    <Page>
      <Card title={title}>
        <p className="mb-4 text-slate-700">{body}</p>
        <div className="flex gap-3">
          {action}
          <LinkButton to="/" variant="secondary">My exams</LinkButton>
        </div>
      </Card>
    </Page>
  );
}

function StartScreen({ onStart, message }: { onStart: (code?: string) => Promise<void>; message: string | null }) {
  const attempt = useRuntime((s) => s.attempt);
  const [code, setCode] = useState('');
  const [busy, setBusy] = useState(false);
  const submit = async (event: FormEvent) => {
    event.preventDefault();
    setBusy(true);
    await onStart(code.trim() || undefined);
    setBusy(false);
  };
  return (
    <Page>
      <Card title={attempt?.examTitle ?? 'Exam'}>
        {attempt?.instructions ? <p className="mb-4 whitespace-pre-wrap text-slate-800">{attempt.instructions}</p> : null}
        <p className="mb-4 text-sm text-slate-700">
          The timer starts when you press Start and keeps running if you disconnect. Answers save automatically.
        </p>
        <form onSubmit={(e) => void submit(e)} className="space-y-4">
          <label className="block text-sm font-medium">
            Access code (if your proctor gave you one)
            <input value={code} onChange={(e) => setCode(e.target.value)} autoComplete="off"
              className="mt-1 block w-64 rounded-md px-3 py-2 ring-1 ring-slate-300 focus:ring-2 focus:ring-indigo-600" />
          </label>
          {message ? <Alert>{message}</Alert> : null}
          <Button type="submit" disabled={busy}>{busy ? 'Starting…' : 'Start exam'}</Button>
        </form>
      </Card>
    </Page>
  );
}

function useTick(ms = 250): number {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const id = setInterval(() => setNow(Date.now()), ms);
    return () => clearInterval(id);
  }, [ms]);
  return now;
}

/** PRD ATT-4: `deadline − (clientNow + offset)`; display only. */
function Timer({ deadline, label }: { deadline: string | null; label: string }) {
  const offset = useRuntime((s) => s.offsetMs);
  const now = useTick();
  const left = remainingMs(deadline, offset, now);
  const low = left < 5 * 60_000;
  return (
    <div className={`font-mono text-lg font-semibold ${low ? 'text-red-700' : 'text-slate-900'}`} role="timer" aria-label={label}>
      {formatRemaining(left)}
    </div>
  );
}

/** PRD SAV-3: All saved / Saving… / Offline — N answers pending. */
function SyncIndicator() {
  const sync = useRuntime((s) => s.sync);
  const text = sync.status === 'saved' ? 'All saved'
    : sync.status === 'saving' ? 'Saving…'
    : `Offline — ${sync.pending} answer${sync.pending === 1 ? '' : 's'} pending`;
  const tone = sync.status === 'offline' ? 'bg-amber-100 text-amber-900' : sync.status === 'saving' ? 'bg-sky-100 text-sky-900' : 'bg-emerald-100 text-emerald-900';
  return <span className={`rounded-full px-3 py-1 text-xs font-semibold ${tone}`} role="status" aria-live="polite">{text}</span>;
}

type RuntimeApi = ReturnType<typeof useExamRuntime>;

function Runtime({ runtime }: { runtime: RuntimeApi }) {
  const { attempt, section, answers, marked, currentIndex, phase } = useRuntime();
  const set = useRuntime((s) => s.set);
  const visit = useRuntime((s) => s.visit);
  const toggleMark = useRuntime((s) => s.toggleMark);
  const [confirmLeave, setConfirmLeave] = useState(false);
  const [submitOpen, setSubmitOpen] = useState(false);

  const item = section?.items[currentIndex];
  useEffect(() => {
    if (item) {
      visit(item.itemKey);
    }
  }, [item, visit]);

  if (!attempt) {
    return null;
  }
  const lastSection = attempt.currentSection >= attempt.sections.length;
  const summary = attempt.sections.find((s) => s.ordinal === attempt.currentSection);

  return (
    <div className="min-h-screen">
      <header className="sticky top-0 z-10 flex flex-wrap items-center justify-between gap-3 bg-white px-4 py-3 shadow-sm">
        <div>
          <h1 className="font-semibold">{attempt.examTitle}</h1>
          <p className="text-xs text-slate-600">
            Section {attempt.currentSection} of {attempt.sections.length}{summary ? `: ${summary.title}` : ''}
          </p>
        </div>
        <div className="flex items-center gap-4">
          <SyncIndicator />
          {attempt.sectionDeadline && attempt.sectionDeadline !== attempt.deadline ? (
            <div className="text-right text-xs text-slate-600">Section<Timer deadline={attempt.sectionDeadline} label="Section time left" /></div>
          ) : null}
          <div className="text-right text-xs text-slate-600">Time left<Timer deadline={attempt.deadline} label="Exam time left" /></div>
          <Button onClick={() => setSubmitOpen(true)}>Submit</Button>
        </div>
      </header>

      {phase === 'paused' ? (
        // PRD §7.1 / LCK-9: content is hidden (not blurred) while paused.
        <Page>
          <Alert tone="info">A proctor has paused your exam. The timer is frozen. Please wait.</Alert>
        </Page>
      ) : section && item ? (
        <div className="mx-auto grid max-w-6xl gap-6 px-4 py-6 md:grid-cols-[1fr_16rem]">
          <Card>
            {section.instructions && currentIndex === 0 ? <p className="mb-4 text-sm text-slate-700">{section.instructions}</p> : null}
            <QuestionView item={item} number={currentIndex + 1} payload={answers[item.itemKey]} readOnly={section.readOnly}
              onAnswer={(payload) => runtime.answer(item.itemKey, payload)} />
            <div className="mt-6 flex flex-wrap items-center justify-between gap-3">
              <div className="flex gap-2">
                <Button variant="secondary" disabled={currentIndex === 0} onClick={() => set({ currentIndex: currentIndex - 1 })}>Previous</Button>
                <Button variant="secondary" disabled={currentIndex >= section.items.length - 1} onClick={() => set({ currentIndex: currentIndex + 1 })}>Next</Button>
              </div>
              <label className="flex items-center gap-2 text-sm">
                <input type="checkbox" checked={Boolean(marked[item.itemKey])} onChange={() => toggleMark(item.itemKey)} />
                Mark for review
              </label>
            </div>
          </Card>
          <aside>
            <Card title="Questions">
              <Palette />
              {!lastSection ? (
                <div className="mt-4">
                  {confirmLeave ? (
                    <div className="space-y-2">
                      <p className="text-sm text-slate-800">Leave this section? It will be locked and you cannot come back to change answers.</p>
                      <div className="flex gap-2">
                        <Button variant="danger" onClick={() => { setConfirmLeave(false); void runtime.leaveSection(); }}>Leave section</Button>
                        <Button variant="secondary" onClick={() => setConfirmLeave(false)}>Stay</Button>
                      </div>
                    </div>
                  ) : (
                    <Button variant="secondary" className="w-full" onClick={() => setConfirmLeave(true)}>Next section</Button>
                  )}
                </div>
              ) : null}
            </Card>
          </aside>
        </div>
      ) : (
        <Page><Spinner label="Loading questions" /></Page>
      )}

      {submitOpen ? (
        <SubmitDialog onClose={() => setSubmitOpen(false)} onSubmit={runtime.submit}
          total={attempt.sections.reduce((n, s) => n + s.itemCount, 0)}
          answered={Object.values(answers).filter(isAnswered).length}
          marked={Object.keys(marked).length} />
      ) : null}
    </div>
  );
}

/** PRD ATT-7: not visited / visited / answered / marked for review, within the current section. */
function Palette() {
  const { section, answers, visited, marked, currentIndex, set } = useRuntime();
  if (!section) {
    return null;
  }
  return (
    <>
      <ol className="grid grid-cols-5 gap-2" aria-label="Question palette">
        {section.items.map((item, i) => {
          const answered = isAnswered(answers[item.itemKey]);
          const state = marked[item.itemKey] ? 'marked' : answered ? 'answered' : visited[item.itemKey] ? 'visited' : 'not visited';
          const tone = state === 'marked' ? 'bg-purple-200 text-purple-900' : state === 'answered' ? 'bg-emerald-200 text-emerald-900'
            : state === 'visited' ? 'bg-amber-100 text-amber-900' : 'bg-slate-100 text-slate-800';
          return (
            <li key={item.itemKey}>
              <button type="button" onClick={() => set({ currentIndex: i })}
                className={`h-9 w-full rounded text-sm font-semibold ${tone} ${i === currentIndex ? 'ring-2 ring-indigo-600' : ''}
                  focus-visible:outline focus-visible:outline-2 focus-visible:outline-indigo-600`}
                aria-label={`Question ${i + 1}, ${state}`} aria-current={i === currentIndex ? 'true' : undefined}>
                {i + 1}
              </button>
            </li>
          );
        })}
      </ol>
      <p className="mt-3 text-xs text-slate-600">Green: answered · Amber: visited · Purple: marked · Grey: not visited</p>
    </>
  );
}

/** PRD ATT-8: counts, then submit once the buffer flushed (or after 10 s, with a warning). */
function SubmitDialog({ onClose, onSubmit, total, answered, marked }: {
  onClose: () => void;
  onSubmit: (force: boolean) => Promise<'submitted' | 'pending' | 'failed'>;
  total: number;
  answered: number;
  marked: number;
}) {
  const pending = useRuntime((s) => s.sync.pending);
  const [stage, setStage] = useState<'confirm' | 'flushing' | 'stuck' | 'failed'>('confirm');
  const go = async (force: boolean) => {
    setStage('flushing');
    const outcome = await onSubmit(force);
    setStage(outcome === 'pending' ? 'stuck' : outcome === 'failed' ? 'failed' : 'confirm');
  };
  return (
    <div role="dialog" aria-modal="true" aria-labelledby="submit-title" className="fixed inset-0 z-20 flex items-center justify-center bg-slate-900/50 p-4">
      <div className="w-full max-w-md rounded-lg bg-white p-6 shadow-xl">
        <h2 id="submit-title" className="mb-3 text-lg font-semibold">Submit your exam?</h2>
        <ul className="mb-4 space-y-1 text-sm text-slate-800">
          <li>Unanswered: {Math.max(0, total - answered)} of {total}</li>
          <li>Marked for review: {marked}</li>
          <li>Answers not yet saved: {pending}</li>
        </ul>
        {stage === 'flushing' ? <Spinner label="Saving your answers" /> : null}
        {stage === 'stuck' ? (
          <Alert>Some answers could not be saved yet. If you submit anyway, those {pending} unsaved answer(s) will be lost.</Alert>
        ) : null}
        {stage === 'failed' ? <Alert>Submitting failed. Check your connection and try again.</Alert> : null}
        <div className="mt-4 flex justify-end gap-2">
          <Button variant="secondary" onClick={onClose} disabled={stage === 'flushing'}>Keep working</Button>
          {stage === 'stuck' ? (
            <Button variant="danger" onClick={() => void go(true)}>Submit anyway</Button>
          ) : (
            <Button onClick={() => void go(false)} disabled={stage === 'flushing'}>Submit</Button>
          )}
        </div>
      </div>
    </div>
  );
}

/** PRD ATT-9: receipt ID and server timestamp; media and fullscreen were released. */
function EndedScreen() {
  const receipt = useRuntime((s) => s.receipt);
  const attempt = useRuntime((s) => s.attempt);
  const state = receipt?.state ?? attempt?.state;
  const title = state === 'AUTO_SUBMITTED' ? 'Time is up: your exam was submitted'
    : state === 'TERMINATED' ? 'Your exam was ended by a proctor' : 'Your exam is submitted';
  return (
    <Page>
      <Card title={title}>
        {receipt?.receiptId ? (
          <dl className="mb-4 grid grid-cols-[auto_1fr] gap-x-4 gap-y-1 text-sm">
            <dt className="font-medium">Receipt</dt>
            <dd className="font-mono">{receipt.receiptId}</dd>
            <dt className="font-medium">Server time</dt>
            <dd>{receipt.submittedAt ? new Date(receipt.submittedAt).toLocaleString() : ''}</dd>
          </dl>
        ) : null}
        <p className="mb-4 text-sm text-slate-700">Your saved answers were recorded. Results appear here when they are released.</p>
        <LinkButton to="/">My exams</LinkButton>
      </Card>
    </Page>
  );
}
