import { api } from '@/lib/api/client';

/** DPDP data-principal requests (ARCHITECTURE §6.2; PRD PRV-3). */

export type RequestKind = 'EXPORT' | 'ERASURE';
export type RequestStatus = 'RECEIVED' | 'DEFERRED' | 'IN_PROGRESS' | 'COMPLETED' | 'REJECTED';

export interface PrivacyRequest {
  id: string;
  userId: string;
  userName: string | null;
  kind: RequestKind;
  status: RequestStatus;
  deferralReason: string | null;
  exportReady: boolean;
  requestedAt: string;
  dueAt: string;
  completedAt: string | null;
  overdue: boolean;
}

export const privacyApi = {
  mine: () => api<PrivacyRequest[]>('/api/me/privacy-requests'),
  request: (kind: RequestKind) => api<PrivacyRequest>('/api/me/privacy-requests', { method: 'POST', body: { kind } }),
  download: (id: string) => api<{ url: string; expiresAt: string }>(`/api/me/privacy-requests/${id}/download`),
  all: () => api<PrivacyRequest[]>('/api/admin/privacy-requests'),
};

export const STATUS_LABEL: Record<RequestStatus, string> = {
  RECEIVED: 'received', IN_PROGRESS: 'in progress', DEFERRED: 'waiting', COMPLETED: 'completed', REJECTED: 'rejected',
};

export const STATUS_TONE: Record<RequestStatus, 'green' | 'amber' | 'neutral' | 'red'> = {
  RECEIVED: 'neutral', IN_PROGRESS: 'neutral', DEFERRED: 'amber', COMPLETED: 'green', REJECTED: 'red',
};

/** Whole days until the SLA due date (negative when overdue). */
export function daysLeft(dueAt: string, now = Date.now()): number {
  return Math.ceil((new Date(dueAt).getTime() - now) / 86_400_000);
}
