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

export const liveApi = {
  exams: () => api<LiveExam[]>('/api/proctor/exams'),
  grid: (examId: string) => api<Grid>(`/api/proctor/exams/${examId}/live`),
  token: (examId: string) => api<JoinToken>(`/api/proctor/exams/${examId}/livekit-token`, { method: 'POST' }),
};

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
