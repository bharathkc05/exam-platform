import type { CheckStep } from '@/lib/api/types';
import { buildRows, firstOpen, frameQuality, isUnlocked, rowStatus, type Row, type Status } from './rows';

const ALL: CheckStep[] = ['BROWSER', 'NETWORK', 'CLOCK', 'DISPLAYS', 'WEBCAM', 'SCREEN_SHARE', 'CONSENT', 'BASELINE', 'FULLSCREEN'];

function statuses(map: Partial<Record<CheckStep, Status>>) {
  return (step: CheckStep): Status => map[step] ?? 'idle';
}

function pixels(rgb: (i: number) => [number, number, number], count = 400): Uint8ClampedArray {
  const data = new Uint8ClampedArray(count * 4);
  for (let i = 0; i < count; i++) {
    const [r, g, b] = rgb(i);
    data.set([r, g, b, 255], i * 4);
  }
  return data;
}

describe('system check rows', () => {
  it('§5.6 / PRV-1: one row per required check, notice before camera, the baseline photo inside the webcam row', () => {
    const rows = buildRows(ALL);
    expect(rows.map((r) => r.id)).toEqual(['BROWSER', 'NETWORK', 'CLOCK', 'DISPLAYS', 'CONSENT', 'WEBCAM', 'SCREEN_SHARE', 'FULLSCREEN']);
    expect(rows.find((r) => r.id === 'WEBCAM')?.steps).toEqual(['WEBCAM', 'BASELINE']);
    expect(buildRows(['BROWSER', 'FULLSCREEN']).map((r) => r.id)).toEqual(['BROWSER', 'FULLSCREEN']);
    expect(rows.filter((r) => r.automatic).map((r) => r.id)).toEqual(['BROWSER', 'NETWORK', 'CLOCK']);
  });

  it('§5.6: rows unlock in order, and the next row to open is the first one not passed', () => {
    const rows = buildRows(ALL);
    const done = statuses({ BROWSER: 'pass', NETWORK: 'pass', CLOCK: 'pass', DISPLAYS: 'pass', CONSENT: 'pass', WEBCAM: 'pass' });
    expect(firstOpen(rows, done)).toBe('WEBCAM'); // the baseline photo is still missing
    expect(rowStatus((rows[5] as Row), done)).toBe('idle');
    expect(isUnlocked(rows, 5, done)).toBe(true);
    expect(isUnlocked(rows, 6, done)).toBe(false);
    expect(rowStatus((rows[5] as Row), statuses({ WEBCAM: 'pass', BASELINE: 'fail' }))).toBe('fail');
    expect(firstOpen(rows, () => 'pass')).toBeNull();
  });

  it('§5.6 step 8: black, blown-out and blank frames are rejected; a normal image passes', () => {
    expect(frameQuality(pixels(() => [3, 3, 3])).reason).toMatch(/too dark/);
    expect(frameQuality(pixels(() => [252, 252, 252])).reason).toMatch(/too bright/);
    expect(frameQuality(pixels(() => [120, 120, 120])).reason).toMatch(/blank/);
    expect(frameQuality(pixels((i) => (i % 2 ? [40, 60, 80] : [180, 160, 140]))).ok).toBe(true);
    expect(frameQuality(new Uint8ClampedArray()).ok).toBe(false);
  });
});
