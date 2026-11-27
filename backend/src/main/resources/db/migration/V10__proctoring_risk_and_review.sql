-- proctoring schema, part 2: risk aggregate, review cases and notes (ARCHITECTURE §5.2 "proctoring"; PRD FLG-3,
-- REV-1..6). Evidence objects and proctor messages arrive with live proctoring.

CREATE TABLE proctoring.attempt_risk (
  attempt_id     uuid PRIMARY KEY,
  exam_id        uuid        NOT NULL,
  score          int         NOT NULL DEFAULT 0,
  band           text        NOT NULL DEFAULT 'LOW' CHECK (band IN ('LOW','MEDIUM','HIGH')),
  critical_count int         NOT NULL DEFAULT 0,
  updated_at     timestamptz NOT NULL DEFAULT now(),
  version        bigint      NOT NULL DEFAULT 0
);
CREATE INDEX ix_risk_exam_band ON proctoring.attempt_risk (exam_id, band, score DESC);

CREATE TABLE proctoring.review_cases (
  id               uuid PRIMARY KEY,
  attempt_id       uuid        NOT NULL UNIQUE,
  exam_id          uuid        NOT NULL,
  status           text        NOT NULL CHECK (status IN ('OPEN','IN_REVIEW','RESOLVED')),
  band             text        NOT NULL CHECK (band IN ('LOW','MEDIUM','HIGH')),
  flag_count       int         NOT NULL DEFAULT 0,
  submitted_at     timestamptz,
  claimed_by       uuid,
  claimed_at       timestamptz,
  last_activity_at timestamptz,
  escalated        boolean     NOT NULL DEFAULT false,
  outcome          text        CHECK (outcome IN ('CLEARED','WARNING_RECORDED','INVALIDATED')),
  outcome_note     text,
  resolved_by      uuid,
  resolved_at      timestamptz,
  created_at       timestamptz NOT NULL DEFAULT now(),
  version          bigint      NOT NULL DEFAULT 0,
  CHECK ((status = 'RESOLVED') = (outcome IS NOT NULL))
);
CREATE INDEX ix_review_queue ON proctoring.review_cases (exam_id, status, band DESC, flag_count DESC, submitted_at);
CREATE INDEX ix_review_claimed ON proctoring.review_cases (claimed_by, last_activity_at) WHERE status = 'IN_REVIEW';

CREATE TABLE proctoring.review_notes (
  id         uuid PRIMARY KEY,
  case_id    uuid        NOT NULL REFERENCES proctoring.review_cases(id),
  author_id  uuid        NOT NULL,
  kind       text        NOT NULL CHECK (kind IN ('NOTE','PROCTOR_NOTE','ESCALATION','LATE_ANSWER_DECISION')),
  body       text        NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_review_notes_case ON proctoring.review_notes (case_id, created_at);

-- Notes are a record of the review: append-only for the app. Cases are never deleted.
REVOKE UPDATE, DELETE, TRUNCATE ON proctoring.review_notes FROM exam_app;
REVOKE DELETE, TRUNCATE ON proctoring.review_cases FROM exam_app;
