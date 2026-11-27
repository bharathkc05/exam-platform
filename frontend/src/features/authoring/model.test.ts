import { emptyPayload, emptyQuestion, localProblems, paperTotals, parseTags, typeOf, type Payload } from './model';

describe('authoring model', () => {
  it('QB-2: switching between the MCQ modes keeps the options, and single-answer keeps only one correct', () => {
    const multi: Payload = {
      kind: 'MCQ',
      mode: 'MULTI',
      options: [
        { id: 'a', text: 'A', correct: true },
        { id: 'b', text: 'B', correct: true },
        { id: 'c', text: 'C', correct: false },
      ],
    };
    const single = emptyPayload('MCQ_SINGLE', multi);
    expect(typeOf(single)).toBe('MCQ_SINGLE');
    expect(single.kind === 'MCQ' && single.options.map((o) => [o.id, o.correct])).toEqual([['a', true], ['b', false], ['c', false]]);
    expect(typeOf(emptyPayload('TRUE_FALSE', multi))).toBe('TRUE_FALSE');
    expect(emptyPayload('FILL_BLANK')).toMatchObject({ kind: 'FILL_BLANK', blanks: [{ mode: 'CASE_INSENSITIVE' }] });
  });

  it('QB-3: local checks catch empty text, missing or extra correct answers, and blanks without answers', () => {
    const q = emptyQuestion();
    expect(localProblems(q).map((p) => p.field)).toEqual(expect.arrayContaining(['stem', 'payload.options[0].text']));

    const twoCorrect = { ...q, stem: 'Q', payload: { kind: 'MCQ' as const, mode: 'SINGLE' as const, options: [
      { id: null, text: 'a', correct: true }, { id: null, text: 'b', correct: true }] } };
    expect(localProblems(twoCorrect)).toEqual([{ field: 'payload.options', message: expect.stringContaining('exactly one') }]);

    const fib = { ...q, stem: 'Q', payload: { kind: 'FILL_BLANK' as const, blanks: [
      { accepted: [' '], mode: 'EXACT' as const, trimWhitespace: true, collapseWhitespace: true }] } };
    expect(localProblems(fib).map((p) => p.field)).toEqual(['payload.blanks[0].accepted']);

    const ok = { ...q, stem: 'Q', payload: { kind: 'TRUE_FALSE' as const, correct: false } };
    expect(localProblems(ok)).toEqual([]);
  });

  it('tags are lower-cased, split on commas or spaces, and de-duplicated', () => {
    expect(parseTags('Java, arrays  loops,java')).toEqual(['java', 'arrays', 'loops']);
    expect(parseTags('  ')).toEqual([]);
  });

  it('PAP-3: totals count a pool by how many questions it draws', () => {
    expect(paperTotals({
      title: 'P',
      sections: [{ title: 'S', instructions: null, durationSeconds: null, shuffleItems: true, items: [
        { selection: { kind: 'FIXED', questionId: 'q' }, marks: 1, negativeMarks: 0, multiPolicy: null, shuffleOptions: true },
        { selection: { kind: 'POOL', bankId: 'b', tagsAll: [], difficulty: null, count: 3 }, marks: 2, negativeMarks: 0,
          multiPolicy: null, shuffleOptions: true },
      ] }],
    })).toEqual({ questions: 4, marks: 7 });
  });
});
