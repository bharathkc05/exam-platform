import { useEffect, useRef, useState, type ReactNode } from 'react';
import { Link, useNavigate, useParams } from 'react-router';
import { OnboardingLayout } from '@/components/onboarding/OnboardingLayout';
import { Alert, Button, Collapsible, Spinner } from '@/components/ui';
import {
  AlertCircleIcon,
  CheckCircleIcon,
  ClockIcon,
  ExpandIcon,
  GlobeIcon,
  MonitorIcon,
  ScreenShareIcon,
  ShieldIcon,
  VideoIcon,
  WifiIcon,
} from '@/components/ui/icons';
import { PreTestCentered } from '@/features/exams/pretest/PreTestCentered';
import { PRE_TEST_STEPS, usePreTest, type PreTest } from '@/features/exams/pretest/usePreTest';
import { api, ApiError } from '@/lib/api/client';
import type { BaselineUpload, CheckStep, SystemCheckConfig, SystemCheckResult } from '@/lib/api/types';
import * as media from '@/lib/media/mediaStore';
import { estimateOffset } from '@/lib/time/serverClock';
import { formatWindowTime } from '@/lib/time/format';
import { probe } from '@/lib/ws/stomp';
import {
  capturePhoto,
  detectBrowser,
  detectExtendedDisplay,
  measureDownlinkKbps,
  measureRtt,
  missingApis,
  uploadWithPolicy,
} from './checks';
import { buildRows, firstOpen, isUnlocked, rowStatus, type Row, type RowId, type Status } from './rows';

interface StepState {
  status: Status;
  detail: string | null;
}

interface Measured {
  bandwidthKbps?: number;
  rttMs?: number;
  clockOffsetMs?: number;
  extendedDisplay?: boolean;
  videoWidth?: number;
  videoHeight?: number;
  displaySurface?: string;
  fullscreen?: boolean;
  baselineKey?: string;
}

/** Row headings and copy (reference 3.i/3.ii wording where the reference has the row). */
const ROWS: Record<RowId, { title: string; icon: ReactNode; description: string; remedy?: string }> = {
  BROWSER: {
    title: 'Check Your Browser', icon: <GlobeIcon />,
    description: 'The test runs in the latest Chrome or Edge on a laptop or desktop computer.',
    remedy: 'Install the latest Chrome or Edge on a laptop or desktop, then open this page there.',
  },
  NETWORK: {
    title: 'Check Your Internet Connection', icon: <WifiIcon />,
    description: 'We measure the speed and stability of your connection so your answers are saved without delay.',
    remedy: 'Switch to a faster or more stable network, or move closer to your Wi-Fi router.',
  },
  CLOCK: {
    title: 'Sync Your Clock', icon: <ClockIcon />,
    description: 'The test always uses the server\'s time. We measure how far your computer\'s clock is off.',
  },
  DISPLAYS: {
    title: 'Check for Multiple Monitors', icon: <MonitorIcon />,
    description: 'Only one display may be connected during the test. The browser will ask to see your displays.',
    remedy: 'Disconnect external or extended displays (including HDMI dummy plugs), then check again.',
  },
  CONSENT: {
    title: 'Review the Privacy Notice', icon: <ShieldIcon />,
    description: 'Read what is collected during this test and why, then choose.',
  },
  WEBCAM: {
    title: 'Allow Webcam Access', icon: <VideoIcon />,
    description: 'Your webcam can be used to verify your identity and monitor the session to detect and prevent '
      + 'suspicious activity, including impersonation and other test integrity violations.',
    remedy: 'Allow camera access in the browser (the camera icon in the address bar) and in your OS privacy settings '
      + '(Windows: Settings › Privacy › Camera; macOS: System Settings › Privacy & Security › Camera).',
  },
  SCREEN_SHARE: {
    title: 'Share Your Entire Screen', icon: <ScreenShareIcon />,
    description: 'Choose "Entire screen" when the browser asks. A window or a tab is not accepted.',
    remedy: 'Choose "Entire screen". On macOS, allow Screen Recording in System Settings and restart the browser.',
  },
  FULLSCREEN: {
    title: 'Enter Fullscreen Mode', icon: <ExpandIcon />,
    description: 'This helps maintain focus on the test and prevents access to other applications or browser tabs.',
  },
};

/** Delay before a passed row closes and the next opens, so the candidate sees the green check. */
const ADVANCE_MS = 700;

/** Step 3 of the pre-test flow (reference 3.i/3.ii, PRD §5.6, SYS-1/SYS-2, PRV-1): the ordered permission checks. */
export function SystemCheckPage() {
  const { attemptId = '' } = useParams();
  const preTest = usePreTest(attemptId);
  if (preTest.status === 'loading') {
    return <PreTestCentered><Spinner /></PreTestCentered>;
  }
  if (preTest.status === 'error') {
    return <PreTestCentered><Alert>{preTest.message}</Alert></PreTestCentered>;
  }
  return <PermissionsFlow attemptId={attemptId} preTest={preTest} />;
}

function PermissionsFlow({ attemptId, preTest }: { attemptId: string; preTest: Extract<PreTest, { status: 'ready' }> }) {
  const navigate = useNavigate();
  const cfg: SystemCheckConfig = preTest.config;
  const t = cfg.thresholds;
  const [rows] = useState(() => buildRows(cfg.requiredSteps));
  const [steps, setSteps] = useState<Partial<Record<CheckStep, StepState>>>(() =>
    cfg.consent?.latestDecision
      ? { CONSENT: { status: cfg.consent.latestDecision === 'ACCEPTED' ? 'pass' : 'fail', detail: null } }
      : {});
  const [measured, setMeasured] = useState<Measured>({});
  const [open, setOpen] = useState<RowId | null>(() => firstOpen(rows, (s) =>
    s === 'CONSENT' && cfg.consent?.latestDecision === 'ACCEPTED' ? 'pass' : 'idle'));
  const [result, setResult] = useState<SystemCheckResult | null>(null);
  const [submitError, setSubmitError] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [cameraOn, setCameraOn] = useState(false);
  const [photoUrl, setPhotoUrl] = useState<string | null>(null);
  const videoRef = useRef<HTMLVideoElement>(null);
  const started = useRef<Set<RowId>>(new Set());
  const rowElements = useRef<Partial<Record<RowId, HTMLLIElement | null>>>({});

  const statusOf = (step: CheckStep): Status => steps[step]?.status ?? 'idle';
  const setStep = (step: CheckStep, status: Status, detail: string | null = null) =>
    setSteps((current) => ({ ...current, [step]: { status, detail } }));
  const openStatus = open ? rowStatus(rows.find((r) => r.id === open) as Row, statusOf) : null;
  const allPassed = rows.every((row) => rowStatus(row, statusOf) === 'pass');

  // ---- the checks ------------------------------------------------------------------------------------------

  async function checkBrowser() {
    const browser = detectBrowser(navigator.userAgent, t.minBrowserMajor);
    const missing = missingApis();
    setStep('BROWSER', browser.ok && missing.length === 0 ? 'pass' : 'fail',
      browser.reason ?? (missing.length ? `This browser is missing: ${missing.join(', ')}.` : `${browser.name} ${browser.major}`));
  }

  async function checkNetwork() {
    setStep('NETWORK', 'running');
    try {
      const wsOk = await probe();
      const rttMs = await measureRtt();
      const bandwidthKbps = await measureDownlinkKbps();
      setMeasured((m) => ({ ...m, rttMs, bandwidthKbps }));
      const ok = wsOk && rttMs < t.maxRttMs && bandwidthKbps >= t.minDownlinkKbps;
      setStep('NETWORK', ok ? 'pass' : 'fail',
        `${rttMs} ms round trip, ${(bandwidthKbps / 1000).toFixed(1)} Mbps${wsOk ? '' : ', live connection failed'}.`);
    } catch {
      setStep('NETWORK', 'fail', 'The network test could not reach the server.');
    }
  }

  async function checkClock() {
    setStep('CLOCK', 'running');
    try {
      // Timed on its own request: the cached config may be minutes old.
      const sentAt = Date.now();
      const fresh = await api<SystemCheckConfig>(`/api/attempts/${attemptId}/system-check/config`);
      const offset = estimateOffset(fresh.serverTime, sentAt, Date.now());
      setMeasured((m) => ({ ...m, clockOffsetMs: offset }));
      setStep('CLOCK', 'pass', `Your clock differs from the server by ${(Math.abs(offset) / 1000).toFixed(1)} s; the server's time is used.`);
    } catch {
      setStep('CLOCK', 'fail', 'Could not reach the server to compare clocks.');
    }
  }

  async function checkDisplays() {
    setStep('DISPLAYS', 'running');
    const extended = await detectExtendedDisplay();
    setMeasured((m) => ({ ...m, extendedDisplay: extended ?? undefined }));
    setStep('DISPLAYS', extended === false ? 'pass' : 'fail',
      extended === null ? 'This browser cannot report connected displays.'
        : extended ? 'An extended display is connected.' : 'One display connected.');
  }

  async function decideConsent(accepted: boolean) {
    setStep('CONSENT', 'running');
    try {
      const recorded = await api<{ decision: string; examOwnerContact: string }>(`/api/attempts/${attemptId}/consent`, {
        method: 'POST',
        body: { version: cfg.consent?.version, decision: accepted ? 'ACCEPTED' : 'DECLINED' },
      });
      setStep('CONSENT', accepted ? 'pass' : 'fail',
        accepted ? null : `You declined, so you cannot take this proctored test. Contact ${recorded.examOwnerContact}.`);
    } catch (e) {
      setStep('CONSENT', 'fail', e instanceof ApiError ? e.message : 'Could not record your decision.');
    }
  }

  async function startCamera() {
    setStep('WEBCAM', 'running');
    try {
      const stream = await navigator.mediaDevices.getUserMedia({ video: { width: { ideal: 1280 }, height: { ideal: 720 } } });
      media.setCamera(stream);
      const video = videoRef.current;
      if (video) {
        video.srcObject = stream;
        await video.play().catch(() => undefined);
      }
      setCameraOn(true);
      const settings = stream.getVideoTracks()[0]?.getSettings();
      const width = settings?.width ?? 0;
      const height = settings?.height ?? 0;
      setMeasured((m) => ({ ...m, videoWidth: width, videoHeight: height }));
      const ok = width >= t.minVideoWidth && height >= t.minVideoHeight;
      setStep('WEBCAM', ok ? 'pass' : 'fail',
        ok ? `${width}×${height}` : `${width}×${height}: the camera needs at least ${t.minVideoWidth}×${t.minVideoHeight}.`);
    } catch {
      setCameraOn(false);
      setStep('WEBCAM', 'fail', 'Camera access was denied or no camera was found.');
    }
  }

  async function takeBaseline() {
    const video = videoRef.current;
    if (!video || !media.camera()) {
      setCameraOn(false);
      setStep('WEBCAM', 'idle');
      setStep('BASELINE', 'fail', 'The camera is off. Grant access again.');
      return;
    }
    setStep('BASELINE', 'running');
    try {
      const photo = await capturePhoto(video);
      const upload = await api<BaselineUpload>(`/api/attempts/${attemptId}/baseline/presign`, { method: 'POST' });
      await uploadWithPolicy(upload, photo);
      setMeasured((m) => ({ ...m, baselineKey: upload.key }));
      setPhotoUrl((previous) => {
        if (previous) {
          URL.revokeObjectURL(previous);
        }
        return URL.createObjectURL(photo);
      });
      setStep('BASELINE', 'pass', 'Photo saved.');
    } catch (e) {
      setStep('BASELINE', 'fail', e instanceof Error ? e.message : 'The photo could not be saved. Try again.');
    }
  }

  async function shareScreen() {
    setStep('SCREEN_SHARE', 'running');
    try {
      const stream = await navigator.mediaDevices.getDisplayMedia({ video: { displaySurface: 'monitor' }, audio: false });
      const surface = stream.getVideoTracks()[0]?.getSettings().displaySurface ?? 'unknown';
      setMeasured((m) => ({ ...m, displaySurface: surface }));
      if (surface === 'monitor') {
        media.setScreen(stream);
        setStep('SCREEN_SHARE', 'pass', 'Entire screen shared.');
      } else {
        stream.getTracks().forEach((track) => track.stop());
        setStep('SCREEN_SHARE', 'fail', 'Choose "Entire screen", not a window or tab.');
      }
    } catch {
      setStep('SCREEN_SHARE', 'fail', 'Screen sharing was cancelled or is not permitted.');
    }
  }

  async function enterFullscreen() {
    try {
      await document.documentElement.requestFullscreen();
      setMeasured((m) => ({ ...m, fullscreen: true }));
      setStep('FULLSCREEN', 'pass');
    } catch {
      setStep('FULLSCREEN', 'fail', 'Fullscreen was blocked. Click the button again.');
    }
  }

  const automatic: Partial<Record<RowId, () => Promise<void>>> = {
    BROWSER: checkBrowser, NETWORK: checkNetwork, CLOCK: checkClock,
  };

  // ---- sequencing ------------------------------------------------------------------------------------------

  // An automatic row runs as soon as it opens (once; "Check again" re-runs it).
  useEffect(() => {
    if (open && automatic[open] && !started.current.has(open)) {
      started.current.add(open);
      void automatic[open]?.();
    }
  });

  // The row that opens is scrolled into view inside the card.
  useEffect(() => {
    const element = open ? rowElements.current[open] : null;
    element?.scrollIntoView?.({ block: 'nearest', behavior: 'smooth' });
  }, [open]);

  // A passed row closes after a moment and the next one opens (3.i → 3.ii).
  useEffect(() => {
    if (openStatus !== 'pass') {
      return undefined;
    }
    const timer = setTimeout(() => setOpen(firstOpen(rows, statusOf)), ADVANCE_MS);
    return () => clearTimeout(timer);
  });

  // When every row passed, the server re-validates the measurements (SYS-1) and the test can start.
  async function submit() {
    setSubmitting(true);
    const clientSteps = Object.fromEntries(cfg.requiredSteps.map((s) => [s, statusOf(s) === 'pass']));
    try {
      const outcome = await api<SystemCheckResult>(`/api/attempts/${attemptId}/system-check`, {
        method: 'POST',
        body: { ...measured, fullscreen: measured.fullscreen ?? Boolean(document.fullscreenElement), clientSteps,
          os: navigator.platform },
      });
      setResult(outcome);
      if (!outcome.passed) {
        const failed = Object.entries(outcome.steps).filter(([, s]) => s && !s.passed);
        failed.forEach(([step, s]) => setStep(step as CheckStep, 'fail', s?.reason ?? null));
        const firstFailed = rows.find((row) => row.steps.some((s) => failed.some(([f]) => f === s)));
        setOpen(firstFailed?.id ?? null);
      }
    } catch (e) {
      setSubmitError(e instanceof ApiError
        ? e.code === 'CHECK_WINDOW_CLOSED' ? 'The system check is not open right now.' : e.message
        : 'Could not save the check. Check your connection and try again.');
    } finally {
      setSubmitting(false);
    }
  }
  const submitLatest = useRef(submit);
  useEffect(() => {
    submitLatest.current = submit;
  });
  useEffect(() => {
    if (allPassed && !result && !submitting && !submitError) {
      void submitLatest.current();
    }
  }, [allPassed, result, submitting, submitError]);

  useEffect(() => () => {
    if (photoUrl) {
      URL.revokeObjectURL(photoUrl);
    }
  }, [photoUrl]);

  function retry(row: Row) {
    setResult(null);
    setSubmitError(null);
    row.steps.forEach((s) => setStep(s, 'idle'));
    if (automatic[row.id]) {
      started.current.delete(row.id);
    }
  }

  // ---- view ------------------------------------------------------------------------------------------------

  const entryOpensAt = Date.parse(preTest.exam.entryOpensAt);
  const canStart = Boolean(result?.passed) && Date.now() >= entryOpensAt;

  return (
    <OnboardingLayout
      examTitle={preTest.exam.title}
      timing={preTest.timing}
      step={PRE_TEST_STEPS.indexOf('check') + 1}
      totalSteps={PRE_TEST_STEPS.length}
      links={<Link to="/me/privacy" className="text-link underline">Privacy &amp; my data</Link>}
      actions={<>
        <Button variant="secondary" size="lg" onClick={() => navigate(`/attempts/${attemptId}/details`)}>Back</Button>
        <Button size="lg" disabled={!canStart} onClick={() => navigate(`/attempts/${attemptId}`, { state: { autoStart: true } })}>Start Test</Button>
      </>}>
      <h2 className="text-title font-bold">Integrity Guidelines</h2>
      <p className="mt-2 text-fg-muted">
        Please follow the test rules to avoid unintended violations. Suspicious activity may be flagged for the exam
        team; a person reviews every flag, and flags never change your marks on their own.
      </p>

      <h2 className="mt-[38px] text-title font-bold">Permissions</h2>
      <p className="mt-1 text-fg-muted">We need a few permissions and checks to monitor the test effectively.</p>

      <ol className="mt-[30px] space-y-[28px]" aria-label="Checks">
        {rows.map((row, index) => {
          const status = rowStatus(row, statusOf);
          const unlocked = isUnlocked(rows, index, statusOf);
          const copy = ROWS[row.id];
          return (
            <li key={row.id} ref={(element) => { rowElements.current[row.id] = element; }}>
              <Collapsible
                className="glass-panel rounded-panel"
                headerClassName={`px-[27px] py-[27px] text-section font-bold ${unlocked ? 'text-fg' : 'text-fg-subtle'}`}
                title={<><span className="shrink-0" aria-hidden>{copy.icon}</span><span>{copy.title}</span></>}
                after={status === 'pass'
                  ? <CheckCircleIcon className="shrink-0 text-accent-text" aria-label="Done" role="img" aria-hidden={false} />
                  : status === 'fail' ? <AlertCircleIcon className="shrink-0 text-danger" aria-label="Failed" role="img" aria-hidden={false} /> : null}
                open={open === row.id}
                disabled={!unlocked}
                onToggle={() => setOpen((current) => (current === row.id ? null : row.id))}>
                <div className="-mt-1.5 px-[27px] pb-[27px]">
                  <p className="text-fg-muted">{copy.description}</p>
                  <RowBody row={row} statusOf={statusOf} steps={steps} cfg={cfg} cameraOn={cameraOn} photoUrl={photoUrl}
                    videoRef={videoRef} actions={{ checkDisplays, decideConsent, startCamera, takeBaseline, shareScreen,
                      enterFullscreen }} />
                  {status === 'fail' ? (
                    <div className="mt-4 space-y-3">
                      {/* The row's advice is about its own check (e.g. camera permissions); a failed baseline
                          photo explains itself in its message, so the camera advice is not shown under it. */}
                      {copy.remedy && statusOf(row.steps[0] as CheckStep) === 'fail'
                        ? <p className="text-note text-fg-muted">{copy.remedy}</p> : null}
                      {automatic[row.id] ? <Button onClick={() => retry(row)}>Check again</Button> : null}
                    </div>
                  ) : null}
                </div>
              </Collapsible>
            </li>
          );
        })}
      </ol>

      <div className="mt-6 space-y-3" aria-live="polite">
        {submitting ? <Spinner label="Saving your check" /> : null}
        {submitError ? (
          <Alert>
            {submitError}{' '}
            <button type="button" className="font-semibold underline" onClick={() => setSubmitError(null)}>Try again</button>
          </Alert>
        ) : null}
        {result?.passed ? (
          <Alert tone="success">
            {canStart
              ? 'All checks passed. You can start the test.'
              : `All checks passed. The test opens at ${formatWindowTime(preTest.exam.entryOpensAt)}; Start Test unlocks then.`}
          </Alert>
        ) : null}
      </div>
    </OnboardingLayout>
  );
}

interface RowActions {
  checkDisplays: () => Promise<void>;
  decideConsent: (accepted: boolean) => Promise<void>;
  startCamera: () => Promise<void>;
  takeBaseline: () => Promise<void>;
  shareScreen: () => Promise<void>;
  enterFullscreen: () => Promise<void>;
}

/** The action area of one row: its button(s), the result line and, for the webcam, the preview and photo. */
function RowBody({ row, statusOf, steps, cfg, cameraOn, photoUrl, videoRef, actions }: {
  row: Row;
  statusOf: (step: CheckStep) => Status;
  steps: Partial<Record<CheckStep, StepState>>;
  cfg: SystemCheckConfig;
  cameraOn: boolean;
  photoUrl: string | null;
  videoRef: React.RefObject<HTMLVideoElement | null>;
  actions: RowActions;
}) {
  const detail = (step: CheckStep) => steps[step]?.detail;
  const running = (step: CheckStep) => statusOf(step) === 'running';
  const line = (step: CheckStep) => {
    const status = statusOf(step);
    const text = detail(step);
    if (status === 'running') {
      return <div className="mt-3"><Spinner label="Checking" /></div>;
    }
    return text ? <p className={`mt-3 text-note ${status === 'fail' ? 'text-danger' : 'text-fg-muted'}`}>{text}</p> : null;
  };

  switch (row.id) {
    case 'BROWSER':
    case 'NETWORK':
    case 'CLOCK':
      return line(row.id);
    case 'DISPLAYS':
      return (
        <>
          {statusOf('DISPLAYS') === 'pass' ? null : (
            <Button size="md" className="mt-5" disabled={running('DISPLAYS')} onClick={() => void actions.checkDisplays()}>
              {statusOf('DISPLAYS') === 'fail' ? 'Check Again' : 'Check Monitors'}
            </Button>
          )}
          {line('DISPLAYS')}
        </>
      );
    case 'CONSENT':
      return (
        <>
          <pre tabIndex={0} aria-label="Privacy notice"
            className="mt-4 max-h-56 overflow-y-auto whitespace-pre-wrap rounded-field border border-line bg-field p-4 font-sans text-note text-fg-muted">
            {cfg.consent?.text}
          </pre>
          {statusOf('CONSENT') === 'pass' ? null : (
            <div className="mt-5 flex gap-3">
              {/* PRD §5.6 step 7: no dark patterns, both choices carry equal weight. */}
              <Button variant="secondary" size="md" disabled={running('CONSENT')} onClick={() => void actions.decideConsent(true)}>I Accept</Button>
              <Button variant="secondary" size="md" disabled={running('CONSENT')} onClick={() => void actions.decideConsent(false)}>I Decline</Button>
            </div>
          )}
          {line('CONSENT')}
        </>
      );
    case 'WEBCAM': {
      const needsPhoto = row.steps.includes('BASELINE');
      return (
        <>
          <div className={`mt-5 flex flex-wrap items-start gap-5 ${cameraOn ? '' : 'hidden'}`}>
            <video ref={videoRef} autoPlay muted playsInline aria-label="Camera preview"
              className="aspect-video w-[320px] rounded-panel bg-black object-cover" />
            {photoUrl ? (
              <figure>
                <img src={photoUrl} alt="Your baseline photo" className="aspect-video w-[180px] rounded-panel object-cover" />
                <figcaption className="mt-1.5 text-caption text-fg-subtle">Baseline photo</figcaption>
              </figure>
            ) : null}
          </div>
          <div className="mt-5 flex flex-wrap gap-3">
            {statusOf('WEBCAM') !== 'pass' ? (
              <Button size="md" disabled={running('WEBCAM')} onClick={() => void actions.startCamera()}>
                {statusOf('WEBCAM') === 'fail' ? 'Try Again' : 'Grant Access'}
              </Button>
            ) : null}
            {needsPhoto && statusOf('WEBCAM') === 'pass' && statusOf('BASELINE') !== 'pass' ? (
              <Button size="md" disabled={running('BASELINE')} onClick={() => void actions.takeBaseline()}>
                {running('BASELINE') ? 'Taking Photo…' : statusOf('BASELINE') === 'fail' ? 'Retake Photo' : 'Take Photo'}
              </Button>
            ) : null}
          </div>
          {needsPhoto && statusOf('WEBCAM') === 'pass' && statusOf('BASELINE') === 'idle' ? (
            <p className="mt-3 text-note text-fg-muted">
              Now take a baseline photo: face the camera in good light, alone in the frame.
            </p>
          ) : null}
          {line('WEBCAM')}
          {needsPhoto ? line('BASELINE') : null}
        </>
      );
    }
    case 'SCREEN_SHARE':
      return (
        <>
          {statusOf('SCREEN_SHARE') === 'pass' ? null : (
            <Button size="md" className="mt-5" disabled={running('SCREEN_SHARE')} onClick={() => void actions.shareScreen()}>
              Share Screen
            </Button>
          )}
          {line('SCREEN_SHARE')}
        </>
      );
    case 'FULLSCREEN':
      return (
        <>
          {statusOf('FULLSCREEN') === 'pass' ? null : (
            <Button size="md" className="mt-5" onClick={() => void actions.enterFullscreen()}>Enter Fullscreen</Button>
          )}
          {line('FULLSCREEN')}
        </>
      );
  }
}
