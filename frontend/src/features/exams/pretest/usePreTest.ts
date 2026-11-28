import { useQuery } from '@tanstack/react-query';
import { useMe } from '@/features/auth/session';
import { api, ApiError } from '@/lib/api/client';
import type { Me, MyExam, SystemCheckConfig } from '@/lib/api/types';
import { formatWindowTime } from '@/lib/time/format';

/** The pre-test pages in order (references 1-3); the step dots and Back/Continue follow it. */
export const PRE_TEST_STEPS = ['instructions', 'details', 'check'] as const;

export type PreTest =
  | { status: 'loading' }
  | { status: 'error'; message: string }
  | {
      status: 'ready';
      me: Me;
      exam: MyExam;
      config: SystemCheckConfig;
      timing: { durationMinutes: number; window: string };
    };

/** Everything the pre-test pages show: the candidate, their exam entry and the attempt's pre-test config. */
export function usePreTest(attemptId: string): PreTest {
  const me = useMe();
  const exams = useQuery({ queryKey: ['me', 'exams'], queryFn: () => api<MyExam[]>('/api/me/exams') });
  const config = useQuery({
    queryKey: ['system-check', attemptId],
    queryFn: () => api<SystemCheckConfig>(`/api/attempts/${attemptId}/system-check/config`),
  });

  if (me.isPending || exams.isPending || config.isPending) {
    return { status: 'loading' };
  }
  const exam = exams.data?.find((e) => e.attemptId === attemptId);
  if (!me.data || !exam || !config.data) {
    const notFound = (config.error instanceof ApiError && config.error.code === 'NOT_FOUND') || (exams.data && !exam);
    return {
      status: 'error',
      message: notFound ? 'This test is not available to you.' : 'Could not load this test. Reload the page to try again.',
    };
  }
  return {
    status: 'ready',
    me: me.data,
    exam,
    config: config.data,
    timing: {
      durationMinutes: exam.effectiveDurationMinutes,
      window: `You may log in any time between ${formatWindowTime(exam.entryOpensAt)} and ${formatWindowTime(exam.entryClosesAt)}`,
    },
  };
}

/** The exam's free-text instructions as list items: one per line, with any typed numbering or bullet removed. */
export function instructionItems(text: string | null): string[] {
  if (!text) {
    return [];
  }
  return text
    .split(/\r?\n/)
    .map((line) => line.trim().replace(/^(\d+[.)]|[-*•])\s+/, '').trim())
    .filter((line) => line.length > 0);
}
