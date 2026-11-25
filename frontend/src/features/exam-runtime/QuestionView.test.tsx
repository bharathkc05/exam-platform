import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { Item } from '@/lib/api/types';
import { QuestionView } from './QuestionView';

const mcq: Item = {
  itemKey: 'k-0',
  type: 'MCQ_MULTI',
  stem: 'Pick primes',
  options: [
    { id: 'x7q', text: 'Two' },
    { id: 'p2m', text: 'Four' },
  ],
  blankCount: 0,
  marks: 2,
  negativeMarks: 0,
};

describe('QuestionView', () => {
  it('SPT-3 / ACC-3: the whole option row selects, by mouse or keyboard, sending opaque option IDs', async () => {
    const onAnswer = vi.fn();
    const user = userEvent.setup();
    render(<QuestionView item={mcq} number={1} payload={{ kind: 'CHOICE', optionIds: ['x7q'] }} readOnly={false} onAnswer={onAnswer} />);

    await user.click(screen.getByText('Four'));
    expect(onAnswer).toHaveBeenLastCalledWith({ kind: 'CHOICE', optionIds: ['x7q', 'p2m'] });

    screen.getByRole('checkbox', { name: 'Two' }).focus();
    await user.keyboard(' ');
    expect(onAnswer).toHaveBeenLastCalledWith({ kind: 'CHOICE', optionIds: [] });
  });

  it('SAV-7: fill-in-the-blank sends one value per blank and limits each to 500 characters', async () => {
    const onAnswer = vi.fn();
    const user = userEvent.setup();
    render(<QuestionView item={{ ...mcq, type: 'FILL_BLANK', options: [], blankCount: 2 }} number={2} payload={undefined}
      readOnly={false} onAnswer={onAnswer} />);

    await user.type(screen.getByLabelText('Blank 2'), 'x');
    expect(onAnswer).toHaveBeenLastCalledWith({ kind: 'FILL_BLANK', blanks: ['', 'x'] });
    expect(screen.getByLabelText('Blank 1')).toHaveProperty('maxLength', 500);
  });

  it('ATT-3: a locked section is read-only', () => {
    render(<QuestionView item={mcq} number={1} payload={undefined} readOnly onAnswer={vi.fn()} />);
    expect(screen.getByRole('checkbox', { name: 'Two' }).matches(':disabled')).toBe(true);
  });
});
