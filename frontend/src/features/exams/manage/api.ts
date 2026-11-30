import { api } from '@/lib/api/client';
import type { Capability } from '@/lib/api/types';

/** Examiner exam endpoints (ARCHITECTURE §6.2 delivery, proctoring flag summary, identity directory). */

export type ExamStatus = 'DRAFT' | 'SCHEDULED' | 'OPEN' | 'CLOSED' | 'RESULTS_RELEASED' | 'ARCHIVED' | 'CANCELLED';
export type ReleaseMode = 'MANUAL' | 'AT_HARD_CLOSE' | 'AFTER_REVIEW';
export type Visibility = 'SCORE_ONLY' | 'SECTION_BREAKDOWN' | 'FULL_REVIEW';
export type SnapshotJobStatus = 'NOT_STARTED' | 'RUNNING' | 'COMPLETED' | 'PARTIAL_FAILURE';

export interface ExamView {
  id: string;
  title: string;
  instructions: string | null;
  paperId: string;
  status: ExamStatus;
  entryOpensAt: string;
  entryClosesAt: string;
  hardCloseAt: string;
  durationMinutes: number;
  accessCodeSet: boolean;
  capabilities: Capability[];
  spotlightEnabled: boolean;
  spotlightRadiusPx: number;
  resultReleaseMode: ReleaseMode;
  resultVisibility: Visibility;
  floorTotalAtZero: boolean;
  snapshotLeadMinutes: number;
  maxPauseMinutes: number;
  evidenceRetentionDays: number;
  cohortIds: string[];
  candidateIds: string[];
  owners: string[];
  snapshotJobStatus: SnapshotJobStatus;
  publishedAt: string | null;
  createdAt: string;
}

/** `POST/PUT /api/exams` body (PRD EXM-1/2/7). `accessCode`: null keeps, '' removes, text sets. */
export interface ExamInput {
  title: string;
  instructions: string | null;
  paperId: string;
  cohortIds: string[];
  candidateIds: string[];
  entryOpensAt: string | null;
  entryClosesAt: string | null;
  hardCloseAt: string | null;
  durationMinutes: number;
  accessCode: string | null;
  capabilities: Capability[];
  spotlightEnabled: boolean;
  spotlightRadiusPx: number;
  resultReleaseMode: ReleaseMode;
  resultVisibility: Visibility;
  floorTotalAtZero: boolean;
  snapshotLeadMinutes: number;
  maxPauseMinutes: number;
  evidenceRetentionDays: number;
}

export interface CandidateView {
  userId: string;
  fullName: string | null;
  externalId: string | null;
  source: 'COHORT' | 'INDIVIDUAL';
  extraMinutes: number;
  extraSeconds: number;
  accessibilityMode: boolean;
  notes: string | null;
  attemptId: string | null;
  attemptStatus: string | null;
}

export interface SnapshotJob {
  status: SnapshotJobStatus;
  startsAt: string;
  total: number;
  generated: number;
  failed: number;
  failures: { attemptId: string; candidateId: string; reason: string; failures: number; lastFailedAt: string }[];
}

export interface ProctorAssignment {
  proctorId: string;
  candidateIds: string[];
  proctorName?: string | null;
}

export interface DirectoryEntry {
  id: string;
  fullName: string;
  externalId: string | null;
  role: 'STUDENT' | 'PROCTOR';
}

export interface CohortSummary {
  id: string;
  code: string;
  name: string;
  memberCount: number;
  createdAt: string;
}

export interface Dashboard {
  examId: string;
  examStatus: ExamStatus;
  attemptsByState: Record<string, number>;
  absent: number;
  withheld: number;
  invalidated: number;
  scores: {
    graded: number;
    mean: number | null;
    median: number | null;
    min: number | null;
    max: number | null;
    maxPossible: number;
    histogramByTenPercent: number[];
  };
  items: { paperItemId: string; questionVersionId: string; responses: number; difficulty: number; discrimination: number | null }[];
}

export interface FlagSummary {
  examId: string;
  flagsByCode: { code: string; flags: number; occurrences: number }[];
  casesByStatus: Record<string, number>;
  attemptsByBand: Record<string, number>;
}

export interface LateAnswer {
  id: string;
  attemptId: string;
  userId: string;
  itemKey: string;
  clientSeq: number;
  payload: unknown;
  receivedAt: string;
  decision: 'PENDING' | 'ACCEPTED' | 'IGNORED';
  decidedAt: string | null;
}

export interface HistoryEntry {
  oldTotal: number | null;
  newTotal: number;
  reason: string;
  actorId: string | null;
  at: string;
}

export interface RegradeInput {
  paperItemId: string;
  questionId: string;
  payloadOverride: unknown;
  ruleOverride: { marks: number; negativeMarks: number; multiPolicy: string | null } | null;
  reason: string;
}

const base = (id: string) => `/api/exams/${id}`;

export const examsApi = {
  list: () => api<ExamView[]>('/api/exams'),
  get: (id: string) => api<ExamView>(base(id)),
  create: (input: ExamInput) => api<ExamView>('/api/exams', { method: 'POST', body: input }),
  update: (id: string, input: ExamInput) => api<ExamView>(base(id), { method: 'PUT', body: input }),
  action: (id: string, action: 'publish' | 'unpublish' | 'cancel' | 'release' | 'archive') =>
    api<ExamView>(`${base(id)}/${action}`, { method: 'POST' }),
  owners: (id: string, coOwnerIds: string[]) => api<ExamView>(`${base(id)}/owners`, { method: 'PUT', body: { coOwnerIds } }),
  candidates: (id: string) => api<CandidateView[]>(`${base(id)}/candidates`),
  accommodation: (id: string, userId: string, body: { extraMinutes: number | null; extraPercent: number | null; accessibilityMode: boolean; notes: string | null }) =>
    api<CandidateView>(`${base(id)}/candidates/${userId}/accommodation`, { method: 'PUT', body }),
  proctors: (id: string) => api<ProctorAssignment[]>(`${base(id)}/proctors`),
  assignProctors: (id: string, assignments: ProctorAssignment[]) =>
    api<ProctorAssignment[]>(`${base(id)}/proctors`, { method: 'PUT', body: { assignments } }),
  snapshotJob: (id: string) => api<SnapshotJob>(`${base(id)}/snapshot-job`),
  retrySnapshots: (id: string) => api<SnapshotJob>(`${base(id)}/snapshot-job/retry`, { method: 'POST' }),
  dashboard: (id: string) => api<Dashboard>(`${base(id)}/dashboard`),
  flagSummary: (id: string) => api<FlagSummary>(`${base(id)}/flag-summary`),
  lateAnswers: (id: string) => api<LateAnswer[]>(`${base(id)}/late-answers`),
  decideLate: (attemptId: string, lateId: string, decision: 'ACCEPTED' | 'IGNORED') =>
    api<LateAnswer>(`/api/attempts/${attemptId}/late-answers/${lateId}/decision`, { method: 'POST', body: { decision } }),
  history: (id: string, attemptId: string) => api<HistoryEntry[]>(`${base(id)}/attempts/${attemptId}/score-history`),
  regrade: (id: string, input: RegradeInput) =>
    api<{ overrideId: string; affectedAttempts: number; regraded: number }>(`${base(id)}/regrades`, { method: 'POST', body: input }),
  /** RES-4: fetched with the session cookie, then saved as a file. */
  downloadCsv: async (id: string, includeInvalidated: boolean) => {
    const response = await fetch(`${base(id)}/results.csv?includeInvalidated=${includeInvalidated}`, { credentials: 'same-origin' });
    if (!response.ok) {
      throw new Error(`Export failed (${response.status})`);
    }
    const url = URL.createObjectURL(await response.blob());
    const link = document.createElement('a');
    link.href = url;
    link.download = `results-${id}.csv`;
    link.click();
    URL.revokeObjectURL(url);
  },
  cohorts: () => api<CohortSummary[]>('/api/directory/cohorts'),
  directory: (role: 'STUDENT' | 'PROCTOR', q: string) =>
    api<{ items: DirectoryEntry[]; nextCursor: string | null }>(`/api/directory/users?role=${role}&limit=50&q=${encodeURIComponent(q)}`),
};

export const STATUS_TONE: Record<ExamStatus, 'neutral' | 'green' | 'amber' | 'red'> = {
  DRAFT: 'amber',
  SCHEDULED: 'green',
  OPEN: 'green',
  CLOSED: 'neutral',
  RESULTS_RELEASED: 'green',
  ARCHIVED: 'neutral',
  CANCELLED: 'red',
};

export const STATUS_LABEL: Record<ExamStatus, string> = {
  DRAFT: 'Draft',
  SCHEDULED: 'Scheduled',
  OPEN: 'Open',
  CLOSED: 'Closed',
  RESULTS_RELEASED: 'Results released',
  ARCHIVED: 'Archived',
  CANCELLED: 'Cancelled',
};

/** What each status means and what happens next (PRD §7.2), shown as the status tooltip and the "Next" column. */
export const STATUS_HELP: Record<ExamStatus, { meaning: string; next: string }> = {
  DRAFT: { meaning: 'Being set up; everything can still change.', next: 'Publish it when it is ready' },
  SCHEDULED: { meaning: 'Published: the paper is frozen and candidates can see it.', next: 'Opens automatically at the start time' },
  OPEN: { meaning: 'The entry window has started; candidates are taking it.', next: 'Closes by itself once every attempt has ended' },
  CLOSED: { meaning: 'Everyone is done and scores are calculated, but candidates cannot see results yet.', next: 'Release results' },
  RESULTS_RELEASED: { meaning: 'Candidates can see their results.', next: 'Archive it when you no longer need it' },
  ARCHIVED: { meaning: 'Read-only, kept for records.', next: '—' },
  CANCELLED: { meaning: 'Called off before it started; candidates were told.', next: '—' },
};
