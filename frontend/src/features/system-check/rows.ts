import type { CheckStep } from '@/lib/api/types';

/**
 * The permission accordion of reference 3.i/3.ii (PRD §5.6): every required check is one row, in a fixed order, and
 * exactly one row is open at a time. Passing a row closes it and opens the next one. A row can only be worked on
 * once every row above it has passed. The privacy notice comes before the camera (notice before collection, PRV-1)
 * and the baseline photo is part of the webcam row.
 */
export type RowId = 'BROWSER' | 'NETWORK' | 'CLOCK' | 'DISPLAYS' | 'CONSENT' | 'WEBCAM' | 'SCREEN_SHARE' | 'FULLSCREEN';
export type Status = 'idle' | 'running' | 'pass' | 'fail';

export interface Row {
  id: RowId;
  /** The server-side steps this row completes (the webcam row also takes the baseline photo when required). */
  steps: CheckStep[];
  /** Runs by itself when opened; the others wait for the candidate's action (a permission prompt needs a click). */
  automatic: boolean;
}

const ORDER: RowId[] = ['BROWSER', 'NETWORK', 'CLOCK', 'DISPLAYS', 'CONSENT', 'WEBCAM', 'SCREEN_SHARE', 'FULLSCREEN'];
const AUTOMATIC: ReadonlySet<RowId> = new Set(['BROWSER', 'NETWORK', 'CLOCK']);

export function buildRows(required: readonly CheckStep[]): Row[] {
  const wanted = new Set(required);
  return ORDER.filter((id) => wanted.has(id)).map((id) => ({
    id,
    steps: id === 'WEBCAM' && wanted.has('BASELINE') ? ['WEBCAM', 'BASELINE'] : [id],
    automatic: AUTOMATIC.has(id),
  }));
}

export function rowStatus(row: Row, statusOf: (step: CheckStep) => Status): Status {
  const statuses = row.steps.map(statusOf);
  if (statuses.includes('fail')) {
    return 'fail';
  }
  if (statuses.every((s) => s === 'pass')) {
    return 'pass';
  }
  return statuses.includes('running') ? 'running' : 'idle';
}

/** A row is workable once every row above it has passed. */
export function isUnlocked(rows: readonly Row[], index: number, statusOf: (step: CheckStep) => Status): boolean {
  return rows.slice(0, index).every((row) => rowStatus(row, statusOf) === 'pass');
}

/** The row to open: the first one that has not passed, or null when everything passed. */
export function firstOpen(rows: readonly Row[], statusOf: (step: CheckStep) => Status): RowId | null {
  return rows.find((row) => rowStatus(row, statusOf) !== 'pass')?.id ?? null;
}

export interface FrameQuality {
  ok: boolean;
  reason: string | null;
}

/**
 * PRD §5.6 step 8: rejects a baseline frame that cannot show a face: black (camera still starting, covered lens),
 * blown out, or flat (lens cap, virtual camera showing a blank card). RGBA pixels, as from a canvas.
 */
export function frameQuality(rgba: Uint8ClampedArray): FrameQuality {
  const pixels = Math.floor(rgba.length / 4);
  if (pixels === 0) {
    return { ok: false, reason: 'The camera did not deliver an image.' };
  }
  let sum = 0;
  let sumSq = 0;
  for (let i = 0; i < pixels; i++) {
    const luma = 0.299 * (rgba[i * 4] ?? 0) + 0.587 * (rgba[i * 4 + 1] ?? 0) + 0.114 * (rgba[i * 4 + 2] ?? 0);
    sum += luma;
    sumSq += luma * luma;
  }
  const mean = sum / pixels;
  const deviation = Math.sqrt(Math.max(0, sumSq / pixels - mean * mean));
  if (mean < 25) {
    return { ok: false, reason: 'The photo is too dark. Turn on a light and make sure nothing covers the camera.' };
  }
  if (mean > 235) {
    return { ok: false, reason: 'The photo is too bright. Move away from the light behind you.' };
  }
  if (deviation < 8) {
    return { ok: false, reason: 'The photo is blank. Make sure the camera is not covered and shows your face.' };
  }
  return { ok: true, reason: null };
}
