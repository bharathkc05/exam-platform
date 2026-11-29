import { useCallback, useEffect, useRef } from 'react';
import { ApiError, keepSessionFresh } from '@/lib/api/client';
import { isEnded, type AnswerPayload, type AttemptEventPush, type HeartbeatAck, type Receipt, type Started } from '@/lib/api/types';
import { AnswerBuffer } from '@/lib/idb/answerBuffer';
import * as media from '@/lib/media/mediaStore';
import { OffsetTracker, remainingMs } from '@/lib/time/serverClock';
import { send, subscribe } from '@/lib/ws/stomp';
import { AnswerSync } from './answerSync';
import { attemptApi, saveTransport } from './attemptApi';
import { useRuntime } from './runtimeStore';

const HEARTBEAT_MS = 15_000;
const POLL_WITHOUT_ACK_MS = 30_000;
const GRACE_MS = 5_000;

/**
 * Drives one attempt in the browser (PRD ATT-1..9, SAV-1..6, AUTH-6; ARCHITECTURE §4.1-4.2): start or resume,
 * autosave through {@link AnswerSync}, the 15 s STOMP heartbeat that re-syncs the clock offset and deadlines,
 * server pushes, and the client-side submit at zero. The server stays authoritative throughout: every timer here
 * only *asks* the server and then shows what it says.
 */
export function useExamRuntime(attemptId: string) {
  const buffer = useRef(new AnswerBuffer());
  const sync = useRef<AnswerSync | null>(null);
  const offsets = useRef(new OffsetTracker());
  const instanceId = useRef(crypto.randomUUID());
  const ending = useRef(false);

  const store = useRuntime;

  const finish = useCallback(async (receipt: Receipt | null) => {
    sync.current?.stop();
    await buffer.current.clear(attemptId).catch(() => undefined);
    media.stopAll();
    if (document.fullscreenElement) {
      await document.exitFullscreen().catch(() => undefined);
    }
    const attempt = store.getState().attempt;
    store.getState().set({
      phase: 'ended',
      receipt: receipt ?? (attempt?.receiptId
        ? { attemptId, state: attempt.state, receiptId: attempt.receiptId, submittedAt: attempt.submittedAt ?? '' }
        : null),
    });
  }, [attemptId, store]);

  /** Re-reads the server state and shows it (after pushes, conflicts, section expiry or missing heartbeat acks). */
  const refresh = useCallback(async () => {
    const sentAt = Date.now();
    try {
      const attempt = await attemptApi.state(attemptId);
      store.getState().set({ offsetMs: offsets.current.add(attempt.serverTime, sentAt, Date.now()) });
      const previous = store.getState().attempt;
      store.getState().set({ attempt });
      if (isEnded(attempt.state)) {
        await finish(null);
        return;
      }
      if (attempt.state === 'PAUSED_BY_PROCTOR') {
        store.getState().set({ phase: 'paused' });
        return;
      }
      if (attempt.state === 'IN_PROGRESS') {
        const sectionChanged = previous?.currentSection !== attempt.currentSection || !store.getState().section;
        if (sectionChanged || store.getState().phase === 'paused') {
          const section = await attemptApi.section(attemptId, attempt.currentSection);
          store.getState().set(sectionChanged ? { section, currentIndex: 0, view: 'overview' } : { section });
        }
        store.getState().set({ phase: 'running' });
      }
    } catch (error) {
      if (error instanceof ApiError && error.code === 'SESSION_REVOKED') {
        sync.current?.stop();
        store.getState().set({ phase: 'revoked' });
      }
    }
  }, [attemptId, finish, store]);

  const onConflict = useCallback((code: string) => {
    if (code === 'SESSION_REVOKED') {
      store.getState().set({ phase: 'revoked' });
    } else {
      void refresh();
    }
  }, [refresh, store]);

  const enter = useCallback(async (started: Started, sentAt: number) => {
    store.getState().set({ offsetMs: offsets.current.add(started.attempt.serverTime, sentAt, Date.now()) });
    if (!sync.current) {
      sync.current = new AnswerSync(attemptId, buffer.current, saveTransport(attemptId), { onConflict });
      sync.current.subscribe((snapshot) => store.getState().set({ sync: snapshot }));
    }
    const shown = await sync.current.hydrate(started.attempt.answers);
    store.getState().set({
      attempt: started.attempt,
      section: started.section,
      answers: Object.fromEntries(shown),
      currentIndex: 0,
      view: 'overview',
      message: null,
      phase: started.attempt.state === 'PAUSED_BY_PROCTOR' ? 'paused' : 'running',
    });
  }, [attemptId, onConflict, store]);

  /** Start (READY) or resume (running) behind the single-session lock (PRD ATT-1, AUTH-6). */
  const start = useCallback(async (accessCode?: string) => {
    const sentAt = Date.now();
    try {
      await enter(await attemptApi.start(attemptId, accessCode), sentAt);
    } catch (error) {
      if (!(error instanceof ApiError)) {
        store.getState().set({ message: 'Could not reach the server. Check your connection and try again.' });
        return;
      }
      switch (error.code) {
        case 'EXAM_OPEN_ELSEWHERE':
          store.getState().set({ phase: 'elsewhere' });
          break;
        case 'ATTEMPT_CLOSED':
          await refresh();
          break;
        case 'CHECK_REQUIRED':
        case 'CHECK_EXPIRED':
          store.getState().set({ phase: 'needs-check', message: error.message });
          break;
        default:
          store.getState().set({ message: error.message });
      }
    }
  }, [attemptId, enter, refresh, store]);

  // Initial load: rehydrate, or show the start screen.
  useEffect(() => {
    store.getState().reset();
    ending.current = false;
    void (async () => {
      try {
        const attempt = await attemptApi.state(attemptId);
        store.getState().set({ attempt });
        if (attempt.state === 'NOT_STARTED') {
          store.getState().set({ phase: 'needs-check' });
        } else if (attempt.state === 'READY') {
          store.getState().set({ phase: 'start' });
        } else if (isEnded(attempt.state)) {
          await finish(null);
        } else {
          await start();
        }
      } catch (error) {
        if (error instanceof ApiError && error.code === 'SESSION_REVOKED') {
          await start(); // the attempt runs in a lapsed or other session: resume or take over (AUTH-6)
        } else {
          store.getState().set({ phase: 'error', message: error instanceof ApiError ? error.message : null });
        }
      }
    })();
    return () => {
      sync.current?.stop();
      sync.current = null; // a remount (StrictMode, navigation) builds a fresh engine from IndexedDB
    };
  }, [attemptId, finish, start, store]);

  // Heartbeat, pushes and the poll fallback while the attempt runs (ARCHITECTURE §6.3, §7.3).
  const phase = useRuntime((s) => s.phase);
  const live = phase === 'running' || phase === 'paused';
  useEffect(() => {
    if (!live) {
      return;
    }
    let seq = 0;
    let lastAck = Date.now();
    const sentAt = new Map<number, number>();
    const offAck = subscribe('/user/queue/heartbeat-ack', (body) => {
      const ack = body as HeartbeatAck;
      if (ack.clientInstanceId !== instanceId.current) {
        return; // another tab's ack (user queues reach every tab)
      }
      lastAck = Date.now();
      const sent = sentAt.get(ack.seq);
      sentAt.delete(ack.seq);
      if (sent !== undefined) {
        store.getState().set({ offsetMs: offsets.current.add(ack.serverTime, sent, Date.now()) });
      }
      if (!ack.sessionValid) {
        sync.current?.stop();
        store.getState().set({ phase: 'revoked' });
        return;
      }
      const attempt = store.getState().attempt;
      if (!attempt) {
        return;
      }
      if (ack.state !== attempt.state || ack.currentSection !== attempt.currentSection) {
        void refresh();
      } else if (ack.deadline !== attempt.deadline || ack.sectionDeadline !== attempt.sectionDeadline) {
        store.getState().set({ attempt: { ...attempt, deadline: ack.deadline, sectionDeadline: ack.sectionDeadline } });
      }
    });
    const stopSessionKeeper = keepSessionFresh();
    const offEvents = subscribe('/user/queue/attempt-events', (body) => {
      const event = body as AttemptEventPush;
      if (event.attemptId !== attemptId) {
        return;
      }
      if (event.type === 'PAUSED') {
        store.getState().set({ phase: 'paused' });
      } else if (event.type === 'TIME_UPDATED') {
        const attempt = store.getState().attempt;
        if (attempt && event.deadline) {
          store.getState().set({ attempt: { ...attempt, deadline: event.deadline } });
        }
      }
      void refresh();
    });
    const beat = () => {
      seq += 1;
      sentAt.set(seq, Date.now());
      send(`/app/attempts/${attemptId}/heartbeat`, {
        clientInstanceId: instanceId.current,
        seq,
        clientTime: Date.now(),
        fullscreen: Boolean(document.fullscreenElement),
        visible: document.visibilityState === 'visible',
        isExtended: (window.screen as Screen & { isExtended?: boolean }).isExtended ?? null,
      });
      if (Date.now() - lastAck > POLL_WITHOUT_ACK_MS) {
        void refresh(); // no heartbeat ack (WebSocket or fan-out down): poll the state instead
      }
    };
    const first = setTimeout(beat, 1_000);
    const timer = setInterval(beat, HEARTBEAT_MS);
    const online = () => sync.current?.retryNow();
    window.addEventListener('online', online);
    return () => {
      clearTimeout(first);
      clearInterval(timer);
      offAck();
      offEvents();
      stopSessionKeeper();
      window.removeEventListener('online', online);
    };
  }, [live, attemptId, refresh, store]);

  /** PRD ATT-8: flushes the buffer (up to 10 s), then submits. `force` skips waiting for unsynced answers. */
  const submit = useCallback(async (force: boolean): Promise<'submitted' | 'pending' | 'failed'> => {
    if (!force && !(await sync.current?.flush(10_000) ?? true)) {
      return 'pending';
    }
    try {
      const receipt = await attemptApi.submit(attemptId, crypto.randomUUID());
      await finish(receipt);
      return 'submitted';
    } catch (error) {
      if (error instanceof ApiError && error.status === 409) {
        await refresh();
        return isEnded(store.getState().attempt?.state ?? 'IN_PROGRESS') ? 'submitted' : 'failed';
      }
      return 'failed';
    }
  }, [attemptId, finish, refresh, store]);

  // PRD ATT-5: the client also submits at zero; the server's auto-submit is authoritative either way.
  useEffect(() => {
    if (phase !== 'running') {
      return;
    }
    const timer = setInterval(() => {
      const { attempt, offsetMs } = store.getState();
      if (!attempt || ending.current) {
        return;
      }
      if (attempt.deadline && remainingMs(attempt.deadline, offsetMs) === 0) {
        ending.current = true;
        void (async () => {
          await sync.current?.flush(GRACE_MS - 1_000);
          const outcome = await submit(true);
          if (outcome === 'failed') {
            ending.current = false;
          }
        })();
      } else if (attempt.sectionDeadline && attempt.sectionDeadline !== attempt.deadline
        && remainingMs(attempt.sectionDeadline, offsetMs) === 0
        && Date.now() + offsetMs > Date.parse(attempt.sectionDeadline) + GRACE_MS + 1_000) {
        void refresh(); // ATT-3: the server has locked the section by now
      }
    }, 1_000);
    return () => clearInterval(timer);
  }, [phase, refresh, store, submit]);

  const answer = useCallback((itemKey: string, payload: AnswerPayload) => {
    store.getState().setAnswer(itemKey, payload);
    void sync.current?.change(itemKey, payload);
  }, [store]);

  /** PRD ATT-3: saves pending answers, then locks the section and opens the next. */
  const leaveSection = useCallback(async () => {
    const attempt = store.getState().attempt;
    if (!attempt) {
      return;
    }
    await sync.current?.flush(5_000);
    try {
      const started = await attemptApi.leaveSection(attemptId, attempt.currentSection);
      store.getState().set({ attempt: started.attempt, section: started.section, currentIndex: 0, view: 'overview' });
    } catch {
      await refresh();
    }
  }, [attemptId, refresh, store]);

  return { start, answer, leaveSection, submit, refresh };
}
