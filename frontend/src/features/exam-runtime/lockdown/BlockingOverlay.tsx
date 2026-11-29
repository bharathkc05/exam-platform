import { Button } from '@/components/ui';
import { AlertCircleIcon } from '@/components/ui/icons';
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
      className="flex flex-1 items-center justify-center bg-canvas p-6">
      <div className="max-w-md rounded-box border border-line bg-surface p-8 text-center">
        <AlertCircleIcon size={44} className="mx-auto mb-4 text-warning" />
        <h2 id="overlay-title" className="mb-2 text-section font-semibold text-fg">{copy.title}</h2>
        <p className="mb-6 text-note text-fg-muted">{copy.body}</p>
        {lockdown.message ? <p className="mb-4 text-note text-danger">{lockdown.message}</p> : null}
        {copy.action && act ? <Button size="md" onClick={() => void act()}>{copy.action}</Button> : null}
      </div>
    </div>
  );
}
