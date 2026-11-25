import { estimateOffset, formatRemaining, OffsetTracker, remainingMs } from './serverClock';

describe('serverClock', () => {
  it('ATT-4 / F6: the offset is the server time minus the round-trip midpoint, whatever the client clock says', () => {
    const clientHoursOff = Date.parse('2026-12-01T06:00:00Z');
    const server = '2026-12-01T09:00:00.150Z';
    expect(estimateOffset(server, clientHoursOff, clientHoursOff + 300)).toBe(3 * 3600_000);
  });

  it('ATT-4: remaining time uses deadline − (now + offset) and never goes negative', () => {
    const deadline = '2026-12-01T10:00:00Z';
    const now = Date.parse('2026-12-01T09:59:00Z');
    expect(remainingMs(deadline, 0, now)).toBe(60_000);
    expect(remainingMs(deadline, 30_000, now)).toBe(30_000);
    expect(remainingMs(deadline, 120_000, now)).toBe(0);
    expect(remainingMs(null, 0, now)).toBe(0);
  });

  it('formats with rounding up, so 00:00 only shows at zero', () => {
    expect(formatRemaining(0)).toBe('00:00');
    expect(formatRemaining(1)).toBe('00:01');
    expect(formatRemaining(61_000)).toBe('01:01');
    expect(formatRemaining(3_600_000 + 5_000)).toBe('1:00:05');
  });

  it('ATT-4: the tracker prefers the lowest-latency sample, so one slow ack does not skew the display', () => {
    const tracker = new OffsetTracker();
    tracker.add('2026-12-01T09:00:00.050Z', Date.parse('2026-12-01T09:00:00Z'), Date.parse('2026-12-01T09:00:00.100Z'));
    tracker.add('2026-12-01T09:00:20.000Z', Date.parse('2026-12-01T09:00:15Z'), Date.parse('2026-12-01T09:00:17Z'));
    expect(tracker.offset).toBe(0);
  });
});
