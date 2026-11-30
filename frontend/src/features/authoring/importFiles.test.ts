import { asBankDocument, BANK_TEMPLATE, ImportProblem, PAPER_TEMPLATE, planPaperImport } from './importFiles';

describe('JSON imports', () => {
  it('PAP-1 / QB-5: a paper file with inline questions becomes a bank import plus FIXED items in the same order', () => {
    const plan = planPaperImport(PAPER_TEMPLATE);
    expect(plan.sectionCount).toBe(2);
    expect(plan.itemCount).toBe(4);
    expect(plan.questions.map((q) => q.payload.kind)).toEqual(['MCQ', 'TRUE_FALSE', 'MCQ', 'FILL_BLANK']);
    expect(plan.bankName).toBe('Sample paper — questions');

    const paper = plan.build(['q1', 'q2', 'q3', 'q4']);
    expect(paper.sections[0]?.items.map((i) => i.selection)).toEqual([
      { kind: 'FIXED', questionId: 'q1' }, { kind: 'FIXED', questionId: 'q2' }]);
    expect(paper.sections[1]).toMatchObject({ durationSeconds: 900, shuffleItems: true });
    expect(paper.sections[1]?.items[0]).toMatchObject({ selection: { questionId: 'q3' }, marks: 2, negativeMarks: 0.5, multiPolicy: 'PARTIAL' });
    expect(paper.sections[1]?.items[1]).toMatchObject({ marks: 1, negativeMarks: 0.5, multiPolicy: null, shuffleOptions: true });
  });

  it('PAP-2: items may reference existing questions or pools instead; marks default to the question\'s', () => {
    const plan = planPaperImport({ title: 'Ref', sections: [{ title: 'S', items: [
      { selection: { kind: 'POOL', bankId: 'b1', tagsAll: [], difficulty: null, count: 3 }, marks: 2 },
      { question: { stem: 'x', difficulty: 'EASY', tags: [], defaultMarks: 5, payload: { kind: 'TRUE_FALSE', correct: true } } }] }] });
    const paper = plan.build(['new']);
    expect(paper.sections[0]?.items[0]?.selection).toMatchObject({ kind: 'POOL', count: 3 });
    expect(paper.sections[0]?.items[1]).toMatchObject({ selection: { questionId: 'new' }, marks: 5 });
    expect(plan.positions).toEqual(['Section 1 (“S”), item 2']);
  });

  it('QB-5: wrong files are explained instead of sent', () => {
    expect(() => planPaperImport({ sections: [] })).toThrow(ImportProblem);
    expect(() => planPaperImport({ format: 'other', version: 1, title: 't', sections: [] })).toThrow(/Unknown paper format/);
    expect(() => planPaperImport({ title: 't', sections: [{ title: 'S', items: [{ marks: 1 }] }] })).toThrow(/needs either/);
    expect(asBankDocument(BANK_TEMPLATE)).toMatchObject({ name: 'Data Structures', count: 4 });
    expect(() => asBankDocument({ questions: [] })).toThrow(/question bank file/);
  });
});
