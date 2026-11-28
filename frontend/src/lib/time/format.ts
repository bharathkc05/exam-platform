/**
 * Exam window times as the references show them: "17 Nov 2026, 5:30 PM IST(+05:30)". The zone is the viewer's own
 * (or the one given, for tests); the numeric offset is always shown so the time is unambiguous.
 */
export function formatWindowTime(iso: string, timeZone?: string): string {
  const date = new Date(iso);
  const day = new Intl.DateTimeFormat('en-GB', { day: 'numeric', month: 'short', year: 'numeric', timeZone }).format(date);
  const time = new Intl.DateTimeFormat('en-US', { hour: 'numeric', minute: '2-digit', hour12: true, timeZone }).format(date);
  const offset = offsetOf(date, timeZone);
  const name = new Intl.DateTimeFormat('en-IN', { timeZoneName: 'short', timeZone })
    .formatToParts(date).find((p) => p.type === 'timeZoneName')?.value ?? '';
  const abbreviation = /^(GMT|UTC)/.test(name) ? 'GMT' : name;
  return `${day}, ${time} ${abbreviation}(${offset})`;
}

/** "+05:30" style offset of the zone at that instant. */
function offsetOf(date: Date, timeZone?: string): string {
  const parts = new Intl.DateTimeFormat('en-US', {
    timeZone, hourCycle: 'h23', year: 'numeric', month: 'numeric', day: 'numeric', hour: 'numeric', minute: 'numeric',
    second: 'numeric',
  }).formatToParts(date);
  const get = (type: string) => Number(parts.find((p) => p.type === type)?.value ?? 0);
  const asUtc = Date.UTC(get('year'), get('month') - 1, get('day'), get('hour'), get('minute'), get('second'));
  const minutes = Math.round((asUtc - Math.floor(date.getTime() / 1000) * 1000) / 60_000);
  const sign = minutes < 0 ? '-' : '+';
  const abs = Math.abs(minutes);
  return `${sign}${String(Math.floor(abs / 60)).padStart(2, '0')}:${String(abs % 60).padStart(2, '0')}`;
}
