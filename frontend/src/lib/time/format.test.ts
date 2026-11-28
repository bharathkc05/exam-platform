import { formatWindowTime } from './format';

describe('formatWindowTime', () => {
  it('SYS-4: shows the window like the references, with the zone and its numeric offset', () => {
    expect(formatWindowTime('2026-11-17T12:00:00Z', 'Asia/Kolkata')).toBe('17 Nov 2026, 5:30 PM IST(+05:30)');
    expect(formatWindowTime('2026-11-17T12:00:00Z', 'UTC')).toBe('17 Nov 2026, 12:00 PM GMT(+00:00)');
    expect(formatWindowTime('2026-11-17T12:00:00Z', 'America/New_York')).toMatch(/^17 Nov 2026, 7:00 AM .+\(-05:00\)$/);
  });
});
