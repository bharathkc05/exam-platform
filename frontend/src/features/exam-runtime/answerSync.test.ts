import type { AnswerPayload } from '@/lib/api/types';
import type { AnswerStore, BufferedAnswer } from '@/lib/idb/answerBuffer';
import { AnswerSync, type SaveOutcome, type SaveTransport } from './answerSync';

/** In-memory stand-in for the IndexedDB buffer with the same semantics (latest change per item). */
class MemoryStore implements AnswerStore {
  readonly entries = new Map<string, BufferedAnswer>();

  async put(attemptId: string, itemKey: string, clientSeq: number, payload: AnswerPayload) {
    const existing = this.entries.get(itemKey);
    if (!existing || existing.clientSeq < clientSeq) {
      this.entries.set(itemKey, { attemptId, itemKey, clientSeq, payload, acked: false, rejected: false });
    }
  }

  async markAcked(_attemptId: string, itemKey: string, ackedSeq: number) {
    const e = this.entries.get(itemKey);
    if (e && e.clientSeq <= ackedSeq) {
      this.entries.set(itemKey, { ...e, acked: true });
    }
  }

  async markRejected(_attemptId: string, itemKey: string, clientSeq: number) {
    const e = this.entries.get(itemKey);
    if (e && e.clientSeq === clientSeq) {
      this.entries.set(itemKey, { ...e, rejected: true });
    }
  }

  async list() {
    return [...this.entries.values()];
  }

  async clear() {
    this.entries.clear();
  }
}

const tf = (value: boolean): AnswerPayload => ({ kind: 'TRUE_FALSE', value });
const fast = { debounceMs: 20, minBackoffMs: 10, maxBackoffMs: 40 };

/** A server that keeps the highest clientSeq per item, like the real upsert (SAV-1). */
function fakeServer() {
  const stored = new Map<string, { seq: number; payload: AnswerPayload }>();
  const calls: { itemKey: string; seq: number }[] = [];
  let offline = false;
  const transport: SaveTransport = async (itemKey, seq, payload): Promise<SaveOutcome> => {
    calls.push({ itemKey, seq });
    if (offline) {
      return { kind: 'retry' };
    }
    const current = stored.get(itemKey);
    if (!current || current.seq < seq) {
      stored.set(itemKey, { seq, payload });
    }
    return { kind: 'acked', ackedSeq: Math.max(seq, current?.seq ?? 0) };
  };
  return { stored, calls, transport, setOffline: (value: boolean) => { offline = value; } };
}

describe('AnswerSync', () => {
  it('SAV-1: debounces per item and sends only the latest change with increasing clientSeq', async () => {
    const server = fakeServer();
    const store = new MemoryStore();
    const sync = new AnswerSync('a1', store, server.transport, fast);

    await sync.change('i1', tf(true));
    await sync.change('i1', tf(false));
    await sync.change('i1', tf(true));

    await vi.waitFor(() => expect(sync.snapshot().status).toBe('saved'));
    expect(server.calls).toEqual([{ itemKey: 'i1', seq: 3 }]);
    expect(server.stored.get('i1')).toEqual({ seq: 3, payload: tf(true) });
    expect(store.entries.get('i1')?.acked).toBe(true);
  });

  it('SAV-2/SAV-3: offline saves stay pending with backoff, then flush on reconnect (P1-AC3)', async () => {
    const server = fakeServer();
    server.setOffline(true);
    const sync = new AnswerSync('a1', new MemoryStore(), server.transport, fast);
    for (let i = 1; i <= 5; i++) {
      await sync.change(`i${i}`, tf(i % 2 === 0));
    }

    await vi.waitFor(() => expect(sync.snapshot()).toEqual({ status: 'offline', pending: 5 }));
    server.setOffline(false);
    sync.retryNow();

    await vi.waitFor(() => expect(sync.snapshot()).toEqual({ status: 'saved', pending: 0 }));
    expect(server.stored.size).toBe(5);
    expect([...server.stored.values()].every((v) => v.seq === 1)).toBe(true);
  });

  it('SAV-6: hydration keeps server answers and re-flushes newer buffered changes only', async () => {
    const server = fakeServer();
    const store = new MemoryStore();
    await store.put('a1', 'i1', 4, tf(false)); // made offline, never acked
    await store.put('a1', 'i2', 2, tf(true)); // older than what the server holds
    const sync = new AnswerSync('a1', store, server.transport, fast);

    const shown = await sync.hydrate([
      { itemKey: 'i1', clientSeq: 3, payload: tf(true), answered: true },
      { itemKey: 'i2', clientSeq: 5, payload: tf(false), answered: true },
    ]);

    expect(shown.get('i1')).toEqual(tf(false));
    expect(shown.get('i2')).toEqual(tf(false));
    await vi.waitFor(() => expect(sync.snapshot().status).toBe('saved'));
    expect(server.calls).toEqual([{ itemKey: 'i1', seq: 4 }]);

    await sync.change('i2', tf(true));
    await vi.waitFor(() => expect(server.calls.at(-1)).toEqual({ itemKey: 'i2', seq: 6 }));
  });

  it('SAV-7: a rejected payload is not retried', async () => {
    const store = new MemoryStore();
    const transport = vi.fn<SaveTransport>().mockResolvedValue({ kind: 'rejected', code: 'INVALID_ANSWER' });
    const sync = new AnswerSync('a1', store, transport, fast);

    await sync.change('i1', tf(true));
    await vi.waitFor(() => expect(sync.snapshot().pending).toBe(0));
    await new Promise((r) => setTimeout(r, 80));

    expect(transport).toHaveBeenCalledTimes(1);
    expect(store.entries.get('i1')?.rejected).toBe(true);
  });

  it('SAV-5: ATTEMPT_CLOSED stops sending, keeps the buffered entry and reports the state', async () => {
    const store = new MemoryStore();
    const onConflict = vi.fn();
    const transport = vi.fn<SaveTransport>().mockResolvedValue({ kind: 'conflict', code: 'ATTEMPT_CLOSED', state: 'AUTO_SUBMITTED' });
    const sync = new AnswerSync('a1', store, transport, { ...fast, onConflict });

    await sync.change('i1', tf(true));
    await vi.waitFor(() => expect(onConflict).toHaveBeenCalledWith('ATTEMPT_CLOSED', 'AUTO_SUBMITTED'));
    await sync.change('i2', tf(false));
    await new Promise((r) => setTimeout(r, 60));

    expect(transport).toHaveBeenCalledTimes(1);
    expect(store.entries.get('i1')?.acked).toBe(false);
  });

  it('ATT-8: flush sends pending changes immediately and reports whether everything was acknowledged', async () => {
    const server = fakeServer();
    const sync = new AnswerSync('a1', new MemoryStore(), server.transport, { ...fast, debounceMs: 10_000 });
    await sync.change('i1', tf(true));

    expect(await sync.flush(1_000)).toBe(true);
    expect(server.calls).toHaveLength(1);

    server.setOffline(true);
    await sync.change('i2', tf(true));
    expect(await sync.flush(150)).toBe(false);
  });
});
