-- proctoring schema, part 1: risk flags (ARCHITECTURE §5.2 "proctoring"; PRD FLG-1, LCK-*, WMK-3).
-- Client telemetry is stored at ingestion; risk scoring, review cases and evidence arrive with M8/P2.

CREATE TABLE proctoring.risk_flags (
  id               uuid PRIMARY KEY,
  attempt_id       uuid        NOT NULL,
  exam_id          uuid        NOT NULL,
  code             text        NOT NULL,
  severity         text        NOT NULL CHECK (severity IN ('INFO','LOW','MEDIUM','HIGH','CRITICAL')),
  weight           smallint    NOT NULL,
  source           text        NOT NULL CHECK (source IN ('CLIENT','SERVER','REVIEWER','POST_EXAM')),
  batch_id         uuid,
  client_seq       int,
  client_time      timestamptz,
  received_at      timestamptz NOT NULL DEFAULT now(),
  duration_ms      int         NOT NULL DEFAULT 0,
  occurrences      int         NOT NULL DEFAULT 1,
  details          jsonb       NOT NULL DEFAULT '{}'::jsonb,
  evidence_missing boolean     NOT NULL DEFAULT false,
  dismissed        boolean     NOT NULL DEFAULT false,
  dismissed_by     uuid,
  dismissed_reason text,
  UNIQUE NULLS DISTINCT (attempt_id, batch_id, client_seq)
);
CREATE INDEX ix_flags_attempt_time ON proctoring.risk_flags (attempt_id, received_at);
CREATE INDEX ix_flags_exam_code    ON proctoring.risk_flags (exam_id, code, received_at);

-- Flags are evidence for humans (FLG-4): the app may dismiss (UPDATE) but never delete them.
REVOKE DELETE, TRUNCATE ON proctoring.risk_flags FROM exam_app;
