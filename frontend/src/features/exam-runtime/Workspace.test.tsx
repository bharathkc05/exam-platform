import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { AttemptState, Section } from '@/lib/api/types';
import { formatCountdown } from '@/lib/time/serverClock';
import { QuestionRail, SectionOverview } from './Workspace';
import { useRuntime } from './runtimeStore';

const SECTION: Section = {
  ordinal: 1, title: 'Aptitude', instructions: null, readOnly: false, sectionDeadline: null,
  items: [
    { itemKey: 'k1', type: 'MCQ_SINGLE', stem: 'Which structure erases at both ends in O(1)?\nDetails', options: [], blankCount: 0, marks: 1, negativeMarks: 0 },
    { itemKey: 'k2', type: 'TRUE_FALSE', stem: 'A heap is sorted.', options: [], blankCount: 0, marks: 1, negativeMarks: 0 },
    { itemKey: 'k3', type: 'FILL_BLANK', stem: 'Fill it', options: [], blankCount: 1, marks: 1, negativeMarks: 0 },
  ],
};

const ATTEMPT = {
  attemptId: 'a1', examTitle: 'Fresher hiring test', currentSection: 1,
  sections: [
    { ordinal: 1, title: 'Aptitude', durationSeconds: null, itemCount: 3, status: 'CURRENT' },
    { ordinal: 2, title: 'Reasoning', durationSeconds: 600, itemCount: 5, status: 'UPCOMING' },
  ],
} as unknown as AttemptState;

describe('exam workspace', () => {
  beforeEach(() => {
    useRuntime.getState().reset();
    useRuntime.getState().set({
      attempt: ATTEMPT, section: SECTION, phase: 'running',
      answers: { k2: { kind: 'TRUE_FALSE', value: true } }, visited: { k1: true, k2: true },
    });
  });

  it('ATT-7 / reference 4: the current section lists its questions with type and Solve; later sections stay closed', async () => {
    const onSolve = vi.fn();
    const user = userEvent.setup();
    render(<SectionOverview onSolve={onSolve} onNextSection={vi.fn()} />);

    expect(screen.getByText('1. Which structure erases at both ends in O(1)?')).toBeTruthy();
    expect(screen.getByText('Multiple Choice')).toBeTruthy();
    expect(screen.getByText('True or False')).toBeTruthy();
    expect(screen.getByRole('img', { name: 'Answered' })).toBeTruthy();
    expect(screen.getByRole('button', { name: /Reasoning/ }).hasAttribute('disabled')).toBe(true);

    await user.click(screen.getByRole('button', { name: 'Solve question 2' }));
    expect(onSolve).toHaveBeenCalledWith(1);

    await user.click(screen.getByRole('button', { name: 'Mark for review: question 3' }));
    expect(useRuntime.getState().marked).toEqual({ k3: true });
  });

  it('ATT-7 / reference 5: the rail shows answered, visited, not visited and marked, and jumps between questions', async () => {
    useRuntime.getState().set({ currentIndex: 0, marked: { k3: true } });
    const onList = vi.fn();
    const user = userEvent.setup();
    render(<QuestionRail onList={onList} />);

    expect(screen.getByText('S1')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Question 1, visited' }).getAttribute('aria-current')).toBe('step');
    expect(screen.getByRole('button', { name: 'Question 2, answered' })).toBeTruthy();
    await user.click(screen.getByRole('button', { name: 'Question 3, not visited, marked for review' }));
    expect(useRuntime.getState().currentIndex).toBe(2);

    await user.click(screen.getByRole('button', { name: 'Back to the question list' }));
    expect(onList).toHaveBeenCalled();
  });

  it('ATT-4: the timer pill reads like the reference', () => {
    expect(formatCountdown(3_593_000)).toBe('59 min 53 sec');
    expect(formatCountdown(3_909_000)).toBe('1 hr 05 min 09 sec');
    expect(formatCountdown(-5)).toBe('0 min 00 sec');
  });
});
