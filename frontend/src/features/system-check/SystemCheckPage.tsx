import { useQuery } from '@tanstack/react-query';
import { useEffect, useRef, useState } from 'react';
import { useNavigate, useParams } from 'react-router';
import { Alert, Button, Card, LinkButton, Page, Spinner } from '@/components/ui';
import { api, ApiError } from '@/lib/api/client';
import type { BaselineUpload, CheckStep, SystemCheckConfig, SystemCheckResult } from '@/lib/api/types';
import * as media from '@/lib/media/mediaStore';
import { estimateOffset } from '@/lib/time/serverClock';
import { probe } from '@/lib/ws/stomp';
import {
  captureFrame,
  detectBrowser,
  detectExtendedDisplay,
  measureDownlinkKbps,
  measureRtt,
  missingApis,
  uploadWithPolicy,
} from './checks';

type Status = 'idle' | 'running' | 'pass' | 'fail';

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

const TITLES: Record<CheckStep, string> = {
  BROWSER: 'Browser',
  NETWORK: 'Network',
  CLOCK: 'Clock',
  DISPLAYS: 'Displays',
  WEBCAM: 'Webcam',
  SCREEN_SHARE: 'Screen share',
  CONSENT: 'Privacy notice',
  BASELINE: 'Baseline photo',
  FULLSCREEN: 'Fullscreen',
};

const REMEDIATION: Partial<Record<CheckStep, string>> = {
  BROWSER: 'Install the latest Chrome or Edge on a laptop or desktop.',
  NETWORK: 'Switch to a faster or more stable network, or contact your proctor.',
  DISPLAYS: 'Disconnect external or extended displays, including HDMI dummy plugs, then re-check.',
  WEBCAM: 'Allow camera access in the browser and in your OS privacy settings (Windows: Settings › Privacy › Camera; macOS: System Settings › Privacy & Security › Camera).',
  SCREEN_SHARE: 'Choose "Entire screen". On macOS, grant Screen Recording permission in System Settings and restart the browser.',
  BASELINE: 'Face the camera in good light, alone in the frame.',
};

/** PRD §5.6, SYS-1/SYS-2, PRV-1: the mandatory pre-exam check. */
export function SystemCheckPage() {
  const { attemptId = '' } = useParams();
  const navigate = useNavigate();
  const timing = useRef<{ sentAt: number; receivedAt: number }>({ sentAt: 0, receivedAt: 0 });
  const config = useQuery({
    queryKey: ['system-check', attemptId],
    queryFn: async () => {
      const sentAt = Date.now();
      const result = await api<SystemCheckConfig>(`/api/attempts/${attemptId}/system-check/config`);
      timing.current = { sentAt, receivedAt: Date.now() };
      return result;
    },
  });
  const [steps, setSteps] = useState<Partial<Record<CheckStep, StepState>>>({});
  const [measured, setMeasured] = useState<Measured>({});
  const [consentDecision, setConsentDecision] = useState<string | null>(null);
  const [result, setResult] = useState<SystemCheckResult | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [photoUrl, setPhotoUrl] = useState<string | null>(null);
  const videoRef = useRef<HTMLVideoElement>(null);

  const cfg = config.data;
  useEffect(() => {
    const decision = cfg?.consent?.latestDecision;
    if (decision) {
      setConsentDecision(decision);
      setSteps((current) => ({ ...current, CONSENT: { status: decision === 'ACCEPTED' ? 'pass' : 'fail', detail: null } }));
    }
  }, [cfg]);
  useEffect(() => () => {
    if (photoUrl) {
      URL.revokeObjectURL(photoUrl);
    }
  }, [photoUrl]);

  if (config.isPending) {
    return (
      <Page>
        <Spinner />
      </Page>
    );
  }
  if (!cfg) {
    const code = config.error instanceof ApiError ? config.error.code : null;
    return (
      <Page>
        <Alert>{code === 'NOT_FOUND' ? 'This attempt does not exist.' : 'Could not load the system check.'}</Alert>
      </Page>
    );
  }

  const checked: SystemCheckConfig = cfg;

  function setStep(step: CheckStep, status: Status, detail: string | null) {
    setSteps((current) => ({ ...current, [step]: { status, detail } }));
  }

  const required = new Set(cfg.requiredSteps);
  const t = cfg.thresholds;

  async function runAutomatic() {
    setResult(null);
    const browser = detectBrowser(navigator.userAgent, t.minBrowserMajor);
    const missing = missingApis();
    setStep('BROWSER', browser.ok && missing.length === 0 ? 'pass' : 'fail',
      browser.reason ?? (missing.length ? `Missing: ${missing.join(', ')}` : `${browser.name} ${browser.major}`));

    const offset = estimateOffset(checked.serverTime, timing.current.sentAt, timing.current.receivedAt);
    setMeasured((m) => ({ ...m, clockOffsetMs: offset }));
    setStep('CLOCK', 'pass', `Your clock differs from the server by ${(offset / 1000).toFixed(1)} s (the server's time is used).`);

    setStep('NETWORK', 'running', null);
    try {
      const wsOk = await probe();
      const rttMs = await measureRtt();
      const bandwidthKbps = await measureDownlinkKbps();
      setMeasured((m) => ({ ...m, rttMs, bandwidthKbps }));
      const ok = wsOk && rttMs < t.maxRttMs && bandwidthKbps >= t.minDownlinkKbps;
      setStep('NETWORK', ok ? 'pass' : 'fail',
        `${rttMs} ms round trip, ${(bandwidthKbps / 1000).toFixed(1)} Mbps${wsOk ? '' : ', live connection failed'}`);
    } catch {
      setStep('NETWORK', 'fail', 'The network test failed.');
    }

    setStep('DISPLAYS', 'running', null);
    const extended = await detectExtendedDisplay();
    setMeasured((m) => ({ ...m, extendedDisplay: extended ?? undefined }));
    setStep('DISPLAYS', extended === false ? 'pass' : 'fail',
      extended === null ? 'This browser cannot report connected displays.' : extended ? 'An extended display is connected.' : 'One display.');
  }

  async function startCamera() {
    setStep('WEBCAM', 'running', null);
    try {
      const stream = await navigator.mediaDevices.getUserMedia({ video: { width: { ideal: 1280 }, height: { ideal: 720 } } });
      media.setCamera(stream);
      const settings = stream.getVideoTracks()[0]?.getSettings();
      const width = settings?.width ?? 0;
      const height = settings?.height ?? 0;
      setMeasured((m) => ({ ...m, videoWidth: width, videoHeight: height }));
      if (videoRef.current) {
        videoRef.current.srcObject = stream;
      }
      const ok = width >= t.minVideoWidth && height >= t.minVideoHeight;
      setStep('WEBCAM', ok ? 'pass' : 'fail', `${width}×${height}${ok ? '' : ' (needs at least 640×480)'}`);
    } catch {
      setStep('WEBCAM', 'fail', 'Camera access was denied or no camera was found.');
    }
  }

  async function startScreenShare() {
    setStep('SCREEN_SHARE', 'running', null);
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

  async function decideConsent(accepted: boolean) {
    setError(null);
    try {
      const recorded = await api<{ decision: string; examOwnerContact: string }>(`/api/attempts/${attemptId}/consent`, {
        method: 'POST',
        body: { version: checked.consent?.version, decision: accepted ? 'ACCEPTED' : 'DECLINED' },
      });
      setConsentDecision(recorded.decision);
      setStep('CONSENT', accepted ? 'pass' : 'fail',
        accepted ? null : `You declined, so you cannot take this proctored exam. Contact ${recorded.examOwnerContact}.`);
    } catch (e) {
      setError(e instanceof ApiError ? e.message : 'Could not record your decision.');
    }
  }

  async function takeBaseline() {
    const stream = media.camera();
    if (!stream) {
      setStep('BASELINE', 'fail', 'Turn on the camera first.');
      return;
    }
    setStep('BASELINE', 'running', null);
    try {
      const photo = await captureFrame(stream);
      const upload = await api<BaselineUpload>(`/api/attempts/${attemptId}/baseline/presign`, { method: 'POST' });
      await uploadWithPolicy(upload, photo);
      setMeasured((m) => ({ ...m, baselineKey: upload.key }));
      setPhotoUrl(URL.createObjectURL(photo));
      setStep('BASELINE', 'pass', 'Photo saved.');
    } catch (e) {
      setStep('BASELINE', 'fail', e instanceof ApiError ? e.message : 'The photo could not be saved; try again.');
    }
  }

  async function enterFullscreen() {
    try {
      await document.documentElement.requestFullscreen();
      setMeasured((m) => ({ ...m, fullscreen: true }));
      setStep('FULLSCREEN', 'pass', null);
    } catch {
      setStep('FULLSCREEN', 'fail', 'Fullscreen was blocked.');
    }
  }

  async function submit() {
    setSubmitting(true);
    setError(null);
    const clientSteps = Object.fromEntries(checked.requiredSteps.map((s) => [s, steps[s]?.status === 'pass']));
    try {
      const outcome = await api<SystemCheckResult>(`/api/attempts/${attemptId}/system-check`, {
        method: 'POST',
        body: { ...measured, fullscreen: measured.fullscreen ?? Boolean(document.fullscreenElement), clientSteps,
          os: navigator.platform },
      });
      setResult(outcome);
      for (const [step, s] of Object.entries(outcome.steps)) {
        if (s) {
          setStep(step as CheckStep, s.passed ? 'pass' : 'fail', s.reason ?? steps[step as CheckStep]?.detail ?? null);
        }
      }
    } catch (e) {
      setError(e instanceof ApiError
        ? e.code === 'CHECK_WINDOW_CLOSED' ? 'The system check is not open now.' : e.message
        : 'Could not submit the check. Check your connection.');
    } finally {
      setSubmitting(false);
    }
  }

  const allRun = cfg.requiredSteps.every((s) => steps[s]?.status === 'pass' || steps[s]?.status === 'fail');
  const entryOpensAt = Date.parse(cfg.checkOpensAt) + 60 * 60_000;

  return (
    <Page>
      <h1 className="mb-1 text-2xl font-bold text-slate-900">System check</h1>
      <p className="mb-6 text-sm text-slate-600">
        {cfg.examTitle}. You can run this as often as you like until {new Date(cfg.checkClosesAt).toLocaleTimeString()}.
      </p>
      <div className="grid gap-6 md:grid-cols-[14rem_1fr]">
      <aside className="h-fit rounded-md border border-slate-200 bg-white p-4" aria-label="Check progress">
        <ol className="space-y-3">
          {cfg.requiredSteps.map((step, i) => {
            const status = steps[step]?.status ?? 'idle';
            const icon = status === 'pass' ? '✓' : status === 'fail' ? '✗' : String(i + 1);
            const tone = status === 'pass' ? 'bg-emerald-600 text-white' : status === 'fail' ? 'bg-red-600 text-white'
              : status === 'running' ? 'bg-sky-100 text-sky-800' : 'bg-slate-100 text-slate-600';
            return (
              <li key={step} className="flex items-center gap-3 text-sm">
                <span className={`flex h-6 w-6 shrink-0 items-center justify-center rounded-full text-xs font-bold ${tone}`} aria-hidden>{icon}</span>
                <span className="text-slate-800">{TITLES[step]}</span>
                <span className="sr-only">{status}</span>
              </li>
            );
          })}
        </ol>
      </aside>
      <div className="space-y-4">
        <Card title="Automatic checks">
          <p className="mb-3 text-sm text-slate-700">Browser, network, clock and displays.</p>
          <Button onClick={() => void runAutomatic()}>Run checks</Button>
          <StepList steps={steps} only={['BROWSER', 'NETWORK', 'CLOCK', 'DISPLAYS']} />
        </Card>

        {required.has('WEBCAM') ? (
          <Card title={TITLES.WEBCAM}>
            <div className="flex flex-wrap items-start gap-4">
              <video ref={videoRef} autoPlay muted playsInline className="h-36 w-48 rounded bg-slate-900" aria-label="Camera preview" />
              <Button onClick={() => void startCamera()}>Turn on camera</Button>
            </div>
            <StepList steps={steps} only={['WEBCAM']} />
          </Card>
        ) : null}

        {required.has('SCREEN_SHARE') ? (
          <Card title={TITLES.SCREEN_SHARE}>
            <Button onClick={() => void startScreenShare()}>Share entire screen</Button>
            <StepList steps={steps} only={['SCREEN_SHARE']} />
          </Card>
        ) : null}

        {required.has('CONSENT') && cfg.consent ? (
          <Card title={TITLES.CONSENT}>
            <pre className="max-h-64 overflow-y-auto whitespace-pre-wrap rounded bg-slate-50 p-3 font-sans text-sm" tabIndex={0}>
              {cfg.consent.text}
            </pre>
            <div className="mt-3 flex gap-3">
              {/* PRD §5.6 step 7: no dark patterns, both choices carry equal weight. */}
              <Button variant="secondary" onClick={() => void decideConsent(true)}>I accept</Button>
              <Button variant="secondary" onClick={() => void decideConsent(false)}>I decline</Button>
            </div>
            {consentDecision ? <p className="mt-2 text-sm">Your decision: {consentDecision.toLowerCase()}</p> : null}
            <StepList steps={steps} only={['CONSENT']} />
          </Card>
        ) : null}

        {required.has('BASELINE') ? (
          <Card title={TITLES.BASELINE}>
            <p className="mb-3 text-sm text-slate-700">After accepting the notice, take a photo facing the camera.</p>
            <div className="flex items-center gap-4">
              <Button onClick={() => void takeBaseline()} disabled={consentDecision !== 'ACCEPTED'}>Take photo</Button>
              {photoUrl ? <img src={photoUrl} alt="Your baseline photo" className="h-24 rounded" /> : null}
            </div>
            <StepList steps={steps} only={['BASELINE']} />
          </Card>
        ) : null}

        {required.has('FULLSCREEN') ? (
          <Card title={TITLES.FULLSCREEN}>
            <Button onClick={() => void enterFullscreen()}>Enter fullscreen</Button>
            <StepList steps={steps} only={['FULLSCREEN']} />
          </Card>
        ) : null}

        {error ? <Alert>{error}</Alert> : null}
        {result?.passed ? (
          <Alert tone="success">
            All checks passed. You are ready until {result.checkValidUntil ? new Date(result.checkValidUntil).toLocaleTimeString() : ''}.
          </Alert>
        ) : result ? (
          <Alert>Some checks failed. Fix them and submit again.</Alert>
        ) : null}
        <div className="flex gap-3">
          <Button onClick={() => void submit()} disabled={!allRun || submitting}>
            {submitting ? 'Submitting…' : 'Submit check'}
          </Button>
          {result?.passed && Date.now() >= entryOpensAt ? (
            <Button variant="secondary" onClick={() => navigate(`/attempts/${attemptId}`)}>Go to exam</Button>
          ) : null}
          <LinkButton to="/" variant="secondary">Back to my tests</LinkButton>
        </div>
      </div>
      </div>
    </Page>
  );
}

function StepList({ steps, only }: { steps: Partial<Record<CheckStep, StepState>>; only: CheckStep[] }) {
  return (
    <ul className="mt-3 space-y-2" aria-live="polite">
      {only.map((step) => {
        const s = steps[step];
        if (!s) {
          return null;
        }
        const icon = s.status === 'pass' ? '✓' : s.status === 'fail' ? '✗' : '…';
        const tone = s.status === 'pass' ? 'text-emerald-800' : s.status === 'fail' ? 'text-red-800' : 'text-slate-600';
        return (
          <li key={step} className={`text-sm ${tone}`}>
            <span aria-hidden className="mr-1 font-bold">{icon}</span>
            <span className="font-medium">{TITLES[step]}:</span> {s.status === 'running' ? 'checking…' : s.status}
            {s.detail ? <span className="text-slate-700"> — {s.detail}</span> : null}
            {s.status === 'fail' && REMEDIATION[step] ? <p className="ml-5 text-slate-700">{REMEDIATION[step]}</p> : null}
          </li>
        );
      })}
    </ul>
  );
}
