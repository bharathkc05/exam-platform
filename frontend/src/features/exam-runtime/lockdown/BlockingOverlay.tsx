import { Button } from '@/components/ui';
import type { Lockdown, Overlay } from './useLockdown';

const COPY: Record<Overlay, { title: string; body: string; action?: string }> = {
  FULLSCREEN: {
    title: 'Return to fullscreen',
    body: 'This test runs in fullscreen only. Leaving fullscreen was recorded. Your timer is still running.',
    action: 'Return to fullscreen',
  },
  EXTENDED_DISPLAY: {
    title: 'Disconnect the extra display',
    body: 'An extended display was detected and recorded. Disconnect it (including HDMI dummy plugs) to continue. Your timer is still running.',
  },
  SCREEN_SHARE: {
    title: 'Share your entire screen',
    body: 'Screen sharing stopped. Share your entire screen again to continue. Your timer is still running.',
    action: 'Share entire screen',
  },
  CAMERA: {
    title: 'Turn your camera back on',
    body: 'Your camera stopped. Turn it on again to continue. Your timer is still running.',
    action: 'Turn on camera',
  },
};

/** PRD LCK-1/5/6/7/9: replaces the question area entirely (not blurred) until resolved; the timer keeps running. */
export function BlockingOverlay({ overlay, lockdown }: { overlay: Overlay; lockdown: Lockdown }) {
  const copy = COPY[overlay];
  const act = overlay === 'FULLSCREEN' ? lockdown.reenterFullscreen
    : overlay === 'SCREEN_SHARE' ? lockdown.reshareScreen
    : overlay === 'CAMERA' ? lockdown.restartCamera : null;
  return (
    <div role="alertdialog" aria-modal="true" aria-labelledby="overlay-title"
      className="flex flex-1 items-center justify-center bg-slate-100 p-6">
      <div className="max-w-md rounded-md border border-slate-200 bg-white p-8 text-center shadow-sm">
        <div className="mx-auto mb-4 flex h-12 w-12 items-center justify-center rounded-full bg-amber-100 text-2xl text-amber-700" aria-hidden>!</div>
        <h2 id="overlay-title" className="mb-2 text-lg font-semibold text-slate-900">{copy.title}</h2>
        <p className="mb-6 text-sm text-slate-600">{copy.body}</p>
        {lockdown.message ? <p className="mb-4 text-sm text-red-700">{lockdown.message}</p> : null}
        {copy.action && act ? <Button onClick={() => void act()}>{copy.action}</Button> : null}
      </div>
    </div>
  );
}
