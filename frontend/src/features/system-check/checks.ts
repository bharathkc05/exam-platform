import type { BaselineUpload } from '@/lib/api/types';
import { frameQuality, type FrameQuality } from './rows';

/**
 * Browser-side measurements of the System Check (PRD §5.6). The server re-validates every number; these only give
 * the candidate immediate feedback with remediation. Missing APIs are reported, never polyfilled (CLAUDE.md §6).
 */

export interface BrowserInfo {
  ok: boolean;
  name: string | null;
  major: number | null;
  reason: string | null;
}

/** PRD §5.6 step 1 / NFR-9: desktop Chrome or Edge, recent major. */
export function detectBrowser(userAgent: string, minMajor: number): BrowserInfo {
  if (/Mobile|Android|iPhone|iPad/.test(userAgent)) {
    return { ok: false, name: null, major: null, reason: 'Use a laptop or desktop computer.' };
  }
  if (/OPR\/|SamsungBrowser|YaBrowser|Vivaldi|Firefox\//.test(userAgent)) {
    return { ok: false, name: null, major: null, reason: 'Install the latest Chrome or Edge on a laptop/desktop.' };
  }
  const edge = /Edg\/(\d+)/.exec(userAgent);
  const chrome = /Chrome\/(\d+)/.exec(userAgent);
  const match = edge ?? chrome;
  if (!match?.[1]) {
    return { ok: false, name: null, major: null, reason: 'Install the latest Chrome or Edge on a laptop/desktop.' };
  }
  const name = edge ? 'Edge' : 'Chrome';
  const major = Number(match[1]);
  if (major < minMajor) {
    return { ok: false, name, major, reason: `Update ${name} to version ${minMajor} or later.` };
  }
  return { ok: true, name, major, reason: null };
}

type ScreenWithExtended = Screen & { isExtended?: boolean };
type WindowWithScreens = Window & { getScreenDetails?: () => Promise<unknown> };

/** PRD §5.6 step 1: the APIs the exam needs; returns the missing ones. */
export function missingApis(): string[] {
  const missing: string[] = [];
  if (!navigator.mediaDevices || typeof navigator.mediaDevices.getDisplayMedia !== 'function') {
    missing.push('Screen capture');
  }
  if (typeof document.documentElement.requestFullscreen !== 'function') {
    missing.push('Fullscreen');
  }
  if (typeof indexedDB === 'undefined') {
    missing.push('IndexedDB');
  }
  if (typeof WebSocket === 'undefined') {
    missing.push('WebSocket');
  }
  if (typeof (window.screen as ScreenWithExtended).isExtended !== 'boolean') {
    missing.push('Display detection (screen.isExtended)');
  }
  return missing;
}

/** Throughput in kbps for `bytes` received in `ms` milliseconds. */
export function kbps(bytes: number, ms: number): number {
  return ms <= 0 ? 0 : Math.round((bytes * 8) / ms);
}

export function median(values: number[]): number {
  const sorted = [...values].sort((a, b) => a - b);
  const mid = Math.floor(sorted.length / 2);
  if (sorted.length === 0) {
    return 0;
  }
  return sorted.length % 2 === 1 ? (sorted[mid] ?? 0) : Math.round(((sorted[mid - 1] ?? 0) + (sorted[mid] ?? 0)) / 2);
}

/** PRD §5.6 step 2: median round trip of a tiny API request. */
export async function measureRtt(samples = 5): Promise<number> {
  const times: number[] = [];
  for (let i = 0; i < samples; i++) {
    const start = performance.now();
    await fetch(`/api/auth/csrf?rtt=${i}`, { credentials: 'same-origin', cache: 'no-store' });
    times.push(performance.now() - start);
  }
  return Math.round(median(times));
}

/** PRD §5.6 step 2: a timed fetch of an incompressible test payload served with the app. */
export async function measureDownlinkKbps(): Promise<number> {
  const start = performance.now();
  const response = await fetch(`/speedtest.bin?t=${Date.now()}`, { cache: 'no-store' });
  const body = await response.arrayBuffer();
  return kbps(body.byteLength, performance.now() - start);
}

/**
 * PRD §5.6 step 4: asks for the Window Management permission (so `isExtended` is accurate) and reads it.
 * @return true/false, or null if the browser cannot tell
 */
export async function detectExtendedDisplay(): Promise<boolean | null> {
  const win = window as WindowWithScreens;
  if (typeof win.getScreenDetails === 'function') {
    try {
      await win.getScreenDetails();
    } catch {
      // permission denied: isExtended is still reported, possibly less precisely
    }
  }
  const extended = (window.screen as ScreenWithExtended).isExtended;
  return typeof extended === 'boolean' ? extended : null;
}

/**
 * Waits until the preview shows a decoded camera frame. Right after getUserMedia the element can report 0x0 or no
 * data for a moment, and drawing it then gave an empty or black baseline photo.
 */
export async function waitForFrame(video: HTMLVideoElement, timeoutMs = 5000): Promise<void> {
  const started = performance.now();
  while (video.readyState < HTMLMediaElement.HAVE_CURRENT_DATA || video.videoWidth === 0) {
    if (performance.now() - started > timeoutMs) {
      throw new Error('The camera did not start. Close other apps that use it, then try again.');
    }
    await new Promise((resolve) => setTimeout(resolve, 100));
  }
}

/**
 * PRD §5.6 step 8 / EVD-1: the baseline photo, taken from the live preview the candidate sees (not a hidden second
 * element), ≤ 640 px wide, JPEG q≈0.6. Cameras often send dark frames while they adjust exposure, so a frame that
 * fails {@link frameQuality} is retried a few times before the reason is shown.
 */
export async function capturePhoto(video: HTMLVideoElement, attempts = 6, retryMs = 300): Promise<Blob> {
  await waitForFrame(video);
  const width = Math.min(640, video.videoWidth);
  const height = Math.round((width / video.videoWidth) * video.videoHeight);
  const canvas = document.createElement('canvas');
  canvas.width = width;
  canvas.height = height;
  const context = canvas.getContext('2d', { willReadFrequently: true });
  if (!context) {
    throw new Error('This browser cannot take photos.');
  }
  let quality: FrameQuality = { ok: false, reason: 'The camera did not deliver an image.' };
  for (let i = 0; i < attempts; i++) {
    context.drawImage(video, 0, 0, width, height);
    quality = frameQuality(context.getImageData(0, 0, width, height).data);
    if (quality.ok) {
      return new Promise((resolve, reject) =>
        canvas.toBlob((blob) => (blob ? resolve(blob) : reject(new Error('The photo could not be encoded.'))), 'image/jpeg', 0.6),
      );
    }
    await new Promise((resolve) => setTimeout(resolve, retryMs));
  }
  throw new Error(quality.reason ?? 'The photo could not be taken.');
}

/**
 * AD-13: uploads straight to object storage with the server-issued POST policy; the image never passes through
 * the app server. The file field must come last.
 */
export async function uploadWithPolicy(upload: BaselineUpload, file: Blob): Promise<void> {
  const form = new FormData();
  Object.entries(upload.fields).forEach(([name, value]) => form.append(name, value));
  form.append('file', file, 'baseline.jpg');
  let response: Response;
  try {
    response = await fetch(upload.url, { method: 'POST', body: form });
  } catch {
    // A network-level failure: the storage host is unreachable, blocked, or its certificate is not trusted.
    throw new Error('Could not reach the photo storage. Check your connection (and any firewall or VPN), then try again.');
  }
  if (!response.ok) {
    throw new Error(response.status === 403
      ? 'The upload permission expired. Take the photo again.'
      : `The photo upload failed (${response.status}). Take the photo again.`);
  }
}
