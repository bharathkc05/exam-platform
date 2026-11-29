/** Wire types of the delivery API (ARCHITECTURE §6.2). They mirror `AttemptViews` on the server. */

export type Role = 'ADMIN' | 'EXAMINER' | 'PROCTOR' | 'STUDENT';

export interface Me {
  id: string;
  email: string;
  fullName: string;
  /** Roll number or HR ID from the import, when the organization uses one. */
  externalId?: string | null;
  role: Role;
  /** PRD USR-6: the user's own optional details. */
  gender?: Gender | null;
  genderSelfDescribed?: string | null;
  /** Stored as +91 and ten digits. */
  contactNumber?: string | null;
  college?: string | null;
  googleLinked?: boolean;
  hasPassword?: boolean;
}

export type Gender = 'MALE' | 'FEMALE' | 'NON_BINARY' | 'PREFER_NOT_TO_SAY' | 'SELF_DESCRIBED';

export type Capability =
  | 'LOCKDOWN'
  | 'SCREEN_SHARE_REQUIRED'
  | 'WEBCAM_REQUIRED'
  | 'AI_FACE_MONITORING'
  | 'EVIDENCE_SNAPSHOTS'
  | 'LIVE_PROCTORING';

export type AttemptStatus =
  | 'NOT_STARTED'
  | 'READY'
  | 'IN_PROGRESS'
  | 'PAUSED_BY_PROCTOR'
  | 'SUBMITTED'
  | 'AUTO_SUBMITTED'
  | 'TERMINATED'
  | 'GRADING'
  | 'GRADED';

const CANDIDATE_TERMINAL: ReadonlySet<AttemptStatus> = new Set([
  'SUBMITTED',
  'AUTO_SUBMITTED',
  'TERMINATED',
  'GRADING',
  'GRADED',
]);

export function isEnded(state: AttemptStatus): boolean {
  return CANDIDATE_TERMINAL.has(state);
}

export interface MyExam {
  attemptId: string;
  examId: string;
  title: string;
  instructions: string | null;
  examStatus: string;
  attemptStatus: AttemptStatus;
  entryOpensAt: string;
  entryClosesAt: string;
  hardCloseAt: string;
  durationMinutes: number;
  effectiveDurationMinutes: number;
  accessCodeRequired: boolean;
  requirements: Capability[];
  spotlight: boolean;
  accessibilityMode: boolean;
}

export type CheckStep =
  | 'BROWSER'
  | 'NETWORK'
  | 'CLOCK'
  | 'DISPLAYS'
  | 'WEBCAM'
  | 'SCREEN_SHARE'
  | 'CONSENT'
  | 'BASELINE'
  | 'FULLSCREEN';

export interface SystemCheckConfig {
  attemptId: string;
  examTitle: string;
  state: AttemptStatus;
  serverTime: string;
  checkOpensAt: string;
  checkClosesAt: string;
  checkValidUntil: string | null;
  requiredSteps: CheckStep[];
  thresholds: {
    maxRttMs: number;
    minDownlinkKbps: number;
    minVideoWidth: number;
    minVideoHeight: number;
    minBrowserMajor: number;
  };
  consent: { version: string; text: string; sha256: string; latestDecision: string | null } | null;
  examOwnerContact: string;
  /** PRD SYS-4: the honesty declaration shown on the details step (server-owned wording). */
  declaration: { version: string; text: string };
  /** PRD SYS-5: the exam's own instructions, or null. */
  instructions: string | null;
  /** PRD SYS-5: the candidate's sections and question counts; empty until their paper snapshot exists. */
  sections: { ordinal: number; title: string; questions: number }[];
}

export interface StepOutcome {
  passed: boolean;
  reason: string | null;
}

export interface SystemCheckResult {
  passed: boolean;
  steps: Partial<Record<CheckStep, StepOutcome>>;
  state: AttemptStatus;
  checkValidUntil: string | null;
}

export interface BaselineUpload {
  url: string;
  key: string;
  fields: Record<string, string>;
  expiresAt: string;
}

export type AnswerPayload =
  | { kind: 'CHOICE'; optionIds: string[] }
  | { kind: 'TRUE_FALSE'; value: boolean | null }
  | { kind: 'FILL_BLANK'; blanks: string[] };

export type QuestionType = 'MCQ_SINGLE' | 'MCQ_MULTI' | 'TRUE_FALSE' | 'FILL_BLANK' | 'CODE';

export interface Item {
  itemKey: string;
  type: QuestionType;
  stem: string;
  options: { id: string; text: string }[];
  blankCount: number;
  marks: number;
  negativeMarks: number;
}

export interface Section {
  ordinal: number;
  title: string;
  instructions: string | null;
  readOnly: boolean;
  sectionDeadline: string | null;
  items: Item[];
}

export interface SectionSummary {
  ordinal: number;
  title: string;
  durationSeconds: number | null;
  itemCount: number;
  status: 'LOCKED' | 'CURRENT' | 'UPCOMING';
}

export interface AckedAnswer {
  itemKey: string;
  clientSeq: number;
  payload: AnswerPayload;
  answered: boolean;
}

export interface AttemptState {
  attemptId: string;
  examId: string;
  examTitle: string;
  instructions: string | null;
  state: AttemptStatus;
  serverTime: string;
  startedAt: string | null;
  deadline: string | null;
  sectionDeadline: string | null;
  currentSection: number;
  sections: SectionSummary[];
  answers: AckedAnswer[];
  capabilities: Capability[];
  display: { spotlight: boolean; spotlightRadiusPx: number; accessibilityMode: boolean };
  watermark: { name: string | null; externalId: string | null; ip: string | null };
  receiptId: string | null;
  submittedAt: string | null;
}

export interface Started {
  attempt: AttemptState;
  section: Section | null;
}

export interface Receipt {
  attemptId: string;
  state: AttemptStatus;
  receiptId: string;
  submittedAt: string;
}

export interface SaveAck {
  itemKey: string;
  ackedSeq: number;
  serverTime: string;
}

export interface HeartbeatAck {
  clientInstanceId: string;
  seq: number;
  sessionValid: boolean;
  serverTime: string;
  state: AttemptStatus;
  deadline: string | null;
  sectionDeadline: string | null;
  currentSection: number;
}

export interface AttemptEventPush {
  type: 'PAUSED' | 'RESUMED' | 'TIME_UPDATED' | 'TERMINATED' | 'AUTO_SUBMITTED' | 'SUBMITTED' | 'SESSION_REVOKED';
  attemptId: string;
  at: string;
  deadline: string | null;
}
