/**
 * Server-authoritative time on the client (PRD ATT-4, F6; CLAUDE.md §6). The client only estimates the offset
 * between its clock and the server's so it can *display* `deadline − (Date.now() + offset)`; it never decides
 * expiry on its own.
 */

/**
 * NTP-style estimate from one round trip: the server stamped `serverTime` somewhere between `sentAt` and
 * `receivedAt` (client clock), assumed to be the midpoint.
 */
export function estimateOffset(serverTime: string | number, sentAt: number, receivedAt: number): number {
  const server = typeof serverTime === 'number' ? serverTime : Date.parse(serverTime);
  return Math.round(server - (sentAt + receivedAt) / 2);
}

/** Milliseconds left, never negative. */
export function remainingMs(deadline: string | null, offsetMs: number, now: number = Date.now()): number {
  if (!deadline) {
    return 0;
  }
  return Math.max(0, Date.parse(deadline) - (now + offsetMs));
}

/** `H:MM:SS` or `MM:SS`, rounded up so the display shows 00:00 only when time is really up. */
export function formatRemaining(ms: number): string {
  const total = Math.ceil(ms / 1000);
  const hours = Math.floor(total / 3600);
  const minutes = Math.floor((total % 3600) / 60);
  const seconds = total % 60;
  const mm = String(minutes).padStart(2, '0');
  const ss = String(seconds).padStart(2, '0');
  return hours > 0 ? `${hours}:${mm}:${ss}` : `${mm}:${ss}`;
}

/** The workspace timer pill (references 4/5): "59 min 53 sec", "1 hr 05 min 09 sec". */
export function formatCountdown(ms: number): string {
  const total = Math.max(0, Math.ceil(ms / 1000));
  const hours = Math.floor(total / 3600);
  const minutes = Math.floor((total % 3600) / 60);
  const seconds = total % 60;
  const pad = (n: number) => String(n).padStart(2, '0');
  return hours > 0 ? `${hours} hr ${pad(minutes)} min ${pad(seconds)} sec` : `${minutes} min ${pad(seconds)} sec`;
}

/**
 * Keeps the best (lowest round-trip) recent sample, so one slow heartbeat ack does not skew the display by half
 * its latency. Samples older than `maxAgeMs` are dropped so clock drift is still followed.
 */
export class OffsetTracker {
  private samples: { offset: number; rtt: number; at: number }[] = [];

  constructor(private readonly maxAgeMs = 5 * 60_000) {}

  add(serverTime: string, sentAt: number, receivedAt: number): number {
    this.samples.push({ offset: estimateOffset(serverTime, sentAt, receivedAt), rtt: receivedAt - sentAt, at: receivedAt });
    this.samples = this.samples.filter((s) => receivedAt - s.at <= this.maxAgeMs);
    return this.offset;
  }

  get offset(): number {
    const best = this.samples.reduce<{ offset: number; rtt: number } | null>(
      (min, s) => (min === null || s.rtt < min.rtt ? s : min),
      null,
    );
    return best?.offset ?? 0;
  }
}

/** ISO instant → value for an `<input type="datetime-local">` in the browser's time zone. */
export function toLocalInput(iso: string | null | undefined): string {
  if (!iso) {
    return '';
  }
  const d = new Date(iso);
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

/** `datetime-local` value (browser time zone) → ISO instant; null when empty. */
export function fromLocalInput(value: string): string | null {
  return value ? new Date(value).toISOString() : null;
}

export function formatDateTime(iso: string | null | undefined): string {
  return iso ? new Date(iso).toLocaleString([], { dateStyle: 'medium', timeStyle: 'short' }) : '—';
}
