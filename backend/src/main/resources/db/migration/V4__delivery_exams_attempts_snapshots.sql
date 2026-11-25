-- delivery schema, part 1: exams, eligibility, accommodations, proctor assignments, attempts, paper snapshots
-- (ARCHITECTURE §5.2 "delivery"). Runtime tables (system checks, consents, answers, scores) arrive with M5/M7.

CREATE TABLE delivery.exams (
  id                       uuid PRIMARY KEY,
  paper_id                 uuid        NOT NULL,
  title                    text        NOT NULL,
  instructions             text,
  owner_id                 uuid        NOT NULL,
  status                   text        NOT NULL CHECK (status IN ('DRAFT','SCHEDULED','OPEN','CLOSED','RESULTS_RELEASED','ARCHIVED','CANCELLED')),
  entry_opens_at           timestamptz NOT NULL,
  entry_closes_at          timestamptz NOT NULL,
  hard_close_at            timestamptz NOT NULL,
  duration_seconds         int         NOT NULL CHECK (duration_seconds > 0),
  access_code_hash         text,
  capabilities             text[]      NOT NULL DEFAULT '{}',
  spotlight_enabled        boolean     NOT NULL DEFAULT false,
  spotlight_radius_px      smallint    NOT NULL DEFAULT 120 CHECK (spotlight_radius_px BETWEEN 80 AND 200),
  result_release_mode      text        NOT NULL CHECK (result_release_mode IN ('MANUAL','AT_HARD_CLOSE','AFTER_REVIEW')),
  result_visibility        text        NOT NULL CHECK (result_visibility IN ('SCORE_ONLY','SECTION_BREAKDOWN','FULL_REVIEW')),
  floor_total_at_zero      boolean     NOT NULL DEFAULT false,
  snapshot_lead_minutes    smallint    NOT NULL DEFAULT 30 CHECK (snapshot_lead_minutes BETWEEN 10 AND 120),
  max_pause_minutes        smallint    NOT NULL DEFAULT 15 CHECK (max_pause_minutes BETWEEN 1 AND 60),
  evidence_retention_days  smallint    NOT NULL DEFAULT 90 CHECK (evidence_retention_days BETWEEN 30 AND 180),
  consent_version          text,
  snapshot_job_status      text        NOT NULL DEFAULT 'NOT_STARTED' CHECK (snapshot_job_status IN ('NOT_STARTED','RUNNING','COMPLETED','PARTIAL_FAILURE')),
  published_at             timestamptz,
  closed_at                timestamptz,
  released_at              timestamptz,
  created_at               timestamptz NOT NULL DEFAULT now(),
  version                  bigint      NOT NULL DEFAULT 0,
  CHECK (entry_opens_at < entry_closes_at AND entry_closes_at <= hard_close_at),
  CHECK (hard_close_at - entry_opens_at >= make_interval(secs => duration_seconds)),
  CHECK (capabilities <@ ARRAY['LOCKDOWN','SCREEN_SHARE_REQUIRED','WEBCAM_REQUIRED','AI_FACE_MONITORING','EVIDENCE_SNAPSHOTS','LIVE_PROCTORING']::text[])
);
CREATE INDEX ix_exams_status_open ON delivery.exams (status, entry_opens_at);
CREATE INDEX ix_exams_owner ON delivery.exams (owner_id, created_at DESC);

CREATE TABLE delivery.exam_owners (
  exam_id uuid NOT NULL REFERENCES delivery.exams(id) ON DELETE CASCADE,
  user_id uuid NOT NULL,
  PRIMARY KEY (exam_id, user_id)
);
CREATE INDEX ix_exam_owners_user ON delivery.exam_owners (user_id);

CREATE TABLE delivery.exam_cohorts (
  exam_id   uuid NOT NULL REFERENCES delivery.exams(id) ON DELETE CASCADE,
  cohort_id uuid NOT NULL,
  PRIMARY KEY (exam_id, cohort_id)
);

CREATE TABLE delivery.exam_candidates (
  exam_id            uuid        NOT NULL REFERENCES delivery.exams(id) ON DELETE CASCADE,
  user_id            uuid        NOT NULL,
  source             text        NOT NULL CHECK (source IN ('COHORT','INDIVIDUAL')),
  extra_time_seconds int         NOT NULL DEFAULT 0 CHECK (extra_time_seconds >= 0),
  accessibility_mode boolean     NOT NULL DEFAULT false,
  notes              text,
  updated_at         timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (exam_id, user_id)
);

CREATE TABLE delivery.proctor_assignments (
  exam_id      uuid NOT NULL REFERENCES delivery.exams(id) ON DELETE CASCADE,
  proctor_id   uuid NOT NULL,
  candidate_id uuid,                                   -- NULL = all candidates of the exam
  UNIQUE NULLS NOT DISTINCT (exam_id, proctor_id, candidate_id)
);
CREATE INDEX ix_proctor_assign_proctor ON delivery.proctor_assignments (proctor_id, exam_id);

CREATE TABLE delivery.exam_attempts (
  id                     uuid PRIMARY KEY,
  exam_id                uuid         NOT NULL REFERENCES delivery.exams(id),
  user_id                uuid         NOT NULL,
  status                 text         NOT NULL CHECK (status IN ('NOT_STARTED','READY','IN_PROGRESS','PAUSED_BY_PROCTOR','SUBMITTED','AUTO_SUBMITTED','TERMINATED','GRADING','GRADED')),
  started_at             timestamptz,
  deadline_at            timestamptz,
  paused_at              timestamptz,
  total_paused_seconds   int          NOT NULL DEFAULT 0,
  granted_seconds        int          NOT NULL DEFAULT 0,
  extra_seconds          int          NOT NULL DEFAULT 0,
  accessibility_mode     boolean      NOT NULL DEFAULT false,
  current_section        smallint     NOT NULL DEFAULT 1,
  section_deadline_at    timestamptz,
  check_valid_until      timestamptz,
  active_session_id      text,
  submitted_at           timestamptz,
  receipt_id             text UNIQUE,
  terminated_reason      text,
  total_score            numeric(8,2),
  review_hold            boolean      NOT NULL DEFAULT false,
  invalidated            boolean      NOT NULL DEFAULT false,
  created_at             timestamptz  NOT NULL DEFAULT now(),
  version                bigint       NOT NULL DEFAULT 0,
  UNIQUE (exam_id, user_id),
  CHECK ((status = 'PAUSED_BY_PROCTOR') = (paused_at IS NOT NULL))
);
CREATE INDEX ix_attempts_due       ON delivery.exam_attempts (deadline_at)  WHERE status = 'IN_PROGRESS';
CREATE INDEX ix_attempts_paused    ON delivery.exam_attempts (paused_at)    WHERE status = 'PAUSED_BY_PROCTOR';
CREATE INDEX ix_attempts_exam_stat ON delivery.exam_attempts (exam_id, status);
CREATE INDEX ix_attempts_user      ON delivery.exam_attempts (user_id, created_at DESC);

CREATE TABLE delivery.paper_snapshots (
  attempt_id   uuid PRIMARY KEY REFERENCES delivery.exam_attempts(id),
  exam_id      uuid        NOT NULL,
  seed         bigint      NOT NULL,
  content      jsonb       NOT NULL,
  generated_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_snapshots_exam ON delivery.paper_snapshots (exam_id);

-- PRD SNP-3: per-candidate generation failures with reasons, until the examiner retries (added M4).
CREATE TABLE delivery.snapshot_failures (
  attempt_id     uuid PRIMARY KEY REFERENCES delivery.exam_attempts(id) ON DELETE CASCADE,
  exam_id        uuid        NOT NULL,
  reason         text        NOT NULL,
  failures       int         NOT NULL DEFAULT 1,
  last_failed_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_snapshot_failures_exam ON delivery.snapshot_failures (exam_id);
