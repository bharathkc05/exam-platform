import { create } from 'zustand';
import type { AnswerPayload, AttemptState, Receipt, Section } from '@/lib/api/types';
import type { SyncSnapshot } from './answerSync';

/** Exam runtime state (CLAUDE.md §6: a small Zustand store; server state otherwise lives in TanStack Query). */

export type Phase =
  | 'loading'
  | 'start'
  | 'running'
  | 'paused'
  | 'ended'
  | 'elsewhere'
  | 'revoked'
  | 'needs-check'
  | 'error';

/** The two workspace screens: the section's question list (reference 4) and one question (reference 5). */
export type View = 'overview' | 'question';

interface RuntimeState {
  phase: Phase;
  attempt: AttemptState | null;
  section: Section | null;
  view: View;
  answers: Record<string, AnswerPayload>;
  visited: Record<string, true>;
  marked: Record<string, true>;
  currentIndex: number;
  offsetMs: number;
  sync: SyncSnapshot;
  receipt: Receipt | null;
  message: string | null;

  set: (patch: Partial<RuntimeState>) => void;
  setAnswer: (itemKey: string, payload: AnswerPayload) => void;
  visit: (itemKey: string) => void;
  toggleMark: (itemKey: string) => void;
  reset: () => void;
}

const initial = {
  phase: 'loading' as Phase,
  attempt: null,
  section: null,
  view: 'overview' as View,
  answers: {},
  visited: {},
  marked: {},
  currentIndex: 0,
  offsetMs: 0,
  sync: { status: 'saved', pending: 0 } as SyncSnapshot,
  receipt: null,
  message: null,
};

export const useRuntime = create<RuntimeState>((set) => ({
  ...initial,
  set: (patch) => set(patch),
  setAnswer: (itemKey, payload) => set((s) => ({ answers: { ...s.answers, [itemKey]: payload } })),
  visit: (itemKey) => set((s) => (s.visited[itemKey] ? s : { visited: { ...s.visited, [itemKey]: true } })),
  toggleMark: (itemKey) =>
    set((s) => ({
      marked: s.marked[itemKey]
        ? Object.fromEntries(Object.entries(s.marked).filter(([key]) => key !== itemKey))
        : { ...s.marked, [itemKey]: true },
    })),
  reset: () => set(initial),
}));

/** Whether a payload counts as answered (mirrors the server's SAV-7 rule for the palette). */
export function isAnswered(payload: AnswerPayload | undefined): boolean {
  if (!payload) {
    return false;
  }
  switch (payload.kind) {
    case 'CHOICE':
      return payload.optionIds.length > 0;
    case 'TRUE_FALSE':
      return payload.value !== null;
    case 'FILL_BLANK':
      return payload.blanks.some((b) => b.trim().length > 0);
  }
}
