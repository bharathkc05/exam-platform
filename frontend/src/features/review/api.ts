import { api } from '@/lib/api/client';

/** Review queue endpoints (ARCHITECTURE §6.2 proctoring; PRD REV-1..6). */

export type CaseStatus = 'OPEN' | 'IN_REVIEW' | 'RESOLVED';
export type Band = 'LOW' | 'MEDIUM' | 'HIGH';
export type Outcome = 'CLEARED' | 'WARNING_RECORDED' | 'INVALIDATED';

export interface CaseSummary {
  caseId: string;
  attemptId: string;
  examId: string;
  examTitle: string | null;
  candidateName: string | null;
  candidateExternalId: string | null;
  status: CaseStatus;
  band: Band;
  flagCount: number;
  score: number;
  submittedAt: string | null;
  claimedBy: string | null;
  escalated: boolean;
  outcome: Outcome | null;
}

export interface FlagView {
  id: string;
  code: string;
  severity: string;
  weight: number;
  source: string;
  clientTime: string | null;
  receivedAt: string;
  durationMs: number;
  occurrences: number;
  details: Record<string, unknown>;
  evidenceMissing: boolean;
  dismissed: boolean;
  dismissedReason: string | null;
}

export interface CaseDetail {
  summary: CaseSummary;
  attemptState: string | null;
  resolvedAt: string | null;
  outcomeNote: string | null;
  flags: FlagView[];
  notes: { id: string; authorId: string; kind: string; body: string; at: string }[];
}

export interface QueueFilter {
  examId?: string;
  status?: CaseStatus;
  band?: Band;
  code?: string;
}

export const reviewApi = {
  queue: (f: QueueFilter) => {
    const params = new URLSearchParams(Object.entries(f).filter(([, v]) => v) as [string, string][]);
    return api<CaseSummary[]>(`/api/review/cases?${params.toString()}`);
  },
  detail: (id: string) => api<CaseDetail>(`/api/review/cases/${id}`),
  claim: (id: string) => api<CaseDetail>(`/api/review/cases/${id}/claim`, { method: 'POST' }),
  release: (id: string) => api<CaseDetail>(`/api/review/cases/${id}/release`, { method: 'POST' }),
  resolve: (id: string, outcome: Outcome, note: string) =>
    api<CaseDetail>(`/api/review/cases/${id}/resolve`, { method: 'POST', body: { outcome, note } }),
  reopen: (id: string, text: string) => api<CaseDetail>(`/api/review/cases/${id}/reopen`, { method: 'POST', body: { text } }),
  note: (id: string, text: string) => api<CaseDetail>(`/api/review/cases/${id}/notes`, { method: 'POST', body: { text } }),
  dismiss: (flagId: string, text: string) => api<FlagView>(`/api/review/flags/${flagId}/dismiss`, { method: 'POST', body: { text } }),
};

export const BAND_TONE: Record<Band, 'red' | 'amber' | 'neutral'> = { HIGH: 'red', MEDIUM: 'amber', LOW: 'neutral' };

export function label(code: string): string {
  return code.replaceAll('_', ' ').toLowerCase();
}
