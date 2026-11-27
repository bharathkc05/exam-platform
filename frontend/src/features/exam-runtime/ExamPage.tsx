import { useCallback, useEffect, useState, type FormEvent, type ReactNode } from 'react';
import { useParams } from 'react-router';
import { Alert, Brand, Button, Card, LinkButton, Page, Spinner, Tag } from '@/components/ui';
import { formatRemaining, remainingMs } from '@/lib/time/serverClock';
import { BlockingOverlay } from './lockdown/BlockingOverlay';
import { useLockdown, type Lockdown } from './lockdown/useLockdown';
import { QuestionView } from './QuestionView';
import { isAnswered, useRuntime } from './runtimeStore';
import { useExamRuntime } from './useExamRuntime';
import { useLivePublisher } from './useLivePublisher';
import { useProctorMessages, type ProctorMessage } from './useProctorMessages';
import type { LiveStatus } from '@/lib/live/publisher';
import { Watermark } from './Watermark';

/** The candidate's test screen (PRD ATT-1..9, SAV-3, LCK-*, WMK-*, SPT-*, ACC-3). */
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
      {phase === 'running' || phase === 'paused' ? <TestScreen attemptId={attemptId} runtime={runtime} /> : null}
      {phase === 'ended' ? <EndedScreen /> : null}
      {phase === 'needs-check' ? (
        <StatusScreen title="System check needed" body={message ?? 'Run the system check before starting.'}
          action={<LinkButton to={`/attempts/${attemptId}/check`}>Open system check</LinkButton>} />
      ) : null}
      {phase === 'elsewhere' ? (
        <StatusScreen title="Test open on another device"
          body="Close it there, or wait about a minute after it stopped responding, then try again. A proctor can also release it."
          action={<Button onClick={() => void runtime.start()}>Try again</Button>} />
      ) : null}
      {phase === 'revoked' ? (
        <StatusScreen title="This test continued on another device"
          body="Your answers saved here are kept. Continue on the device where the test is open now." />
      ) : null}
      {phase === 'error' ? <StatusScreen title="Something went wrong" body={message ?? 'Reload the page to try again.'} /> : null}
    </div>
  );
}

function StatusScreen({ title, body, action }: { title: string; body: string; action?: ReactNode }) {
  return (
    <Page>
      <div className="mx-auto max-w-lg">
        <Card title={title}>
          <p className="mb-5 text-sm text-slate-700">{body}</p>
          <div className="flex gap-3">
            {action}
            <LinkButton to="/" variant="secondary">My tests</LinkButton>
          </div>
        </Card>
      </div>
    </Page>
  );
}

/** Test landing page: overview, rules, access code, Start. */
function StartScreen({ onStart, message }: { onStart: (code?: string) => Promise<void>; message: string | null }) {
  const attempt = useRuntime((s) => s.attempt);
  const [code, setCode] = useState('');
  const [agreed, setAgreed] = useState(false);
  const [busy, setBusy] = useState(false);
  const submit = async (event: FormEvent) => {
    event.preventDefault();
    setBusy(true);
    await onStart(code.trim() || undefined);
    setBusy(false);
  };
  const sections = attempt?.sections ?? [];
  const questions = sections.reduce((n, s) => n + s.itemCount, 0);
  return (
    <Page>
      <div className="grid gap-6 md:grid-cols-[1fr_18rem]">
        <Card title={attempt?.examTitle ?? 'Test'}>
          {attempt?.instructions ? <p className="mb-5 whitespace-pre-wrap text-sm text-slate-800">{attempt.instructions}</p> : null}
          <h3 className="mb-2 text-sm font-semibold text-slate-900">Before you begin</h3>
          <ul className="mb-6 list-disc space-y-1 pl-5 text-sm text-slate-700">
            <li>The timer starts when you click Start and keeps running if you disconnect.</li>
            <li>Answers save automatically, also while you are offline.</li>
            <li>Leaving a section locks it; you cannot return to change its answers.</li>
            {attempt?.capabilities.includes('LOCKDOWN') ? <li>The test runs in fullscreen. Leaving fullscreen or switching tabs is recorded.</li> : null}
          </ul>
          <form onSubmit={(e) => void submit(e)} className="space-y-4">
            <label className="block text-sm font-medium text-slate-800">
              Access code <span className="font-normal text-slate-500">(if your proctor gave you one)</span>
              <input value={code} onChange={(e) => setCode(e.target.value)} autoComplete="off"
                className="mt-1 block w-64 rounded border border-slate-300 px-3 py-2 focus:border-emerald-500 focus:outline-none focus:ring-2 focus:ring-emerald-200" />
            </label>
            <label className="flex items-start gap-2 text-sm text-slate-800">
              <input type="checkbox" checked={agreed} onChange={(e) => setAgreed(e.target.checked)} className="mt-0.5 h-4 w-4 accent-emerald-600" />
              I will take this test myself, without outside help, and follow its rules.
            </label>
            {message ? <Alert>{message}</Alert> : null}
            <Button type="submit" disabled={busy || !agreed}>{busy ? 'Starting…' : 'Start test'}</Button>
          </form>
        </Card>
        <Card title="Test overview">
          <dl className="space-y-3 text-sm">
            <div className="flex justify-between"><dt className="text-slate-600">Questions</dt><dd className="font-semibold">{questions}</dd></div>
            <div className="flex justify-between"><dt className="text-slate-600">Sections</dt><dd className="font-semibold">{sections.length}</dd></div>
          </dl>
          <ol className="mt-4 space-y-2 text-sm">
            {sections.map((s) => (
              <li key={s.ordinal} className="flex justify-between rounded bg-slate-50 px-3 py-2">
                <span>{s.ordinal}. {s.title}</span>
                <span className="text-slate-500">{s.durationSeconds ? `${Math.round(s.durationSeconds / 60)} min` : `${s.itemCount} q`}</span>
              </li>
            ))}
          </ol>
        </Card>
      </div>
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
    <div className={`flex items-center gap-2 rounded px-3 py-1.5 font-mono text-sm font-semibold
      ${low ? 'bg-red-600 text-white' : 'bg-white/10 text-white'}`} role="timer" aria-label={label}>
      <span aria-hidden>⏱</span>{formatRemaining(left)}
    </div>
  );
}

/** PRD SAV-3: All saved / Saving… / Offline — N answers pending. */
/** PRD LIV-1, PRV-1: candidates always see when they are streamed live to a proctor. */
function LiveIndicator({ status }: { status: LiveStatus }) {
  const [dot, text] = status === 'live' ? ['bg-red-500', 'Live proctored']
    : status === 'off' ? ['bg-slate-500', 'Live feed off'] : ['bg-amber-400 animate-pulse', 'Connecting live feed…'];
  return (
    <span className="flex items-center gap-2 text-xs font-medium text-slate-200" role="status" aria-live="polite">
      <span className={`h-2 w-2 rounded-full ${dot}`} aria-hidden />{text}
    </span>
  );
}

function SyncIndicator() {
  const sync = useRuntime((s) => s.sync);
  const text = sync.status === 'saved' ? 'All saved'
    : sync.status === 'saving' ? 'Saving…'
    : `Offline — ${sync.pending} answer${sync.pending === 1 ? '' : 's'} pending`;
  const dot = sync.status === 'offline' ? 'bg-amber-400' : sync.status === 'saving' ? 'bg-sky-400' : 'bg-emerald-400';
  return (
    <span className="flex items-center gap-2 text-xs font-medium text-slate-200" role="status" aria-live="polite">
      <span className={`h-2 w-2 rounded-full ${dot}`} aria-hidden />{text}
    </span>
  );
}

type RuntimeApi = ReturnType<typeof useExamRuntime>;

function TestScreen({ attemptId, runtime }: { attemptId: string; runtime: RuntimeApi }) {
  const { attempt, section, answers, marked, currentIndex, phase, offsetMs } = useRuntime();
  const set = useRuntime((s) => s.set);
  const visit = useRuntime((s) => s.visit);
  const toggleMark = useRuntime((s) => s.toggleMark);
  const [confirmLeave, setConfirmLeave] = useState(false);
  const [submitOpen, setSubmitOpen] = useState(false);
  const lockdown = useLockdown(attemptId, attempt?.capabilities ?? [], true);
  const liveExam = Boolean(attempt?.capabilities.includes('LIVE_PROCTORING'));
  const live = useLivePublisher(attemptId, liveExam && (phase === 'running' || phase === 'paused'));
  const proctor = useProctorMessages(attemptId, liveExam && (phase === 'running' || phase === 'paused'));
  const [handOpen, setHandOpen] = useState(false);
  const { record } = lockdown;
  const onTamper = useCallback(() => record('WATERMARK_TAMPERED'), [record]);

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
  const lastItem = section ? currentIndex >= section.items.length - 1 : true;
  const overlay = lockdown.overlays[0];

  return (
    <div className="flex h-screen flex-col bg-slate-100">
      <header className="flex h-14 shrink-0 items-center gap-6 bg-slate-900 px-4 text-white">
        <Brand />
        <span className="hidden truncate text-sm text-slate-300 md:block">{attempt.examTitle}</span>
        <nav className="flex flex-1 justify-center gap-1" aria-label="Sections">
          {attempt.sections.map((s) => (
            <span key={s.ordinal} aria-current={s.status === 'CURRENT' ? 'step' : undefined}
              className={`rounded px-3 py-1 text-xs font-semibold ${s.status === 'CURRENT' ? 'bg-emerald-600 text-white'
                : s.status === 'LOCKED' ? 'text-slate-500 line-through' : 'text-slate-400'}`}>
              {s.title}
            </span>
          ))}
        </nav>
        {attempt.capabilities.includes('LIVE_PROCTORING') ? <LiveIndicator status={live} /> : null}
        <SyncIndicator />
        {attempt.sectionDeadline && attempt.sectionDeadline !== attempt.deadline
          ? <Timer deadline={attempt.sectionDeadline} label="Section time left" /> : null}
        <Timer deadline={attempt.deadline} label="Test time left" />
        {liveExam ? (
          <Button variant="secondary" onClick={() => setHandOpen(true)} disabled={proctor.handRaised}>
            {proctor.handRaised ? 'Hand raised' : 'Raise hand'}
          </Button>
        ) : null}
        <Button onClick={() => setSubmitOpen(true)}>Submit test</Button>
      </header>

      <div className="flex min-h-0 flex-1">
        <QuestionRail />
        <main className="flex min-w-0 flex-1 flex-col">
          {phase === 'paused' ? (
            // PRD §7.1 / LCK-9: content is hidden (not blurred) while paused.
            <div className="flex flex-1 items-center justify-center p-6">
              <Alert tone="info">A proctor has paused your test. The timer is frozen. Please wait.</Alert>
            </div>
          ) : overlay ? (
            <BlockingOverlay overlay={overlay} lockdown={lockdown} />
          ) : section && item ? (
            <>
              <div className="min-h-0 flex-1 overflow-y-auto bg-white">
                {section.instructions && currentIndex === 0
                  ? <p className="border-b border-slate-200 bg-slate-50 px-6 py-3 text-sm text-slate-700">{section.instructions}</p> : null}
                <QuestionView item={item} number={currentIndex + 1} payload={answers[item.itemKey]} readOnly={section.readOnly}
                  onAnswer={(payload) => runtime.answer(item.itemKey, payload)}
                  spotlight={{ enabled: attempt.display.spotlight, radius: attempt.display.spotlightRadiusPx }} />
              </div>
              <footer className="flex h-14 shrink-0 items-center justify-between border-t border-slate-200 bg-white px-6">
                <label className="flex cursor-pointer items-center gap-2 text-sm font-medium text-slate-700">
                  <input type="checkbox" checked={Boolean(marked[item.itemKey])} onChange={() => toggleMark(item.itemKey)}
                    className="h-4 w-4 accent-purple-600" />
                  Mark for review
                </label>
                <div className="flex gap-2">
                  <Button variant="secondary" disabled={currentIndex === 0} onClick={() => set({ currentIndex: currentIndex - 1 })}>Previous</Button>
                  {!lastItem ? (
                    <Button onClick={() => set({ currentIndex: currentIndex + 1 })}>Next</Button>
                  ) : !lastSection ? (
                    <Button onClick={() => setConfirmLeave(true)}>Next section</Button>
                  ) : (
                    <Button onClick={() => setSubmitOpen(true)}>Finish test</Button>
                  )}
                </div>
              </footer>
            </>
          ) : (
            <div className="p-6"><Spinner label="Loading questions" /></div>
          )}
        </main>
      </div>

      <Watermark name={attempt.watermark.name} externalId={attempt.watermark.externalId} ip={attempt.watermark.ip}
        offsetMs={offsetMs} onTamper={onTamper} />

      {confirmLeave ? (
        <Dialog title="Move to the next section?" onClose={() => setConfirmLeave(false)}
          actions={<>
            <Button variant="secondary" onClick={() => setConfirmLeave(false)}>Stay here</Button>
            <Button onClick={() => { setConfirmLeave(false); void runtime.leaveSection(); }}>Lock section and continue</Button>
          </>}>
          <p className="text-sm text-slate-700">This section will be locked. You cannot come back to change its answers.</p>
        </Dialog>
      ) : null}
      {submitOpen ? (
        <SubmitDialog onClose={() => setSubmitOpen(false)} onSubmit={runtime.submit}
          total={attempt.sections.reduce((n, s) => n + s.itemCount, 0)}
          answered={Object.values(answers).filter(isAnswered).length}
          marked={Object.keys(marked).length} />
      ) : null}
      {handOpen ? <RaiseHandDialog onClose={() => setHandOpen(false)} onSend={proctor.raiseHand} /> : null}
      {proctor.current ? <ProctorMessageDialog message={proctor.current} onAcknowledge={proctor.acknowledge} /> : null}
      <LockdownToast lockdown={lockdown} />
    </div>
  );
}

/**
 * PRD LIV-3: a warning must be acknowledged (no close button, Escape does nothing); a message just needs "OK". The
 * timer keeps running underneath.
 */
function ProctorMessageDialog({ message, onAcknowledge }: { message: ProctorMessage; onAcknowledge: (id: string) => Promise<void> }) {
  const warning = message.kind === 'WARN';
  return (
    <div role="alertdialog" aria-modal="true" aria-labelledby="proctor-msg-title" aria-describedby="proctor-msg-body"
      className="fixed inset-0 z-50 flex items-center justify-center bg-slate-900/60 p-4">
      <div className={`w-full max-w-md rounded-md border-t-4 bg-white shadow-xl ${warning ? 'border-amber-500' : 'border-emerald-600'}`}>
        <h2 id="proctor-msg-title" className="px-6 pt-5 text-base font-semibold text-slate-900">
          {warning ? 'Warning from your proctor' : 'Message from your proctor'}
        </h2>
        <p id="proctor-msg-body" className="whitespace-pre-wrap px-6 py-4 text-sm text-slate-800">{message.body}</p>
        {warning ? <p className="px-6 pb-2 text-xs text-slate-500">This warning is recorded. Your timer keeps running.</p> : null}
        <div className="flex justify-end border-t border-slate-200 px-6 py-3">
          <Button autoFocus onClick={() => void onAcknowledge(message.id)}>{warning ? 'I understand' : 'OK'}</Button>
        </div>
      </div>
    </div>
  );
}

/** PRD LIV-5: a short message to the assigned proctors (at most 200 characters). */
function RaiseHandDialog({ onClose, onSend }: { onClose: () => void; onSend: (text: string) => Promise<string | null> }) {
  const [text, setText] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const send = async () => {
    setBusy(true);
    const problem = await onSend(text.trim());
    setBusy(false);
    if (problem) {
      setError(problem);
    } else {
      onClose();
    }
  };
  return (
    <Dialog title="Raise your hand" onClose={onClose}
      actions={<>
        <Button variant="secondary" onClick={onClose}>Cancel</Button>
        <Button disabled={busy || !text.trim()} onClick={() => void send()}>Send to proctor</Button>
      </>}>
      <label className="block text-sm font-medium text-slate-700" htmlFor="raise-hand-text">What do you need help with?</label>
      <textarea id="raise-hand-text" rows={3} maxLength={200} value={text} onChange={(e) => setText(e.target.value)}
        className="mt-1 block w-full rounded border border-slate-300 px-3 py-2 text-sm focus:border-emerald-600 focus:outline-none focus:ring-1 focus:ring-emerald-600" />
      <p className="mt-1 text-right text-xs text-slate-500">{text.length}/200</p>
      <p className="text-xs text-slate-500">Your timer keeps running while you wait for a reply.</p>
      {error ? <div className="mt-2"><Alert>{error}</Alert></div> : null}
    </Dialog>
  );
}

/** Lockdown messages that arrive while no overlay is shown (e.g. a re-share picked the wrong surface). */
function LockdownToast({ lockdown }: { lockdown: Lockdown }) {
  return lockdown.message && lockdown.overlays.length === 0 ? (
    <div className="fixed bottom-16 left-1/2 z-40 -translate-x-1/2"><Alert tone="warning">{lockdown.message}</Alert></div>
  ) : null;
}

/** PRD ATT-7: numbered navigator for the current section: not visited / visited / answered / marked. */
function QuestionRail() {
  const { section, answers, visited, marked, currentIndex, set } = useRuntime();
  if (!section) {
    return <aside className="w-20 shrink-0 border-r border-slate-200 bg-white" />;
  }
  return (
    <aside className="flex w-20 shrink-0 flex-col items-center gap-2 overflow-y-auto border-r border-slate-200 bg-white py-4" aria-label="Questions">
      <ol className="flex flex-col items-center gap-2">
        {section.items.map((item, i) => {
          const answered = isAnswered(answers[item.itemKey]);
          const state = marked[item.itemKey] ? 'marked for review' : answered ? 'answered' : visited[item.itemKey] ? 'visited' : 'not visited';
          const tone = marked[item.itemKey] ? 'bg-purple-600 text-white border-purple-600'
            : answered ? 'bg-emerald-600 text-white border-emerald-600'
            : visited[item.itemKey] ? 'bg-white text-slate-800 border-amber-400'
            : 'bg-white text-slate-500 border-slate-300';
          return (
            <li key={item.itemKey}>
              <button type="button" onClick={() => set({ currentIndex: i })}
                className={`h-10 w-10 rounded-full border-2 text-sm font-semibold ${tone}
                  ${i === currentIndex ? 'ring-2 ring-slate-900 ring-offset-2' : ''}
                  focus-visible:outline focus-visible:outline-2 focus-visible:outline-emerald-500`}
                aria-label={`Question ${i + 1}, ${state}`} aria-current={i === currentIndex ? 'true' : undefined}>
                {i + 1}
              </button>
            </li>
          );
        })}
      </ol>
      <div className="mt-auto space-y-1 px-2 text-[10px] leading-tight text-slate-500" aria-hidden>
        <p><span className="text-emerald-600">●</span> Answered</p>
        <p><span className="text-purple-600">●</span> Review</p>
        <p><span className="text-amber-500">○</span> Visited</p>
      </div>
    </aside>
  );
}

function Dialog({ title, children, actions, onClose }: { title: string; children: ReactNode; actions: ReactNode; onClose: () => void }) {
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => e.key === 'Escape' && onClose();
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [onClose]);
  return (
    <div role="dialog" aria-modal="true" aria-labelledby="dialog-title" className="fixed inset-0 z-40 flex items-center justify-center bg-slate-900/60 p-4">
      <div className="w-full max-w-md rounded-md bg-white shadow-xl">
        <h2 id="dialog-title" className="border-b border-slate-200 px-6 py-4 text-base font-semibold">{title}</h2>
        <div className="px-6 py-4">{children}</div>
        <div className="flex justify-end gap-2 border-t border-slate-200 px-6 py-3">{actions}</div>
      </div>
    </div>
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
    <Dialog title="Submit your test?" onClose={stage === 'flushing' ? () => undefined : onClose}
      actions={<>
        <Button variant="secondary" onClick={onClose} disabled={stage === 'flushing'}>Keep working</Button>
        {stage === 'stuck'
          ? <Button variant="danger" onClick={() => void go(true)}>Submit anyway</Button>
          : <Button onClick={() => void go(false)} disabled={stage === 'flushing'}>Submit test</Button>}
      </>}>
      <div className="mb-4 grid grid-cols-3 gap-2 text-center">
        <Stat label="Answered" value={`${answered}/${total}`} />
        <Stat label="For review" value={String(marked)} />
        <Stat label="Unsaved" value={String(pending)} />
      </div>
      {stage === 'flushing' ? <Spinner label="Saving your answers" /> : null}
      {stage === 'stuck' ? (
        <Alert>Some answers could not be saved yet. If you submit anyway, those {pending} unsaved answer(s) will be lost.</Alert>
      ) : null}
      {stage === 'failed' ? <Alert>Submitting failed. Check your connection and try again.</Alert> : null}
      {stage === 'confirm' ? <p className="text-sm text-slate-600">You cannot change your answers after submitting.</p> : null}
    </Dialog>
  );
}

function Stat({ label, value }: { label: string; value: string }) {
  return (
    <div className="rounded bg-slate-50 px-2 py-3">
      <div className="text-lg font-bold text-slate-900">{value}</div>
      <div className="text-xs text-slate-600">{label}</div>
    </div>
  );
}

/** PRD ATT-9: receipt ID and server timestamp; media and fullscreen were released. */
function EndedScreen() {
  const receipt = useRuntime((s) => s.receipt);
  const attempt = useRuntime((s) => s.attempt);
  const state = receipt?.state ?? attempt?.state;
  const title = state === 'AUTO_SUBMITTED' ? 'Time is up: your test was submitted'
    : state === 'TERMINATED' ? 'Your test was ended by a proctor' : 'Test submitted';
  return (
    <Page>
      <div className="mx-auto max-w-lg">
        <Card>
          <div className="text-center">
            <div className="mx-auto mb-4 flex h-14 w-14 items-center justify-center rounded-full bg-emerald-100 text-2xl text-emerald-700" aria-hidden>✓</div>
            <h1 className="mb-1 text-xl font-semibold">{title}</h1>
            <p className="mb-6 text-sm text-slate-600">Your saved answers were recorded. Results appear when they are released.</p>
          </div>
          {receipt?.receiptId ? (
            <dl className="mb-6 grid grid-cols-[auto_1fr] gap-x-4 gap-y-2 rounded bg-slate-50 p-4 text-sm">
              <dt className="text-slate-600">Receipt</dt>
              <dd className="font-mono font-semibold">{receipt.receiptId}</dd>
              <dt className="text-slate-600">Server time</dt>
              <dd>{receipt.submittedAt ? new Date(receipt.submittedAt).toLocaleString() : ''}</dd>
              <dt className="text-slate-600">Status</dt>
              <dd><Tag tone="green">{state?.replace('_', ' ').toLowerCase()}</Tag></dd>
            </dl>
          ) : null}
          <div className="text-center"><LinkButton to="/">Back to my tests</LinkButton></div>
        </Card>
      </div>
    </Page>
  );
}
