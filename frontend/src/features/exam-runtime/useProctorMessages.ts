import { useCallback, useEffect, useState } from 'react';
import { api, ApiError } from '@/lib/api/client';
import { subscribe } from '@/lib/ws/stomp';

/** PRD LIV-3 / LIV-5: warnings, messages and the raised hand on the candidate side. */

export interface ProctorMessage {
  id: string;
  attemptId: string;
  kind: 'WARN' | 'MESSAGE' | 'RAISE_HAND';
  body: string;
  at: string;
}

interface Push {
  type: string;
  attemptId: string;
  messageId: string;
  body: string;
  at: string;
}

const base = (attemptId: string) => `/api/attempts/${attemptId}`;

export const messagesApi = {
  pending: (attemptId: string) => api<ProctorMessage[]>(`${base(attemptId)}/messages`),
  ack: (attemptId: string, id: string) => api<ProctorMessage>(`${base(attemptId)}/messages/${id}/ack`, { method: 'POST' }),
  raiseHand: (attemptId: string, text: string) =>
    api<ProctorMessage>(`${base(attemptId)}/raise-hand`, { method: 'POST', body: { text } }),
};

export function useProctorMessages(attemptId: string, enabled: boolean) {
  const [queue, setQueue] = useState<ProctorMessage[]>([]);
  const [handRaised, setHandRaised] = useState(false);

  const add = useCallback((m: ProctorMessage) => {
    setQueue((q) => (q.some((x) => x.id === m.id) ? q : [...q, m]));
  }, []);

  useEffect(() => {
    if (!enabled) {
      return undefined;
    }
    void messagesApi.pending(attemptId).then((list) => list.forEach(add)).catch(() => undefined);
    return subscribe('/user/queue/attempt-events', (body) => {
      const push = body as Push;
      if (push.attemptId !== attemptId || (push.type !== 'WARNED' && push.type !== 'MESSAGE')) {
        return;
      }
      add({ id: push.messageId, attemptId, kind: push.type === 'WARNED' ? 'WARN' : 'MESSAGE', body: push.body, at: push.at });
      if (push.type === 'MESSAGE') {
        setHandRaised(false);
      }
    });
  }, [attemptId, enabled, add]);

  /** Warnings first: a warning must be acknowledged before anything else (LIV-3). */
  const current = queue.find((m) => m.kind === 'WARN') ?? queue[0] ?? null;

  const acknowledge = useCallback(async (id: string) => {
    setQueue((q) => q.filter((m) => m.id !== id));
    try {
      await messagesApi.ack(attemptId, id);
    } catch {
      // Acknowledgement is best-effort; the server shows the message again on reload if it was lost.
    }
  }, [attemptId]);

  const raiseHand = useCallback(async (text: string): Promise<string | null> => {
    try {
      await messagesApi.raiseHand(attemptId, text);
      setHandRaised(true);
      return null;
    } catch (e) {
      if (e instanceof ApiError && e.status === 409 && e.currentState === 'RAISED') {
        setHandRaised(true);
        return null;
      }
      return e instanceof ApiError ? e.message : 'Could not reach the proctor. Try again.';
    }
  }, [attemptId]);

  return { current, acknowledge, handRaised, raiseHand };
}
