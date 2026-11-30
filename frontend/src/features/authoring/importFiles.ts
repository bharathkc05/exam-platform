import { ApiError } from '@/lib/api/client';
import { authoringApi } from './api';
import type { Paper, PaperInput, PaperItemInput, QuestionInput } from './model';

/**
 * JSON imports from the Library and Papers pages (PRD QB-5, PAP-1). Formats: docs/schemas/question-bank.schema.json
 * (questions for a new bank), docs/schemas/question-paper.schema.json (a paper whose items reference existing
 * questions) and docs/schemas/paper-import.schema.json (a paper with its questions written inline). Everything goes
 * through the normal APIs, so the server validates exactly as it does for hand-made content.
 */

export const BANK_FORMAT = 'examplatform.bank';
export const PAPER_FORMAT = 'examplatform.paper';

export class ImportProblem extends Error {
  constructor(message: string, readonly details: string[] = []) {
    super(message);
    this.name = 'ImportProblem';
  }
}

type Scoring = Omit<PaperItemInput, 'selection'>;
interface InlineItem extends Partial<Scoring> { question: QuestionInput }
interface ReferenceItem extends Partial<Scoring> { selection: PaperItemInput['selection'] }

interface PaperDocument {
  format?: string;
  version?: number;
  title: string;
  bank?: { name?: string; description?: string | null };
  sections: {
    title: string;
    instructions?: string | null;
    durationSeconds?: number | null;
    shuffleItems?: boolean;
    items: (InlineItem | ReferenceItem)[];
  }[];
}

export async function readJsonFile(file: File): Promise<unknown> {
  try {
    return JSON.parse(await file.text()) as unknown;
  } catch {
    throw new ImportProblem('This file is not valid JSON.');
  }
}

function isObject(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

/** A bank document: `{format: "examplatform.bank", version: 1, bank: {name}, questions: [...]}`. */
export function asBankDocument(value: unknown): { name: string; description: string | null; count: number; doc: unknown } {
  if (!isObject(value) || value.format !== BANK_FORMAT || value.version !== 1 || !Array.isArray(value.questions)) {
    throw new ImportProblem(`Expected a question bank file ("format": "${BANK_FORMAT}", "version": 1, "questions": [...]).`);
  }
  const bank = isObject(value.bank) ? value.bank : {};
  const name = typeof bank.name === 'string' && bank.name.trim() ? bank.name.trim() : 'Imported bank';
  return { name, description: typeof bank.description === 'string' ? bank.description : null, count: value.questions.length, doc: value };
}

/** Plan for a paper file: the inline questions to import (in order) and how to build the paper from their new IDs. */
export interface PaperPlan {
  title: string;
  bankName: string;
  bankDescription: string | null;
  questions: QuestionInput[];
  /** Where each inline question sits, for readable error messages. */
  positions: string[];
  sectionCount: number;
  itemCount: number;
  build: (questionIds: string[]) => PaperInput;
}

export function planPaperImport(value: unknown): PaperPlan {
  if (!isObject(value) || typeof value.title !== 'string' || !Array.isArray(value.sections)) {
    throw new ImportProblem('Expected a paper file with "title" and "sections".');
  }
  if (value.format !== undefined && (value.format !== PAPER_FORMAT || value.version !== 1)) {
    throw new ImportProblem(`Unknown paper format; expected "format": "${PAPER_FORMAT}", "version": 1.`);
  }
  const doc = value as unknown as PaperDocument;
  const questions: QuestionInput[] = [];
  const positions: string[] = [];
  let itemCount = 0;
  doc.sections.forEach((section, s) => {
    if (!isObject(section) || !Array.isArray(section.items)) {
      throw new ImportProblem(`Section ${s + 1} needs an "items" list.`);
    }
    section.items.forEach((item, i) => {
      itemCount += 1;
      if (isObject(item) && 'question' in item && isObject(item.question)) {
        questions.push(item.question as unknown as QuestionInput); // shape checked by the server on import
        positions.push(`Section ${s + 1} (“${section.title}”), item ${i + 1}`);
      } else if (!(isObject(item) && 'selection' in item && isObject(item.selection))) {
        throw new ImportProblem(`Section ${s + 1}, item ${i + 1} needs either "question" or "selection".`);
      }
    });
  });
  const build = (questionIds: string[]): PaperInput => {
    let next = 0;
    return {
      title: doc.title,
      sections: doc.sections.map((section) => ({
        title: section.title,
        instructions: section.instructions ?? null,
        durationSeconds: section.durationSeconds ?? null,
        shuffleItems: section.shuffleItems ?? false,
        items: section.items.map((item): PaperItemInput => {
          const inline = 'question' in item;
          const selection: PaperItemInput['selection'] = inline
            ? { kind: 'FIXED', questionId: questionIds[next++] ?? '' }
            : item.selection;
          return {
            selection,
            marks: item.marks ?? (inline ? item.question.defaultMarks : 1),
            negativeMarks: item.negativeMarks ?? 0,
            multiPolicy: item.multiPolicy ?? null,
            shuffleOptions: item.shuffleOptions ?? true,
          };
        }),
      })),
    };
  };
  return {
    title: doc.title,
    bankName: doc.bank?.name?.trim() || `${doc.title} — questions`,
    bankDescription: doc.bank?.description ?? null,
    questions,
    positions,
    sectionCount: doc.sections.length,
    itemCount,
    build,
  };
}

/** Turns a VALIDATION_FAILED import error (`questions[3].payload...`) into "Section 2 (…), item 1: …" lines. */
function explain(error: unknown, positions: string[] | null): ImportProblem {
  if (error instanceof ApiError) {
    const details = error.errors.map((e) => {
      const match = positions ? /^questions\[(\d+)]\.?(.*)$/.exec(e.field) : null;
      const where = match ? positions?.[Number(match[1])] : null;
      return where ? `${where}: ${e.message}` : `${e.field}: ${e.message}`;
    });
    return new ImportProblem(error.message, details);
  }
  return error instanceof ImportProblem ? error : new ImportProblem('The import failed. Check your connection and try again.');
}

/** Creates a bank named from the file and imports (optionally publishes) its questions. */
export async function importBankFile(value: unknown, publish: boolean): Promise<{ bankId: string; imported: number }> {
  const parsed = asBankDocument(value);
  const bank = await authoringApi.createBank({ name: parsed.name.slice(0, 200), description: parsed.description });
  try {
    const result = await authoringApi.importBank(bank.id, parsed.doc, publish);
    return { bankId: bank.id, imported: result.imported };
  } catch (error) {
    await authoringApi.deleteBank(bank.id).catch(() => undefined); // nothing was imported: do not leave an empty bank
    throw explain(error, null);
  }
}

/**
 * Imports a paper file: inline questions go into a new bank (published, so the paper can use them), then the paper is
 * created with FIXED items for them. If the paper is rejected, the new bank and its questions are removed again.
 */
export async function importPaperFile(value: unknown): Promise<{ paper: Paper; bankId: string | null; questions: number }> {
  const plan = planPaperImport(value);
  let bankId: string | null = null;
  let ids: string[] = [];
  if (plan.questions.length > 0) {
    const bank = await authoringApi.createBank({ name: plan.bankName.slice(0, 200), description: plan.bankDescription });
    bankId = bank.id;
    try {
      ids = (await authoringApi.importBank(bank.id, { format: BANK_FORMAT, version: 1, questions: plan.questions }, true)).questionIds;
    } catch (error) {
      await authoringApi.deleteBank(bank.id).catch(() => undefined);
      throw explain(error, plan.positions);
    }
  }
  try {
    const paper = await authoringApi.createPaper(plan.build(ids));
    return { paper, bankId, questions: ids.length };
  } catch (error) {
    if (bankId) {
      await authoringApi.deleteBank(bankId).catch(() => undefined); // unused by any paper, so the delete succeeds
    }
    throw explain(error, null);
  }
}

// Written like the file a person would author (option ids omitted), so it is typed by inference, not as QuestionInput.
const SAMPLE_QUESTIONS = [
  { stem: 'Which data structure can erase from its beginning or its end in O(1) time?', difficulty: 'EASY', tags: ['ds'], defaultMarks: 1,
    payload: { kind: 'MCQ', mode: 'SINGLE', options: [
      { text: 'vector', correct: false }, { text: 'deque', correct: true }, { text: 'stack', correct: false }, { text: 'segment tree', correct: false }] } },
  { stem: 'Which of these are stable sorting algorithms?', difficulty: 'MEDIUM', tags: ['sorting'], defaultMarks: 2,
    payload: { kind: 'MCQ', mode: 'MULTI', options: [
      { text: 'Merge sort', correct: true }, { text: 'Insertion sort', correct: true }, { text: 'Quick sort', correct: false }, { text: 'Heap sort', correct: false }] } },
  { stem: 'A binary heap is always a complete binary tree.', difficulty: 'EASY', tags: ['heap'], defaultMarks: 1,
    payload: { kind: 'TRUE_FALSE', correct: true } },
  { stem: 'The time complexity of binary search is O(____).', difficulty: 'EASY', tags: ['searching'], defaultMarks: 1,
    payload: { kind: 'FILL_BLANK', blanks: [{ accepted: ['log n', 'logn', 'log(n)'], mode: 'CASE_INSENSITIVE', trimWhitespace: true, collapseWhitespace: true }] } },
];

/** Starting points offered as downloads next to the import buttons. */
export const BANK_TEMPLATE = { format: BANK_FORMAT, version: 1, bank: { name: 'Data Structures', description: 'Example bank' }, questions: SAMPLE_QUESTIONS };

export const PAPER_TEMPLATE = {
  format: PAPER_FORMAT,
  version: 1,
  title: 'Sample paper',
  sections: [
    { title: 'Section 1: Basics', instructions: 'Answer all questions.', durationSeconds: null, shuffleItems: false,
      items: [{ question: SAMPLE_QUESTIONS[0], marks: 1 }, { question: SAMPLE_QUESTIONS[2], marks: 1 }] },
    { title: 'Section 2: Applied', instructions: 'Wrong answers cost 0.5 marks.', durationSeconds: 900, shuffleItems: true,
      items: [{ question: SAMPLE_QUESTIONS[1], marks: 2, negativeMarks: 0.5, multiPolicy: 'PARTIAL' },
        { question: SAMPLE_QUESTIONS[3], marks: 1, negativeMarks: 0.5 }] },
  ],
};
