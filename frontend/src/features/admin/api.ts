import { api } from '@/lib/api/client';
import type { Role } from '@/lib/api/types';

/** ADMIN endpoints (ARCHITECTURE §6.2 identity and audit; PRD USR-1..5, AUD-1/2). */

export type UserStatus = 'INVITED' | 'ACTIVE' | 'DEACTIVATED' | 'ANONYMIZED';

export interface AdminUser {
  id: string;
  email: string;
  fullName: string;
  externalId: string | null;
  role: Role;
  status: UserStatus;
  defaultExtraTimePct: number;
  defaultAccessibilityMode: boolean;
  createdAt: string;
}

export interface Link {
  url: string;
  expiresAt: string;
}

export interface ImportReport {
  report: {
    totalRows: number;
    validRows: { row: number; name: string; email: string; role: Role; externalId: string | null; cohortCodes: string[] }[];
    issues: { row: number; field: string; message: string }[];
  };
  committed: boolean;
  invites: { row: number; userId: string; email: string; inviteUrl: string; expiresAt: string }[];
}

export interface Cohort {
  id: string;
  code: string;
  name: string;
  memberCount: number;
  createdAt: string;
}

export interface CohortDetail {
  id: string;
  code: string;
  name: string;
  members: AdminUser[];
}

export interface AuditEntry {
  seq: number;
  occurredAt: string;
  actorId: string | null;
  actorRole: string | null;
  action: string;
  targetType: string;
  targetId: string | null;
  examId: string | null;
  attemptId: string | null;
  ip: string | null;
  reason: string | null;
  details: Record<string, unknown>;
}

export interface ChainReport {
  valid: boolean;
  rowsChecked: number;
  firstBrokenSeq: number | null;
  problem: string | null;
  headSeq: number;
}

function query(params: Record<string, string | number | undefined>) {
  return new URLSearchParams(Object.entries(params).filter(([, v]) => v !== undefined && v !== '').map(([k, v]) => [k, String(v)])).toString();
}

export const adminApi = {
  users: (f: { role?: Role; status?: UserStatus; q?: string; cursor?: string }) =>
    api<{ items: AdminUser[]; nextCursor: string | null }>(`/api/admin/users?${query({ ...f, limit: 50 })}`),
  createUser: (body: { email: string; fullName: string; role: Role; externalId: string | null; cohortCodes: string[] }) =>
    api<{ user: AdminUser; invite: Link }>('/api/admin/users', { method: 'POST', body }),
  updateUser: (id: string, body: Partial<{ fullName: string; externalId: string; role: Role; status: UserStatus; defaultExtraTimePct: number; defaultAccessibilityMode: boolean }>) =>
    api<AdminUser>(`/api/admin/users/${id}`, { method: 'PATCH', body }),
  actionLink: (id: string, purpose: 'INVITE' | 'PASSWORD_RESET') =>
    api<Link>(`/api/admin/users/${id}/action-links`, { method: 'POST', body: { purpose } }),
  importUsers: (file: File, mode: 'validate' | 'commit' | 'commitValid') => {
    const form = new FormData();
    form.append('file', file);
    return api<ImportReport>(`/api/admin/users/import?mode=${mode}`, { method: 'POST', form });
  },
  cohorts: () => api<Cohort[]>('/api/admin/cohorts'),
  cohort: (id: string) => api<CohortDetail>(`/api/admin/cohorts/${id}`),
  createCohort: (body: { code: string; name: string }) => api<Cohort>('/api/admin/cohorts', { method: 'POST', body }),
  setMembers: (id: string, userIds: string[]) =>
    api<CohortDetail>(`/api/admin/cohorts/${id}/members`, { method: 'PUT', body: { userIds } }),
  audit: (f: { action?: string; examId?: string; actorId?: string; beforeSeq?: number }) =>
    api<{ items: AuditEntry[]; nextBeforeSeq: number | null }>(`/api/admin/audit?${query({ ...f, limit: 50 })}`),
  verifyChain: () => api<ChainReport>('/api/admin/audit/verify', { method: 'POST' }),
};
