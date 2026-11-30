/**
 * Authoring wire types (ARCHITECTURE §6.2 assessment) and the question editor's form model. The examiner sees answer
 * keys here; none of this is ever shown to candidates (PRD QB-6).
 */

export type Difficulty = 'EASY' | 'MEDIUM' | 'HARD';
export type QuestionStatus = 'DRAFT' | 'PUBLISHED' | 'ARCHIVED';
export type QuestionType = 'MCQ_SINGLE' | 'MCQ_MULTI' | 'TRUE_FALSE' | 'FILL_BLANK';
export type MatchMode = 'EXACT' | 'CASE_INSENSITIVE' | 'REGEX';
export type MultiPolicy = 'ALL_OR_NOTHING' | 'PARTIAL';

export interface Bank {
  id: string;
  name: string;
  description: string | null;
  ownerId: string;
  createdAt: string;
  /** PRD QB-8: set when archived (hidden from the library and pickers). */
  archivedAt?: string | null;
}

export type Payload =
  | { kind: 'MCQ'; mode: 'SINGLE' | 'MULTI'; options: { id: string | null; text: string; correct: boolean }[] }
  | { kind: 'TRUE_FALSE'; correct: boolean }
  | {
      kind: 'FILL_BLANK';
      blanks: { accepted: string[]; mode: MatchMode; trimWhitespace: boolean; collapseWhitespace: boolean }[];
    };

export interface QuestionInput {
  stem: string;
  difficulty: Difficulty;
  tags: string[];
  defaultMarks: number;
  payload: Payload;
}

export interface Question extends QuestionInput {
  id: string;
  lineageId: string;
  versionNo: number;
  bankId: string;
  type: QuestionType;
  status: QuestionStatus;
  current: boolean;
  createdAt: string;
  publishedAt: string | null;
}

export interface QuestionSummary {
  id: string;
  lineageId: string;
  versionNo: number;
  type: QuestionType;
  status: QuestionStatus;
  current: boolean;
  stemPreview: string;
  difficulty: Difficulty;
  tags: string[];
  createdAt: string;
}

export interface Page<T> {
  items: T[];
  nextCursor: string | null;
}

export interface Preview {
  view: { questionVersionId: string; type: QuestionType; stem: string; options: { id: string; text: string }[]; blankCount: number };
  optionOrder: string[];
  seed: number;
}

export type Selection =
  | { kind: 'FIXED'; questionId: string }
  | { kind: 'POOL'; bankId: string; tagsAll: string[]; difficulty: Difficulty | null; count: number };

export interface PaperItemInput {
  selection: Selection;
  marks: number;
  negativeMarks: number;
  multiPolicy: MultiPolicy | null;
  shuffleOptions: boolean;
}

export interface PaperSectionInput {
  title: string;
  instructions: string | null;
  durationSeconds: number | null;
  shuffleItems: boolean;
  items: PaperItemInput[];
}

export interface PaperInput {
  title: string;
  sections: PaperSectionInput[];
}

export interface Paper {
  id: string;
  title: string;
  ownerId: string;
  status: 'DRAFT' | 'FROZEN';
  itemCount: number;
  totalMarks: number;
  createdAt: string;
  /** PRD PAP-5: set when archived (hidden from the list and the exam form). */
  archivedAt?: string | null;
  sections: (PaperSectionInput & { id: string; ordinal: number; items: (PaperItemInput & { id: string; ordinal: number })[] })[];
}

export interface PaperValidation {
  problems: { sectionOrdinal: number | null; itemOrdinal: number | null; message: string }[];
}

export const TYPE_LABELS: Record<QuestionType, string> = {
  MCQ_SINGLE: 'Multiple choice (one answer)',
  MCQ_MULTI: 'Multiple choice (several answers)',
  TRUE_FALSE: 'True / false',
  FILL_BLANK: 'Fill in the blanks',
};

export const SHORT_TYPE: Record<QuestionType, string> = {
  MCQ_SINGLE: 'MCQ',
  MCQ_MULTI: 'Multi-select',
  TRUE_FALSE: 'True/False',
  FILL_BLANK: 'Fill blanks',
};

/** The question type a payload represents. */
export function typeOf(payload: Payload): QuestionType {
  switch (payload.kind) {
    case 'MCQ':
      return payload.mode === 'SINGLE' ? 'MCQ_SINGLE' : 'MCQ_MULTI';
    case 'TRUE_FALSE':
      return 'TRUE_FALSE';
    case 'FILL_BLANK':
      return 'FILL_BLANK';
  }
}

/** A fresh payload for a type; switching between the two MCQ modes keeps the options. */
export function emptyPayload(type: QuestionType, previous?: Payload): Payload {
  switch (type) {
    case 'MCQ_SINGLE':
    case 'MCQ_MULTI': {
      const mode = type === 'MCQ_SINGLE' ? 'SINGLE' : 'MULTI';
      if (previous?.kind === 'MCQ') {
        const options = mode === 'SINGLE' ? keepFirstCorrect(previous.options) : previous.options;
        return { kind: 'MCQ', mode, options };
      }
      return {
        kind: 'MCQ',
        mode,
        options: [
          { id: null, text: '', correct: true },
          { id: null, text: '', correct: false },
          { id: null, text: '', correct: false },
          { id: null, text: '', correct: false },
        ],
      };
    }
    case 'TRUE_FALSE':
      return { kind: 'TRUE_FALSE', correct: true };
    case 'FILL_BLANK':
      return { kind: 'FILL_BLANK', blanks: [{ accepted: [], mode: 'CASE_INSENSITIVE', trimWhitespace: true, collapseWhitespace: true }] };
  }
}

function keepFirstCorrect(options: { id: string | null; text: string; correct: boolean }[]) {
  let seen = false;
  return options.map((o) => {
    const correct = o.correct && !seen;
    seen ||= o.correct;
    return { ...o, correct };
  });
}

export function emptyQuestion(): QuestionInput {
  return { stem: '', difficulty: 'MEDIUM', tags: [], defaultMarks: 1, payload: emptyPayload('MCQ_SINGLE') };
}

export function toInput(q: Question): QuestionInput {
  return { stem: q.stem, difficulty: q.difficulty, tags: q.tags, defaultMarks: Number(q.defaultMarks), payload: q.payload };
}

/**
 * Quick client-side checks for immediate feedback (the server's validators are authoritative, PRD QB-3).
 * @return problems keyed like the server's field paths
 */
export function localProblems(input: QuestionInput): { field: string; message: string }[] {
  const problems: { field: string; message: string }[] = [];
  if (!input.stem.trim()) {
    problems.push({ field: 'stem', message: 'Write the question text.' });
  }
  if (!(input.defaultMarks > 0)) {
    problems.push({ field: 'defaultMarks', message: 'Marks must be greater than 0.' });
  }
  const p = input.payload;
  if (p.kind === 'MCQ') {
    if (p.options.length < 2) {
      problems.push({ field: 'payload.options', message: 'Add at least two options.' });
    }
    p.options.forEach((o, i) => {
      if (!o.text.trim()) {
        problems.push({ field: `payload.options[${i}].text`, message: `Option ${i + 1} is empty.` });
      }
    });
    const correct = p.options.filter((o) => o.correct).length;
    if (correct === 0) {
      problems.push({ field: 'payload.options', message: 'Mark the correct answer.' });
    } else if (p.mode === 'SINGLE' && correct > 1) {
      problems.push({ field: 'payload.options', message: 'A single-answer question has exactly one correct option.' });
    }
  }
  if (p.kind === 'FILL_BLANK') {
    p.blanks.forEach((b, i) => {
      if (b.accepted.filter((a) => a.trim()).length === 0) {
        problems.push({ field: `payload.blanks[${i}].accepted`, message: `Blank ${i + 1} needs at least one accepted answer.` });
      }
    });
  }
  return problems;
}

/** Parses a tag input ("java, arrays  loops") into normalized tags. */
export function parseTags(raw: string): string[] {
  return [...new Set(raw.split(/[,\s]+/).map((t) => t.trim().toLowerCase()).filter(Boolean))];
}

export function emptyPaper(): PaperInput {
  return { title: '', sections: [emptySection(1)] };
}

export function emptySection(n: number): PaperSectionInput {
  return { title: `Section ${n}`, instructions: null, durationSeconds: null, shuffleItems: true, items: [] };
}

export function paperToInput(paper: Paper): PaperInput {
  return {
    title: paper.title,
    sections: paper.sections.map((s) => ({
      title: s.title,
      instructions: s.instructions,
      durationSeconds: s.durationSeconds,
      shuffleItems: s.shuffleItems,
      items: s.items.map((i) => ({
        selection: i.selection,
        marks: Number(i.marks),
        negativeMarks: Number(i.negativeMarks),
        multiPolicy: i.multiPolicy,
        shuffleOptions: i.shuffleOptions,
      })),
    })),
  };
}

/** Questions an item contributes (a pool draws `count`). */
export function itemQuestionCount(item: PaperItemInput): number {
  return item.selection.kind === 'POOL' ? item.selection.count : 1;
}

/** Total marks of the paper as the candidate will see them (PRD PAP-3). */
export function paperTotals(paper: PaperInput): { questions: number; marks: number } {
  let questions = 0;
  let marks = 0;
  for (const section of paper.sections) {
    for (const item of section.items) {
      const n = itemQuestionCount(item);
      questions += n;
      marks += n * (Number(item.marks) || 0);
    }
  }
  return { questions, marks: Math.round(marks * 100) / 100 };
}
