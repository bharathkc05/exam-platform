import { bucketOf } from '@/features/exams/manage/ExamsListPage';
import type { ExamView } from '@/features/exams/manage/api';
import { dayKey, groupByDay } from './DateGroups';

const NOW = new Date(2026, 10, 30, 15, 0); // 30 Nov 2026, 15:00 local
const at = (d: number, h = 10) => new Date(2026, 10, d, h, 0).toISOString();

describe('date grouping', () => {
  it('QB-8 / PAP-5: items group by local day, newest first, with Today / Yesterday labels', () => {
    const groups = groupByDay([{ t: at(28) }, { t: at(30, 9) }, { t: at(30, 18) }, { t: at(29) }], (i) => i.t, NOW);
    expect(groups.map((g) => g.key)).toEqual(['2026-11-30', '2026-11-29', '2026-11-28']);
    expect(groups[0]?.label).toMatch(/^Today/);
    expect(groups[0]?.items).toHaveLength(2);
    expect(groups[1]?.label).toMatch(/^Yesterday/);
    expect(dayKey(at(1))).toBe('2026-11-01');
  });

  it('§7.2: running and today\'s exams go first, then upcoming and past days; archived last', () => {
    const exam = (over: Partial<ExamView>) => ({ status: 'SCHEDULED', entryOpensAt: at(30), ...over }) as ExamView;
    expect(bucketOf(exam({}), NOW)).toBe('today');
    expect(bucketOf(exam({ status: 'OPEN', entryOpensAt: at(29) }), NOW)).toBe('today');
    expect(bucketOf(exam({ entryOpensAt: new Date(2026, 11, 2).toISOString() }), NOW)).toBe('upcoming');
    expect(bucketOf(exam({ status: 'CLOSED', entryOpensAt: at(27) }), NOW)).toBe('past');
    expect(bucketOf(exam({ status: 'ARCHIVED', entryOpensAt: at(30) }), NOW)).toBe('archived');
  });
});
