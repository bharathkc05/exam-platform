/**
 * Client-side debounce and batching of lockdown telemetry (PRD LCK-8, FLG-1; CLAUDE.md §6):
 * - repeats of the same code within 10 s merge into one flag with a count and the total duration;
 * - closed flags go out in batches every 5 s; HIGH/CRITICAL codes go out immediately;
 * - a failed batch is retried with the same batchId and seqs, which the server stores only once.
 * Telemetry never decides anything about the attempt (FLG-4).
 */

export type FlagCode =
  | 'TAB_SWITCH'
  | 'WINDOW_BLUR'
  | 'FULLSCREEN_EXIT'
  | 'CLIPBOARD_ATTEMPT'
  | 'EXTENDED_DISPLAY_DETECTED'
  | 'SCREEN_SHARE_ENDED'
  | 'CAMERA_ENDED'
  | 'WATERMARK_TAMPERED';

export const IMMEDIATE: ReadonlySet<FlagCode> = new Set([
  'EXTENDED_DISPLAY_DETECTED',
  'SCREEN_SHARE_ENDED',
  'CAMERA_ENDED',
  'WATERMARK_TAMPERED',
]);

export interface ClientFlag {
  seq: number;
  code: FlagCode;
  clientTime: string;
  durationMs: number;
  count: number;
  details: Record<string, string>;
}

export interface Batch {
  batchId: string;
  flags: ClientFlag[];
}

export type BatchSender = (batch: Batch) => Promise<boolean>;

interface Open {
  flag: ClientFlag;
  openedAt: number;
}

export interface TelemetryOptions {
  mergeWindowMs?: number;
  flushEveryMs?: number;
  now?: () => number;
  newId?: () => string;
}

export class TelemetryQueue {
  private seq = 0;
  private readonly open = new Map<FlagCode, Open>();
  private readonly ready: ClientFlag[] = [];
  private readonly retry: Batch[] = [];
  private sending = false;
  private timer: ReturnType<typeof setInterval> | null = null;
  private readonly mergeWindowMs: number;
  private readonly flushEveryMs: number;
  private readonly now: () => number;
  private readonly newId: () => string;

  constructor(private readonly send: BatchSender, options: TelemetryOptions = {}) {
    this.mergeWindowMs = options.mergeWindowMs ?? 10_000;
    this.flushEveryMs = options.flushEveryMs ?? 5_000;
    this.now = options.now ?? (() => Date.now());
    this.newId = options.newId ?? (() => crypto.randomUUID());
  }

  start(): void {
    this.timer ??= setInterval(() => void this.flush(), this.flushEveryMs);
  }

  /** Stops the timer after a final flush of everything, open flags included. */
  async stop(): Promise<void> {
    if (this.timer) {
      clearInterval(this.timer);
      this.timer = null;
    }
    this.closeAll();
    await this.flush();
  }

  record(code: FlagCode, durationMs = 0, details: Record<string, string> = {}): void {
    const now = this.now();
    const current = this.open.get(code);
    if (current && now - current.openedAt < this.mergeWindowMs) {
      current.flag.count += 1;
      current.flag.durationMs += Math.max(0, Math.round(durationMs));
    } else {
      if (current) {
        this.ready.push(current.flag);
      }
      this.seq += 1;
      this.open.set(code, {
        openedAt: now,
        flag: { seq: this.seq, code, clientTime: new Date(now).toISOString(), durationMs: Math.max(0, Math.round(durationMs)), count: 1, details },
      });
    }
    if (IMMEDIATE.has(code)) {
      const urgent = this.open.get(code);
      if (urgent) {
        this.open.delete(code);
        this.ready.push(urgent.flag);
      }
      void this.flush();
    }
  }

  /** Flags waiting to be sent, open or closed (for tests and the debug panel). */
  pending(): number {
    return this.open.size + this.ready.length + this.retry.reduce((n, b) => n + b.flags.length, 0);
  }

  async flush(): Promise<void> {
    if (this.sending) {
      return;
    }
    this.closeExpired();
    if (this.ready.length > 0) {
      this.retry.push({ batchId: this.newId(), flags: this.ready.splice(0, this.ready.length) });
    }
    this.sending = true;
    try {
      while (this.retry.length > 0) {
        const batch = this.retry[0];
        if (!batch) {
          break;
        }
        let ok = false;
        try {
          ok = await this.send(batch);
        } catch {
          ok = false;
        }
        if (!ok) {
          return; // keep it (same batchId) for the next tick
        }
        this.retry.shift();
      }
    } finally {
      this.sending = false;
    }
  }

  private closeExpired(): void {
    const now = this.now();
    for (const [code, entry] of this.open) {
      if (now - entry.openedAt >= this.mergeWindowMs) {
        this.open.delete(code);
        this.ready.push(entry.flag);
      }
    }
  }

  private closeAll(): void {
    for (const entry of this.open.values()) {
      this.ready.push(entry.flag);
    }
    this.open.clear();
  }
}
