import type { AckedAnswer, AnswerPayload } from '@/lib/api/types';
import type { AnswerStore } from '@/lib/idb/answerBuffer';

/**
 * Offline-resilient autosave (PRD SAV-1..3, SAV-6; ARCHITECTURE §4.2; CLAUDE.md §6):
 * - every change gets the item's next clientSeq and is written to IndexedDB first;
 * - a per-item 800 ms debounce sends only the latest change per item;
 * - network errors, timeouts and 5xx retry with exponential backoff (1 s → 30 s) and keep the UI "Offline";
 * - on reload, buffered changes newer than the server's acknowledged answers are flushed again.
 * The server decides what is stored (highest clientSeq wins); this class never assumes success before the ack.
 */

export type SaveOutcome =
  | { kind: 'acked'; ackedSeq: number }
  /** Network failure, timeout, 5xx or 429: try again later. */
  | { kind: 'retry' }
  /** 400: malformed for this item; never retried (SAV-7). */
  | { kind: 'rejected'; code: string }
  /** 409: the attempt no longer accepts this save (closed, paused, section locked, other session). */
  | { kind: 'conflict'; code: string; state: string | undefined };

export type SaveTransport = (itemKey: string, clientSeq: number, payload: AnswerPayload) => Promise<SaveOutcome>;

export type SyncStatus = 'saved' | 'saving' | 'offline';

export interface SyncSnapshot {
  status: SyncStatus;
  pending: number;
}

interface ItemState {
  seq: number;
  /** Latest change not yet acknowledged, if any. */
  pending: { seq: number; payload: AnswerPayload } | null;
  inFlight: boolean;
  timer: ReturnType<typeof setTimeout> | null;
  backoffMs: number;
}

export interface AnswerSyncOptions {
  debounceMs?: number;
  minBackoffMs?: number;
  maxBackoffMs?: number;
  /** Called on conflicts such as ATTEMPT_CLOSED or SESSION_REVOKED, so the page can show the real state. */
  onConflict?: (code: string, state: string | undefined) => void;
}

export class AnswerSync {
  private readonly items = new Map<string, ItemState>();
  private readonly listeners = new Set<(s: SyncSnapshot) => void>();
  private readonly debounceMs: number;
  private readonly minBackoffMs: number;
  private readonly maxBackoffMs: number;
  private offline = false;
  private stopped = false;

  constructor(
    private readonly attemptId: string,
    private readonly buffer: AnswerStore,
    private readonly transport: SaveTransport,
    private readonly options: AnswerSyncOptions = {},
  ) {
    this.debounceMs = options.debounceMs ?? 800;
    this.minBackoffMs = options.minBackoffMs ?? 1_000;
    this.maxBackoffMs = options.maxBackoffMs ?? 30_000;
  }

  /**
   * PRD SAV-6: starts from the server's acknowledged answers; buffered changes with a higher clientSeq (made
   * offline, or lost in a crash) are re-flushed in sequence order.
   *
   * @return the payload to show per item: the newer of the server answer and the buffered change
   */
  async hydrate(serverAnswers: AckedAnswer[]): Promise<Map<string, AnswerPayload>> {
    const shown = new Map<string, AnswerPayload>();
    for (const answer of serverAnswers) {
      this.state(answer.itemKey).seq = answer.clientSeq;
      shown.set(answer.itemKey, answer.payload);
    }
    const buffered = (await this.buffer.list(this.attemptId)).sort((a, b) => a.clientSeq - b.clientSeq);
    for (const entry of buffered) {
      const item = this.state(entry.itemKey);
      if (entry.clientSeq > item.seq && !entry.rejected) {
        item.seq = entry.clientSeq;
        item.pending = { seq: entry.clientSeq, payload: entry.payload };
        shown.set(entry.itemKey, entry.payload);
      } else if (entry.clientSeq <= item.seq && !entry.acked) {
        await this.buffer.markAcked(this.attemptId, entry.itemKey, item.seq);
      }
    }
    for (const [itemKey, item] of this.items) {
      if (item.pending) {
        void this.send(itemKey);
      }
    }
    this.emit();
    return shown;
  }

  /** PRD SAV-1/SAV-2: records a change durably, then saves it after the debounce. */
  async change(itemKey: string, payload: AnswerPayload): Promise<void> {
    if (this.stopped) {
      return;
    }
    const item = this.state(itemKey);
    item.seq += 1;
    const seq = item.seq;
    item.pending = { seq, payload };
    this.emit();
    await this.buffer.put(this.attemptId, itemKey, seq, payload);
    if (item.timer) {
      clearTimeout(item.timer);
    }
    item.timer = setTimeout(() => {
      item.timer = null;
      void this.send(itemKey);
    }, this.debounceMs);
  }

  /** Sends every pending change now (submit, section change, reconnect). Resolves once nothing is pending or `timeoutMs` passes. */
  async flush(timeoutMs = 10_000): Promise<boolean> {
    for (const [itemKey, item] of this.items) {
      if (item.timer) {
        clearTimeout(item.timer);
        item.timer = null;
      }
      if (item.pending && !item.inFlight) {
        item.backoffMs = 0;
        void this.send(itemKey);
      }
    }
    const deadline = Date.now() + timeoutMs;
    while (this.pendingCount() > 0 && Date.now() < deadline && !this.stopped) {
      await new Promise((resolve) => setTimeout(resolve, 100));
    }
    return this.pendingCount() === 0;
  }

  /** The browser came back online: retry now instead of waiting out the backoff. */
  retryNow(): void {
    for (const [itemKey, item] of this.items) {
      if (item.pending && !item.inFlight) {
        if (item.timer) {
          clearTimeout(item.timer);
          item.timer = null;
        }
        item.backoffMs = 0;
        void this.send(itemKey);
      }
    }
  }

  /** Stops all sending, e.g. after submit or when the attempt ended elsewhere. */
  stop(): void {
    this.stopped = true;
    for (const item of this.items.values()) {
      if (item.timer) {
        clearTimeout(item.timer);
      }
    }
  }

  pendingCount(): number {
    let count = 0;
    for (const item of this.items.values()) {
      if (item.pending) {
        count += 1;
      }
    }
    return count;
  }

  snapshot(): SyncSnapshot {
    const pending = this.pendingCount();
    return { status: pending === 0 ? 'saved' : this.offline ? 'offline' : 'saving', pending };
  }

  subscribe(listener: (s: SyncSnapshot) => void): () => void {
    this.listeners.add(listener);
    listener(this.snapshot());
    return () => this.listeners.delete(listener);
  }

  private async send(itemKey: string): Promise<void> {
    const item = this.state(itemKey);
    if (this.stopped || item.inFlight || !item.pending) {
      return;
    }
    const { seq, payload } = item.pending;
    item.inFlight = true;
    this.emit();
    let outcome: SaveOutcome;
    try {
      outcome = await this.transport(itemKey, seq, payload);
    } catch {
      outcome = { kind: 'retry' };
    }
    item.inFlight = false;
    switch (outcome.kind) {
      case 'acked':
        item.backoffMs = 0;
        this.offline = [...this.items.values()].some((i) => i.backoffMs > 0);
        await this.buffer.markAcked(this.attemptId, itemKey, outcome.ackedSeq);
        if (item.pending && item.pending.seq <= outcome.ackedSeq) {
          item.pending = null;
        }
        break;
      case 'retry':
        item.backoffMs = item.backoffMs === 0 ? this.minBackoffMs : Math.min(item.backoffMs * 2, this.maxBackoffMs);
        this.offline = true;
        this.emit();
        if (!item.timer && !this.stopped) {
          item.timer = setTimeout(() => {
            item.timer = null;
            void this.send(itemKey);
          }, item.backoffMs);
        }
        return;
      case 'rejected':
        await this.buffer.markRejected(this.attemptId, itemKey, seq);
        if (item.pending?.seq === seq) {
          item.pending = null;
        }
        break;
      case 'conflict':
        // The attempt state decides; keep the buffered entry for the examiner path (SAV-5) and stop.
        this.options.onConflict?.(outcome.code, outcome.state);
        if (outcome.code === 'ATTEMPT_CLOSED' || outcome.code === 'SESSION_REVOKED') {
          this.stop();
        } else if (item.pending?.seq === seq) {
          item.pending = null;
        }
        break;
    }
    this.emit();
    // A newer change arrived while this one was in flight and its debounce already fired.
    if (item.pending && !item.timer && !item.inFlight) {
      void this.send(itemKey);
    }
  }

  private state(itemKey: string): ItemState {
    let item = this.items.get(itemKey);
    if (!item) {
      item = { seq: 0, pending: null, inFlight: false, timer: null, backoffMs: 0 };
      this.items.set(itemKey, item);
    }
    return item;
  }

  private emit(): void {
    const snap = this.snapshot();
    this.listeners.forEach((listener) => listener(snap));
  }
}
