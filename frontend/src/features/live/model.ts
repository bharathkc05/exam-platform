import { api } from '@/lib/api/client';
import type { JoinToken } from '@/lib/live/publisher';

/** Live proctoring endpoints and grid model (ARCHITECTURE §6.2-6.3; PRD LIV-2, LIV-8). */

export interface LiveExam {
  examId: string;
  title: string;
  status: string;
  entryOpensAt: string;
  effectiveCloseAt: string;
}

export interface Tile {
  candidateId: string;
  name: string | null;
  externalId: string | null;
  attemptId: string | null;
  state: string;
  band: 'LOW' | 'MEDIUM' | 'HIGH';
  score: number | null;
  lastFlagCode: string | null;
  lastFlagAt: string | null;
  /** null: SFU presence unknown */
  connected: boolean | null;
  camera: boolean;
  screen: boolean;
  proctorIds: string[];
}

export interface Staff {
  userId: string;
  name: string | null;
  online: boolean;
}

export interface Grid {
  examId: string;
  title: string;
  status: string;
  effectiveCloseAt: string;
  recommendedPerProctor: number;
  tiles: Tile[];
  staff: Staff[];
}

export type Delta =
  | { type: 'tile'; attemptId: string; state?: string | null; band?: Tile['band'] | null; lastFlagCode?: string | null;
    lastFlagAt?: string | null; connected?: boolean | null; camera?: boolean | null; screen?: boolean | null }
  | { type: 'staff'; userId: string; online: boolean };

export interface Message {
  id: string;
  attemptId: string;
  kind: 'WARN' | 'MESSAGE' | 'RAISE_HAND';
  direction: string;
  body: string;
  at: string;
  ackedAt: string | null;
}

export interface Alert {
  type: 'FLAG' | 'AUTO_RESUMED';
  attemptId: string;
  code: string | null;
  severity: string | null;
  at: string;
}

export interface HandPush {
  type: 'RAISED' | 'CLEARED';
  messageId: string;
  attemptId: string;
}

export interface CaptureUpload {
  feed: 'webcam' | 'screen';
  url: string;
  key: string;
  fields: Record<string, string>;
  expiresAt: string;
}

export interface Evidence {
  id: string;
  attemptId: string;
  kind: string;
  feed: string;
  sizeBytes: number;
  uploadedAt: string;
}

export interface Control {
  attemptId: string;
  state: string;
  deadline: string | null;
  pausedAt: string | null;
}

/** AD-8: every proctor command carries a fresh Idempotency-Key, so a retried click never acts twice. */
function command<T>(path: string, body: unknown, key: string): Promise<T> {
  return api<T>(path, { method: 'POST', body, headers: { 'Idempotency-Key': key } });
}

const attempt = (id: string) => `/api/proctor/attempts/${id}`;

export const liveApi = {
  exams: () => api<LiveExam[]>('/api/proctor/exams'),
  grid: (examId: string) => api<Grid>(`/api/proctor/exams/${examId}/live`),
  token: (examId: string) => api<JoinToken>(`/api/proctor/exams/${examId}/livekit-token`, { method: 'POST' }),
  hands: (examId: string) => api<Message[]>(`/api/proctor/exams/${examId}/hands`),
  dismissHand: (messageId: string) => api<unknown>(`/api/proctor/hands/${messageId}/dismiss`, { method: 'POST' }),
  // PRD LIV-3 (proctoring): warn, message, note
  warn: (id: string, text: string, key: string) => command<Message>(`${attempt(id)}/warn`, { text }, key),
  message: (id: string, text: string, key: string) => command<Message>(`${attempt(id)}/message`, { text }, key),
  note: (id: string, text: string, key: string) => command<unknown>(`${attempt(id)}/notes`, { text }, key),
  // PRD LIV-3 (delivery): pause, resume, extend, terminate
  pause: (id: string, reason: string, key: string) => command<Control>(`${attempt(id)}/pause`, { reason }, key),
  resume: (id: string, reason: string, key: string) => command<Control>(`${attempt(id)}/resume`, { reason }, key),
  extend: (id: string, minutes: number, reason: string, key: string) =>
    command<Control>(`${attempt(id)}/extend`, { minutes, reason }, key),
  terminate: (id: string, reason: string, key: string) => command<Control>(`${attempt(id)}/terminate`, { reason }, key),
  // PRD LIV-7 / AD-22: Capture now
  capture: (id: string, feeds: string[]) => api<CaptureUpload[]>(`${attempt(id)}/capture`, { method: 'POST', body: { feeds } }),
  register: (id: string, keys: string[]) => api<Evidence[]>(`${attempt(id)}/evidence`, { method: 'POST', body: { keys } }),
  evidence: (attemptId: string) => api<Evidence[]>(`/api/review/attempts/${attemptId}/evidence`),
  evidenceUrl: (evidenceId: string) => api<{ id: string; url: string; expiresAt: string }>(`/api/evidence/${evidenceId}/url`),
};

/** EVD-1: a browser POST straight to object storage with the presigned policy; the app server never sees the image. */
export async function uploadToStorage(upload: CaptureUpload, image: Blob): Promise<void> {
  const form = new FormData();
  Object.entries(upload.fields).forEach(([k, v]) => form.append(k, v));
  form.append('file', image, `${upload.feed}.jpg`);
  const response = await fetch(upload.url, { method: 'POST', body: form, credentials: 'omit' });
  if (!response.ok) {
    throw new Error(`Upload failed (${response.status})`);
  }
}

/** Grabs the current frame of a playing video as a JPEG of at most 500 KB (PRD EVD-1 limit). */
export async function grabFrame(video: HTMLVideoElement, maxBytes = 500_000): Promise<Blob | null> {
  if (!video.videoWidth || !video.videoHeight) {
    return null;
  }
  const canvas = document.createElement('canvas');
  canvas.width = video.videoWidth;
  canvas.height = video.videoHeight;
  canvas.getContext('2d')?.drawImage(video, 0, 0);
  for (const quality of [0.85, 0.7, 0.5, 0.35]) {
    const blob = await new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, 'image/jpeg', quality));
    if (blob && blob.size <= maxBytes) {
      return blob;
    }
  }
  return null;
}

/** Merges one pushed delta; null or missing fields are unchanged, and unknown attempts are ignored. */
export function applyDelta(grid: Grid, delta: Delta): Grid {
  if (delta.type === 'staff') {
    return { ...grid, staff: grid.staff.map((s) => (s.userId === delta.userId ? { ...s, online: delta.online } : s)) };
  }
  let changed = false;
  const tiles = grid.tiles.map((t) => {
    if (t.attemptId !== delta.attemptId) {
      return t;
    }
    changed = true;
    return {
      ...t,
      state: delta.state ?? t.state,
      band: delta.band ?? t.band,
      lastFlagCode: delta.lastFlagCode ?? t.lastFlagCode,
      lastFlagAt: delta.lastFlagAt ?? t.lastFlagAt,
      connected: delta.connected ?? t.connected,
      camera: delta.camera ?? t.camera,
      screen: delta.screen ?? t.screen,
    };
  });
  return changed ? { ...grid, tiles } : grid;
}

/** PRD LIV-8: a candidate is unattended when they have proctors and none of them is connected. */
export function unattended(tile: Tile, staff: Staff[]): boolean {
  if (tile.proctorIds.length === 0) {
    return false;
  }
  const online = new Set(staff.filter((s) => s.online).map((s) => s.userId));
  return !tile.proctorIds.some((id) => online.has(id));
}

/** Running attempts first, then high risk, then by name. */
export function sortTiles(tiles: Tile[]): Tile[] {
  const rank = (t: Tile) => (t.state === 'IN_PROGRESS' || t.state === 'PAUSED_BY_PROCTOR' ? 0 : t.state === 'NOT_STARTED' || t.state === 'READY' ? 2 : 1);
  const risk = { HIGH: 0, MEDIUM: 1, LOW: 2 } as const;
  return [...tiles].sort((a, b) => rank(a) - rank(b) || risk[a.band] - risk[b.band]
    || (a.name ?? '').localeCompare(b.name ?? ''));
}

export function label(code: string): string {
  return code.replaceAll('_', ' ').toLowerCase();
}
