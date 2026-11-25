import { useCallback, useEffect, useRef, useState } from 'react';
import { api, ApiError } from '@/lib/api/client';
import type { Capability } from '@/lib/api/types';
import * as media from '@/lib/media/mediaStore';
import { TelemetryQueue, type FlagCode } from '@/lib/telemetry/telemetryQueue';

/**
 * Lockdown and browser telemetry (PRD LCK-1..9). Blocking overlays are client-side: they *hide* content and never
 * pause the timer, so revoking a permission cannot freeze the clock (PRD §5.9 design note). Every signal is a flag
 * for human review only (FLG-4).
 */

export type Overlay = 'FULLSCREEN' | 'EXTENDED_DISPLAY' | 'SCREEN_SHARE' | 'CAMERA';

/** LCK-2: hidden or blurred for longer than this raises a flag. */
const AWAY_THRESHOLD_MS = 2_000;
/** LCK-2: the first seconds after start are a benign window (permission prompts closing, fullscreen settling). */
const START_GRACE_MS = 3_000;
/** LCK-6/7: a muted track counts as ended after this long. */
const MUTE_THRESHOLD_MS = 5_000;
/** LCK-4: print, save, view-source, find. */
const BLOCKED_KEYS = new Set(['p', 's', 'u', 'f']);

type ScreenWithExtended = Screen & { isExtended?: boolean } & EventTarget;

export interface Lockdown {
  overlays: Overlay[];
  reenterFullscreen: () => Promise<void>;
  reshareScreen: () => Promise<void>;
  restartCamera: () => Promise<void>;
  /** Shared queue, also used by the watermark tamper check (WMK-3). */
  record: (code: FlagCode, durationMs?: number, details?: Record<string, string>) => void;
  message: string | null;
}

function telemetrySender(attemptId: string) {
  return async (batch: unknown): Promise<boolean> => {
    try {
      await api(`/api/attempts/${attemptId}/telemetry`, { method: 'POST', body: batch, timeoutMs: 5_000 });
      return true;
    } catch (error) {
      // Retry later on network/5xx/429; drop a batch the server refuses as invalid (it would never succeed).
      return error instanceof ApiError && !error.retryable;
    }
  };
}

export function useLockdown(attemptId: string, capabilities: Capability[], active: boolean): Lockdown {
  const lockdown = capabilities.includes('LOCKDOWN');
  const needScreen = capabilities.includes('SCREEN_SHARE_REQUIRED');
  const needCamera = capabilities.includes('WEBCAM_REQUIRED');

  const [overlays, setOverlays] = useState<Set<Overlay>>(new Set());
  const [message, setMessage] = useState<string | null>(null);
  const queue = useRef<TelemetryQueue | null>(null);
  const startedAt = useRef(Date.now());
  /** Benign window while a permission or picker dialog is open (LCK-2). */
  const dialogOpen = useRef(false);

  const show = useCallback((overlay: Overlay, on: boolean) => {
    setOverlays((current) => {
      if (current.has(overlay) === on) {
        return current;
      }
      const next = new Set(current);
      if (on) {
        next.add(overlay);
      } else {
        next.delete(overlay);
      }
      return next;
    });
  }, []);

  const suppressed = useCallback(() => dialogOpen.current || Date.now() - startedAt.current < START_GRACE_MS, []);

  const record = useCallback((code: FlagCode, durationMs = 0, details: Record<string, string> = {}) => {
    queue.current?.record(code, durationMs, details);
  }, []);

  // Telemetry queue lifetime.
  useEffect(() => {
    if (!active) {
      return;
    }
    const q = new TelemetryQueue(telemetrySender(attemptId));
    queue.current = q;
    q.start();
    startedAt.current = Date.now();
    return () => {
      void q.stop();
      queue.current = null;
    };
  }, [active, attemptId]);

  // LCK-1..4: fullscreen, tab/window, clipboard, shortcuts.
  useEffect(() => {
    if (!active || !lockdown) {
      return;
    }
    show('FULLSCREEN', !document.fullscreenElement);
    let hiddenAt: number | null = null;
    let blurredAt: number | null = null;
    let hiddenDuringBlur = false;

    const onFullscreen = () => {
      const out = !document.fullscreenElement;
      show('FULLSCREEN', out);
      if (out && !suppressed()) {
        record('FULLSCREEN_EXIT');
      }
    };
    const onVisibility = () => {
      if (document.visibilityState === 'hidden') {
        hiddenAt = Date.now();
        hiddenDuringBlur = true;
      } else if (hiddenAt !== null) {
        const away = Date.now() - hiddenAt;
        hiddenAt = null;
        if (away > AWAY_THRESHOLD_MS && !suppressed()) {
          record('TAB_SWITCH', away);
        }
      }
    };
    const onBlur = () => {
      blurredAt = Date.now();
      hiddenDuringBlur = document.visibilityState === 'hidden';
    };
    const onFocus = () => {
      if (blurredAt === null) {
        return;
      }
      const away = Date.now() - blurredAt;
      blurredAt = null;
      if (!hiddenDuringBlur && away > AWAY_THRESHOLD_MS && !suppressed()) {
        record('WINDOW_BLUR', away);
      }
    };
    const onClipboard = (event: Event) => {
      event.preventDefault();
      record('CLIPBOARD_ATTEMPT', 0, { kind: event.type });
    };
    const onKey = (event: KeyboardEvent) => {
      if ((event.ctrlKey || event.metaKey) && BLOCKED_KEYS.has(event.key.toLowerCase())) {
        event.preventDefault(); // deterrent only (LCK-4)
      }
    };
    document.addEventListener('fullscreenchange', onFullscreen);
    document.addEventListener('visibilitychange', onVisibility);
    window.addEventListener('blur', onBlur);
    window.addEventListener('focus', onFocus);
    for (const type of ['copy', 'cut', 'paste', 'contextmenu']) {
      document.addEventListener(type, onClipboard);
    }
    window.addEventListener('keydown', onKey, true);
    return () => {
      document.removeEventListener('fullscreenchange', onFullscreen);
      document.removeEventListener('visibilitychange', onVisibility);
      window.removeEventListener('blur', onBlur);
      window.removeEventListener('focus', onFocus);
      for (const type of ['copy', 'cut', 'paste', 'contextmenu']) {
        document.removeEventListener(type, onClipboard);
      }
      window.removeEventListener('keydown', onKey, true);
    };
  }, [active, lockdown, record, show, suppressed]);

  // LCK-5: an extended display appearing mid-exam.
  useEffect(() => {
    if (!active || !lockdown) {
      return;
    }
    const screen = window.screen as ScreenWithExtended;
    let wasExtended = screen.isExtended === true;
    show('EXTENDED_DISPLAY', wasExtended);
    const check = () => {
      const extended = screen.isExtended === true;
      if (extended && !wasExtended) {
        record('EXTENDED_DISPLAY_DETECTED');
      }
      wasExtended = extended;
      show('EXTENDED_DISPLAY', extended);
    };
    screen.addEventListener?.('change', check);
    const poll = setInterval(check, 5_000);
    return () => {
      screen.removeEventListener?.('change', check);
      clearInterval(poll);
    };
  }, [active, lockdown, record, show]);

  // LCK-6/7: screen share and camera tracks. Missing streams (e.g. after a reload, SYS-2) need re-acquiring.
  const [mediaEpoch, setMediaEpoch] = useState(0);
  useEffect(() => {
    if (!active) {
      return;
    }
    const cleanups: (() => void)[] = [];
    const watch = (stream: MediaStream | null, overlay: Overlay, code: FlagCode) => {
      const track = stream?.getVideoTracks()[0];
      if (!track || track.readyState !== 'live') {
        show(overlay, true);
        return;
      }
      show(overlay, false);
      let muteTimer: ReturnType<typeof setTimeout> | null = null;
      const lost = () => {
        show(overlay, true);
        record(code);
      };
      const onMute = () => {
        muteTimer = setTimeout(lost, MUTE_THRESHOLD_MS);
      };
      const onUnmute = () => {
        if (muteTimer) {
          clearTimeout(muteTimer);
          muteTimer = null;
        }
      };
      track.addEventListener('ended', lost);
      track.addEventListener('mute', onMute);
      track.addEventListener('unmute', onUnmute);
      cleanups.push(() => {
        onUnmute();
        track.removeEventListener('ended', lost);
        track.removeEventListener('mute', onMute);
        track.removeEventListener('unmute', onUnmute);
      });
    };
    if (needScreen) {
      watch(media.screenShare(), 'SCREEN_SHARE', 'SCREEN_SHARE_ENDED');
    }
    if (needCamera) {
      watch(media.camera(), 'CAMERA', 'CAMERA_ENDED');
    }
    return () => cleanups.forEach((cleanup) => cleanup());
  }, [active, needScreen, needCamera, mediaEpoch, record, show]);

  const withDialog = async (action: () => Promise<void>) => {
    dialogOpen.current = true;
    setMessage(null);
    try {
      await action();
    } finally {
      // Let the focus/visibility events from closing the picker pass before flags count again.
      setTimeout(() => { dialogOpen.current = false; }, 1_000);
    }
  };

  const reenterFullscreen = () => withDialog(async () => {
    try {
      await document.documentElement.requestFullscreen();
    } catch {
      setMessage('Fullscreen was blocked. Click the button again.');
    }
  });

  /** LCK-6: the new track must again be an entire screen. */
  const reshareScreen = () => withDialog(async () => {
    try {
      const stream = await navigator.mediaDevices.getDisplayMedia({ video: { displaySurface: 'monitor' }, audio: false });
      if (stream.getVideoTracks()[0]?.getSettings().displaySurface !== 'monitor') {
        stream.getTracks().forEach((track) => track.stop());
        setMessage('Choose "Entire screen", not a window or tab.');
        return;
      }
      media.setScreen(stream);
      setMediaEpoch((n) => n + 1);
    } catch {
      setMessage('Screen sharing was cancelled. You must share your entire screen to continue.');
    }
  });

  const restartCamera = () => withDialog(async () => {
    try {
      media.setCamera(await navigator.mediaDevices.getUserMedia({ video: true }));
      setMediaEpoch((n) => n + 1);
    } catch {
      setMessage('The camera could not be started. Check the browser and OS camera permissions.');
    }
  });

  const order: Overlay[] = ['EXTENDED_DISPLAY', 'SCREEN_SHARE', 'CAMERA', 'FULLSCREEN'];
  return {
    overlays: order.filter((o) => overlays.has(o)),
    reenterFullscreen,
    reshareScreen,
    restartCamera,
    record,
    message,
  };
}
