import type { AnswerPayload } from '@/lib/api/types';

/**
 * Durable client buffer of answer changes (PRD SAV-2, SAV-6; ARCHITECTURE §4.2). Every change lands here first,
 * keyed by attemptId + itemKey, with its clientSeq and whether the server acknowledged it. Only the latest change
 * per item is kept: the server applies the highest clientSeq anyway.
 */
export interface BufferedAnswer {
  attemptId: string;
  itemKey: string;
  clientSeq: number;
  payload: AnswerPayload;
  acked: boolean;
  /** The server refused it for good (400, or the attempt closed); never re-sent. */
  rejected: boolean;
}

/** What {@link AnswerSync} needs from the buffer; {@link AnswerBuffer} is the IndexedDB implementation. */
export interface AnswerStore {
  put(attemptId: string, itemKey: string, clientSeq: number, payload: AnswerPayload): Promise<void>;
  markAcked(attemptId: string, itemKey: string, ackedSeq: number): Promise<void>;
  markRejected(attemptId: string, itemKey: string, clientSeq: number): Promise<void>;
  list(attemptId: string): Promise<BufferedAnswer[]>;
  clear(attemptId: string): Promise<void>;
}

const DB_NAME = 'exam-runtime';
const STORE = 'answers';

function request<T>(req: IDBRequest<T>): Promise<T> {
  return new Promise((resolve, reject) => {
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error ?? new Error('IndexedDB request failed'));
  });
}

function done(tx: IDBTransaction): Promise<void> {
  return new Promise((resolve, reject) => {
    tx.oncomplete = () => resolve();
    tx.onabort = () => reject(tx.error ?? new Error('IndexedDB transaction aborted'));
    tx.onerror = () => reject(tx.error ?? new Error('IndexedDB transaction failed'));
  });
}

export class AnswerBuffer implements AnswerStore {
  private dbPromise: Promise<IDBDatabase> | null = null;

  constructor(private readonly factory: IDBFactory = indexedDB) {}

  private db(): Promise<IDBDatabase> {
    this.dbPromise ??= new Promise((resolve, reject) => {
      const open = this.factory.open(DB_NAME, 1);
      open.onupgradeneeded = () => {
        const store = open.result.createObjectStore(STORE, { keyPath: ['attemptId', 'itemKey'] });
        store.createIndex('byAttempt', 'attemptId');
      };
      open.onsuccess = () => resolve(open.result);
      open.onerror = () => reject(open.error ?? new Error('Cannot open IndexedDB'));
    });
    return this.dbPromise;
  }

  /** Stores the change unless a newer one for the item is already buffered. */
  async put(attemptId: string, itemKey: string, clientSeq: number, payload: AnswerPayload): Promise<void> {
    const db = await this.db();
    const tx = db.transaction(STORE, 'readwrite');
    const store = tx.objectStore(STORE);
    const existing = (await request(store.get([attemptId, itemKey]))) as BufferedAnswer | undefined;
    if (!existing || existing.clientSeq < clientSeq) {
      const entry: BufferedAnswer = { attemptId, itemKey, clientSeq, payload, acked: false, rejected: false };
      store.put(entry);
    }
    await done(tx);
  }

  /** PRD SAV-2: the server acknowledged everything up to `ackedSeq` for this item. */
  async markAcked(attemptId: string, itemKey: string, ackedSeq: number): Promise<void> {
    await this.update(attemptId, itemKey, (entry) => (entry.clientSeq <= ackedSeq ? { ...entry, acked: true } : entry));
  }

  async markRejected(attemptId: string, itemKey: string, clientSeq: number): Promise<void> {
    await this.update(attemptId, itemKey, (entry) =>
      entry.clientSeq === clientSeq ? { ...entry, rejected: true } : entry,
    );
  }

  async list(attemptId: string): Promise<BufferedAnswer[]> {
    const db = await this.db();
    const tx = db.transaction(STORE, 'readonly');
    const entries = (await request(tx.objectStore(STORE).index('byAttempt').getAll(attemptId))) as BufferedAnswer[];
    await done(tx);
    return entries;
  }

  /** PRD SAV-6: cleared after the submit acknowledgment. */
  async clear(attemptId: string): Promise<void> {
    const db = await this.db();
    const tx = db.transaction(STORE, 'readwrite');
    const store = tx.objectStore(STORE);
    const keys = await request(store.index('byAttempt').getAllKeys(attemptId));
    keys.forEach((key) => store.delete(key));
    await done(tx);
  }

  private async update(attemptId: string, itemKey: string, change: (e: BufferedAnswer) => BufferedAnswer) {
    const db = await this.db();
    const tx = db.transaction(STORE, 'readwrite');
    const store = tx.objectStore(STORE);
    const existing = (await request(store.get([attemptId, itemKey]))) as BufferedAnswer | undefined;
    if (existing) {
      store.put(change(existing));
    }
    await done(tx);
  }
}
