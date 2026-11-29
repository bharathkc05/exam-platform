import { useCallback, useEffect, useRef, useState, type FormEvent, type ReactNode } from 'react';
import { useLocation, useParams } from 'react-router';
import { Page } from '@/components/AppShell';
import { Alert, Button, Card, CheckboxPanel, Field, INPUT, LinkButton, Spinner, Tag } from '@/components/ui';
import { BlockingOverlay } from './lockdown/BlockingOverlay';
import { useLockdown, type Lockdown } from './lockdown/useLockdown';
import { QuestionView } from './QuestionView';
import { isAnswered, useRuntime } from './runtimeStore';
import { useExamRuntime } from './useExamRuntime';
import { useLivePublisher } from './useLivePublisher';
import { useProctorMessages, type ProctorMessage } from './useProctorMessages';
import { Watermark } from './Watermark';
import { HelpContent, QuestionRail, SectionOverview, TopBar } from './Workspace';

/** The candidate's test screen (PRD ATT-1..9, SAV-3, LCK-*, WMK-*, SPT-*, ACC-3). */
export function ExamPage() {
  const { attemptId = '' } = useParams();
  const location = useLocation();
  const runtime = useExamRuntime(attemptId);
  const phase = useRuntime((s) => s.phase);
  const message = useRuntime((s) => s.message);
  const accessibility = useRuntime((s) => s.attempt?.display.accessibilityMode ?? false);

  // The System Check's "Start Test" already was the candidate's click: start once without a second screen (ATT-1).
  const autoStart = Boolean((location.state as { autoStart?: boolean } | null)?.autoStart);
  const triedAutoStart = useRef(false);
  useEffect(() => {
    if (phase === 'start' && autoStart && !triedAutoStart.current) {
      triedAutoStart.current = true;
      void runtime.start();
    }
  }, [phase, autoStart, runtime]);

  return (
    <div className={accessibility ? 'accessibility-mode' : ''}>
      {phase === 'loading' || (phase === 'start' && autoStart && !message) ? <Page bare><Spinner /></Page> : null}
      {phase === 'start' && (!autoStart || message) ? <StartScreen onStart={runtime.start} message={message} /> : null}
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
          <p className="mb-5 text-note text-fg-muted">{body}</p>
          <div className="flex gap-3">
            {action}
            <LinkButton to="/" variant="secondary">My tests</LinkButton>
          </div>
        </Card>
      </div>
    </Page>
  );
}

/**
 * Shown for a READY attempt opened directly (the System Check's "Start Test" starts it without this step), or when the
 * exam needs an access code (ATT-1).
 */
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
    <div className="flex min-h-screen items-center justify-center bg-canvas p-6 text-fg">
      <form onSubmit={(e) => void submit(e)} className="w-full max-w-lg space-y-5 rounded-box border border-line bg-surface p-7">
        <div>
          <h1 className="text-title font-bold">{attempt?.examTitle ?? 'Test'}</h1>
          <p className="mt-1 text-note text-fg-muted">
            {sections.length} section{sections.length === 1 ? '' : 's'} · {questions} question{questions === 1 ? '' : 's'}.
            The timer starts when you click Start Test and keeps running if you disconnect.
          </p>
        </div>
        <Field label="Access code" hint="Only if your proctor gave you one.">
          <input value={code} onChange={(e) => setCode(e.target.value)} autoComplete="off" className={INPUT} />
        </Field>
        <CheckboxPanel checked={agreed} onChange={setAgreed}>
          I will take this test myself, without outside help, and follow its rules.
        </CheckboxPanel>
        {message ? <Alert>{message}</Alert> : null}
        <Button type="submit" size="md" disabled={busy || !agreed} className="w-full">{busy ? 'Starting…' : 'Start Test'}</Button>
      </form>
    </div>
  );
}

type RuntimeApi = ReturnType<typeof useExamRuntime>;

/** References 4 and 5: the question list and the question workspace under one top bar. */
function TestScreen({ attemptId, runtime }: { attemptId: string; runtime: RuntimeApi }) {
  const { attempt, section, answers, marked, currentIndex, phase, offsetMs, view } = useRuntime();
  const set = useRuntime((s) => s.set);
  const visit = useRuntime((s) => s.visit);
  const toggleMark = useRuntime((s) => s.toggleMark);
  const [confirmLeave, setConfirmLeave] = useState(false);
  const [submitOpen, setSubmitOpen] = useState(false);
  const [helpOpen, setHelpOpen] = useState(false);
  const lockdown = useLockdown(attemptId, attempt?.capabilities ?? [], true);
  const liveExam = Boolean(attempt?.capabilities.includes('LIVE_PROCTORING'));
  const live = useLivePublisher(attemptId, liveExam && (phase === 'running' || phase === 'paused'));
  const proctor = useProctorMessages(attemptId, liveExam && (phase === 'running' || phase === 'paused'));
  const [handOpen, setHandOpen] = useState(false);
  const { record } = lockdown;
  const onTamper = useCallback(() => record('WATERMARK_TAMPERED'), [record]);

  const item = view === 'question' ? section?.items[currentIndex] : undefined;
  useEffect(() => {
    if (item) {
      visit(item.itemKey);
    }
  }, [item, visit]);

  if (!attempt) {
    return null;
  }
  const lastItem = section ? currentIndex >= section.items.length - 1 : true;
  const overlay = lockdown.overlays[0];
  // Answers already save as they change (SAV-1); "Save & Proceed" moves on, and the last question returns to the list.
  const proceed = () => (lastItem ? set({ view: 'overview' }) : set({ currentIndex: currentIndex + 1 }));
  const action = item
    ? <Button variant="inverse" size="md" onClick={proceed}>Save &amp; Proceed</Button>
    : <Button variant="inverse" size="md" onClick={() => setSubmitOpen(true)}>Submit Test</Button>;

  // PRD §7.1 / LCK-9: while paused or blocked the content is hidden (not blurred); the timer keeps running.
  const blocked = phase === 'paused' ? (
    <div className="flex flex-1 items-center justify-center p-6">
      <div className="max-w-md rounded-box border border-line bg-surface p-8 text-center" role="status">
        <h2 className="mb-2 text-section font-semibold">Your test is paused</h2>
        <p className="text-note text-fg-muted">A proctor has paused your test. The timer is frozen. Please wait.</p>
      </div>
    </div>
  ) : overlay ? <BlockingOverlay overlay={overlay} lockdown={lockdown} /> : null;

  return (
    <div className="flex h-screen flex-col bg-canvas text-fg">
      <TopBar action={action} live={liveExam ? live : null} onHelp={() => setHelpOpen(true)}
        onRaiseHand={liveExam ? () => setHandOpen(true) : null} handRaised={proctor.handRaised} />

      {blocked ?? (section && item ? (
        <div className="flex min-h-0 flex-1">
          <QuestionRail onList={() => set({ view: 'overview' })} />
          <main className="min-w-0 flex-1 overflow-y-auto lg:overflow-hidden">
            <QuestionView item={item} number={currentIndex + 1} payload={answers[item.itemKey]} readOnly={section.readOnly}
              onAnswer={(payload) => runtime.answer(item.itemKey, payload)}
              marked={Boolean(marked[item.itemKey])} onToggleMark={() => toggleMark(item.itemKey)}
              spotlight={{ enabled: attempt.display.spotlight, radius: attempt.display.spotlightRadiusPx }} />
          </main>
        </div>
      ) : section ? (
        <main className="min-h-0 flex-1 overflow-y-auto">
          <SectionOverview onSolve={(i) => set({ currentIndex: i, view: 'question' })} onNextSection={() => setConfirmLeave(true)} />
        </main>
      ) : (
        <div className="p-6"><Spinner label="Loading questions" /></div>
      ))}

      <Watermark name={attempt.watermark.name} externalId={attempt.watermark.externalId} ip={attempt.watermark.ip}
        offsetMs={offsetMs} onTamper={onTamper} />

      {confirmLeave ? (
        <Dialog title="Move to the next section?" onClose={() => setConfirmLeave(false)}
          actions={<>
            <Button variant="secondary" onClick={() => setConfirmLeave(false)}>Stay here</Button>
            <Button onClick={() => { setConfirmLeave(false); void runtime.leaveSection(); }}>Lock section and continue</Button>
          </>}>
          <p className="text-note text-fg-muted">This section will be locked. You cannot come back to change its answers.</p>
        </Dialog>
      ) : null}
      {submitOpen ? (
        <SubmitDialog onClose={() => setSubmitOpen(false)} onSubmit={runtime.submit}
          total={attempt.sections.reduce((n, s) => n + s.itemCount, 0)}
          answered={Object.values(answers).filter(isAnswered).length}
          marked={Object.keys(marked).length} />
      ) : null}
      {helpOpen ? (
        <Dialog title="Help" onClose={() => setHelpOpen(false)} actions={<Button onClick={() => setHelpOpen(false)}>Got it</Button>}>
          <HelpContent live={liveExam} />
        </Dialog>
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
      className="fixed inset-0 z-50 flex items-center justify-center bg-black/60 p-4">
      <div className={`w-full max-w-md rounded-box border border-line border-t-4 bg-surface text-fg shadow-2xl
        ${warning ? 'border-t-warning' : 'border-t-accent'}`}>
        <h2 id="proctor-msg-title" className="px-6 pt-5 text-body font-semibold">
          {warning ? 'Warning from your proctor' : 'Message from your proctor'}
        </h2>
        <p id="proctor-msg-body" className="whitespace-pre-wrap px-6 py-4 text-note text-fg">{message.body}</p>
        {warning ? <p className="px-6 pb-2 text-caption text-fg-subtle">This warning is recorded. Your timer keeps running.</p> : null}
        <div className="flex justify-end border-t border-line px-6 py-3">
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
      <label className="block text-note text-fg-muted" htmlFor="raise-hand-text">What do you need help with?</label>
      <textarea id="raise-hand-text" rows={3} maxLength={200} value={text} onChange={(e) => setText(e.target.value)}
        className="mt-2 block w-full rounded-field border border-control bg-field px-3 py-2 text-body text-fg focus:border-fg focus:outline-none" />
      <p className="mt-1 text-right text-caption text-fg-subtle">{text.length}/200</p>
      <p className="text-caption text-fg-subtle">Your timer keeps running while you wait for a reply.</p>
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

function Dialog({ title, children, actions, onClose }: { title: string; children: ReactNode; actions: ReactNode; onClose: () => void }) {
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => e.key === 'Escape' && onClose();
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [onClose]);
  return (
    <div role="dialog" aria-modal="true" aria-labelledby="dialog-title" className="fixed inset-0 z-40 flex items-center justify-center bg-black/60 p-4">
      <div className="w-full max-w-md rounded-box border border-line bg-surface text-fg shadow-2xl">
        <h2 id="dialog-title" className="border-b border-line px-6 py-4 text-body font-semibold">{title}</h2>
        <div className="px-6 py-4">{children}</div>
        <div className="flex justify-end gap-2 border-t border-line px-6 py-3">{actions}</div>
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
          : <Button onClick={() => void go(false)} disabled={stage === 'flushing'}>Submit Test</Button>}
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
      {stage === 'confirm' ? <p className="text-note text-fg-muted">You cannot change your answers after submitting.</p> : null}
    </Dialog>
  );
}

function Stat({ label, value }: { label: string; value: string }) {
  return (
    <div className="rounded-panel bg-raised px-2 py-3">
      <div className="text-section font-bold text-fg">{value}</div>
      <div className="text-caption text-fg-muted">{label}</div>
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
            <div className="mx-auto mb-4 flex h-14 w-14 items-center justify-center rounded-full bg-accent-tint text-2xl text-accent-text" aria-hidden>✓</div>
            <h1 className="mb-1 text-section font-semibold">{title}</h1>
            <p className="mb-6 text-note text-fg-muted">Your saved answers were recorded. Results appear when they are released.</p>
          </div>
          {receipt?.receiptId ? (
            <dl className="mb-6 grid grid-cols-[auto_1fr] gap-x-4 gap-y-2 rounded-panel bg-raised p-4 text-note">
              <dt className="text-fg-muted">Receipt</dt>
              <dd className="font-mono font-semibold">{receipt.receiptId}</dd>
              <dt className="text-fg-muted">Server time</dt>
              <dd>{receipt.submittedAt ? new Date(receipt.submittedAt).toLocaleString() : ''}</dd>
              <dt className="text-fg-muted">Status</dt>
              <dd><Tag tone="green">{state?.replace('_', ' ').toLowerCase()}</Tag></dd>
            </dl>
          ) : null}
          <div className="text-center"><LinkButton to="/">Back to my tests</LinkButton></div>
        </Card>
      </div>
    </Page>
  );
}
