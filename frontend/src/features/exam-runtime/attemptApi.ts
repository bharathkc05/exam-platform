import { api, ApiError } from '@/lib/api/client';
import type { AnswerPayload, AttemptState, Receipt, SaveAck, Section, Started } from '@/lib/api/types';
import type { JoinToken } from '@/lib/live/publisher';
import type { SaveOutcome } from './answerSync';

/** Delivery attempt endpoints (ARCHITECTURE §6.2). */

const base = (attemptId: string) => `/api/attempts/${attemptId}`;

export const attemptApi = {
  state: (attemptId: string) => api<AttemptState>(`${base(attemptId)}/state`),
  start: (attemptId: string, accessCode?: string) =>
    api<Started>(`${base(attemptId)}/start`, { method: 'POST', body: accessCode ? { accessCode } : {} }),
  section: (attemptId: string, ordinal: number) => api<Section>(`${base(attemptId)}/sections/${ordinal}`),
  leaveSection: (attemptId: string, ordinal: number) =>
    api<Started>(`${base(attemptId)}/sections/${ordinal}/leave`, { method: 'POST' }),
  /** PRD ATT-8; the Idempotency-Key makes a retried submit harmless (ARCHITECTURE §6.1). */
  submit: (attemptId: string, idempotencyKey: string) =>
    api<Receipt>(`${base(attemptId)}/submit`, { method: 'POST', headers: { 'Idempotency-Key': idempotencyKey } }),
  /** PRD LIV-1: publish-only SFU token for this running attempt. */
  liveToken: (attemptId: string) => api<JoinToken>(`${base(attemptId)}/livekit-token`, { method: 'POST' }),
};

/** PRD SAV-1 transport: 5 s timeout (ARCHITECTURE §4.2), errors mapped to retry / reject / conflict. */
export function saveTransport(attemptId: string) {
  return async (itemKey: string, clientSeq: number, payload: AnswerPayload): Promise<SaveOutcome> => {
    try {
      const ack = await api<SaveAck>(`${base(attemptId)}/answers/${encodeURIComponent(itemKey)}`, {
        method: 'PUT',
        body: { clientSeq, payload },
        timeoutMs: 5_000,
      });
      return { kind: 'acked', ackedSeq: ack.ackedSeq };
    } catch (error) {
      if (!(error instanceof ApiError) || error.retryable) {
        return { kind: 'retry' };
      }
      if (error.status === 409) {
        return { kind: 'conflict', code: error.code, state: error.currentState };
      }
      return { kind: 'rejected', code: error.code };
    }
  };
}
