import { toggleCapability } from '@/features/exams/manage/ExamFormPage';
import { applyDelta, sortTiles, unattended, type Grid, type Tile } from './model';

function tile(over: Partial<Tile>): Tile {
  return {
    candidateId: 'u', name: 'A', externalId: null, attemptId: 'a', state: 'IN_PROGRESS', band: 'LOW', score: 0,
    lastFlagCode: null, lastFlagAt: null, connected: false, camera: false, screen: false, proctorIds: ['p1'], ...over,
  };
}

const A1 = tile({ attemptId: 'a1' });
const A2 = tile({ attemptId: 'a2', candidateId: 'u2' });
const GRID: Grid = {
  examId: 'e', title: 'T', status: 'OPEN', effectiveCloseAt: '', recommendedPerProctor: 30,
  tiles: [A1, A2],
  staff: [{ userId: 'p1', name: 'P', online: false }],
};

describe('live grid model', () => {
  it('LIV-2: deltas update only the named tile and leave omitted fields unchanged', () => {
    const g = applyDelta(GRID, { type: 'tile', attemptId: 'a1', connected: true, camera: true, screen: null });
    expect(g.tiles[0]).toMatchObject({ connected: true, camera: true, screen: false, state: 'IN_PROGRESS' });
    expect(g.tiles[1]).toBe(A2);
    const flagged = applyDelta(g, { type: 'tile', attemptId: 'a1', band: 'HIGH', lastFlagCode: 'TAB_SWITCH', lastFlagAt: 'x' });
    expect(flagged.tiles[0]).toMatchObject({ band: 'HIGH', lastFlagCode: 'TAB_SWITCH', connected: true });
    expect(applyDelta(GRID, { type: 'tile', attemptId: 'unknown', state: 'SUBMITTED' })).toBe(GRID);
  });

  it('LIV-8: a candidate is unattended while none of their proctors is online', () => {
    expect(unattended(A1, GRID.staff)).toBe(true);
    const online = applyDelta(GRID, { type: 'staff', userId: 'p1', online: true });
    expect(unattended(A1, online.staff)).toBe(false);
    expect(unattended(tile({ proctorIds: [] }), GRID.staff)).toBe(false);
  });

  it('LIV-2: running and risky candidates come first', () => {
    const sorted = sortTiles([
      tile({ candidateId: '1', name: 'Zed', state: 'NOT_STARTED', attemptId: null }),
      tile({ candidateId: '2', name: 'Bea', band: 'LOW' }),
      tile({ candidateId: '3', name: 'Cal', band: 'HIGH' }),
      tile({ candidateId: '4', name: 'Ann', state: 'SUBMITTED' }),
    ]);
    expect(sorted.map((t) => t.name)).toEqual(['Cal', 'Bea', 'Ann', 'Zed']);
  });

  it('EXM-2: live proctoring switches webcam and screen share on, and turning either off turns live off', () => {
    expect(toggleCapability(['LOCKDOWN'], 'LIVE_PROCTORING').sort())
      .toEqual(['LIVE_PROCTORING', 'LOCKDOWN', 'SCREEN_SHARE_REQUIRED', 'WEBCAM_REQUIRED']);
    expect(toggleCapability(['LIVE_PROCTORING', 'WEBCAM_REQUIRED', 'SCREEN_SHARE_REQUIRED'], 'WEBCAM_REQUIRED'))
      .toEqual(['SCREEN_SHARE_REQUIRED']);
  });
});

describe('splitEvenly', () => {
  it('LIV-2: candidates are dealt round-robin so no proctor has more than one extra', async () => {
    const { splitEvenly } = await import('@/features/exams/manage/ExamDetailPage');
    const split = splitEvenly(['p1', 'p2'], ['a', 'b', 'c', 'd', 'e']);
    expect(split).toEqual([{ proctorId: 'p1', candidateIds: ['a', 'c', 'e'] }, { proctorId: 'p2', candidateIds: ['b', 'd'] }]);
  });
});
