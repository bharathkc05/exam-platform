-- delivery schema, part 2: attempt runtime (ARCHITECTURE §5.2 "delivery"; PRD §5.6-5.8, AUTH-6, ATT-2, SAV-*).
-- Scores and score history arrive with M7.

-- PRD F8: when Redis is down the single-session lock degrades to a compare-and-set on active_session_id with
-- this heartbeat column (written only in that degraded mode and on start/takeover).
ALTER TABLE delivery.exam_attempts ADD COLUMN session_seen_at timestamptz;

-- PRD SYS-1: every run of the system check, pass or fail, with per-step results.
CREATE TABLE delivery.system_checks (
  id                  uuid PRIMARY KEY,
  attempt_id          uuid        NOT NULL REFERENCES delivery.exam_attempts(id),
  passed              boolean     NOT NULL,
  results             jsonb       NOT NULL,
  browser             text,
  os                  text,
  bandwidth_kbps      int,
  rtt_ms              int,
  clock_offset_ms     int,
  baseline_object_key text,
  baseline_pose       jsonb,
  created_at          timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_syscheck_attempt ON delivery.system_checks (attempt_id, created_at DESC);

-- PRD PRV-1, §5.6 step 7: versioned consent decisions with the hash of the exact notice text shown.
CREATE TABLE delivery.consents (
  id              uuid PRIMARY KEY,
  attempt_id      uuid        NOT NULL REFERENCES delivery.exam_attempts(id),
  user_id         uuid        NOT NULL,
  consent_version text        NOT NULL,
  text_sha256     text        NOT NULL,
  decision        text        NOT NULL CHECK (decision IN ('ACCEPTED','DECLINED')),
  ip              inet,
  created_at      timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_consents_attempt ON delivery.consents (attempt_id, created_at DESC);

-- PRD SAV-1: the latest acknowledged answer per item (highest clientSeq wins, not latest arrival).
-- Option IDs are stored exactly as delivered (per-attempt opaque IDs, PRD SNP-4); grading maps them back.
CREATE TABLE delivery.answers (
  attempt_id    uuid        NOT NULL REFERENCES delivery.exam_attempts(id),
  item_key      text        NOT NULL,
  paper_item_id uuid        NOT NULL,
  client_seq    bigint      NOT NULL CHECK (client_seq > 0),
  payload       jsonb       NOT NULL,
  answered      boolean     NOT NULL,
  updated_at    timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (attempt_id, item_key)
);

-- PRD REV-3 answer timeline: every accepted save, append-only (AD-16: written with JdbcClient).
CREATE TABLE delivery.answer_revisions (
  attempt_id  uuid        NOT NULL,
  item_key    text        NOT NULL,
  client_seq  bigint      NOT NULL,
  payload     jsonb       NOT NULL,
  received_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (attempt_id, item_key, client_seq, received_at)
) PARTITION BY RANGE (received_at);
CREATE TABLE delivery.answer_revisions_default PARTITION OF delivery.answer_revisions DEFAULT;
SELECT infra.ensure_range_partitions('delivery.answer_revisions', interval '1 month', 2);

-- PRD SAV-5: saves after deadline + grace are kept for the examiner, never auto-merged.
CREATE TABLE delivery.late_answer_submissions (
  id          uuid PRIMARY KEY,
  attempt_id  uuid        NOT NULL REFERENCES delivery.exam_attempts(id),
  item_key    text        NOT NULL,
  client_seq  bigint      NOT NULL,
  payload     jsonb       NOT NULL,
  received_at timestamptz NOT NULL DEFAULT now(),
  decision    text        NOT NULL DEFAULT 'PENDING' CHECK (decision IN ('PENDING','ACCEPTED','IGNORED')),
  decided_by  uuid,
  decided_at  timestamptz
);
CREATE INDEX ix_late_pending ON delivery.late_answer_submissions (attempt_id) WHERE decision = 'PENDING';

-- PRD ATT-2, ACC-4: every pause, resume, extension and accommodation change of a running attempt.
CREATE TABLE delivery.attempt_time_adjustments (
  id         uuid PRIMARY KEY,
  attempt_id uuid        NOT NULL REFERENCES delivery.exam_attempts(id),
  kind       text        NOT NULL CHECK (kind IN ('PAUSE','RESUME','AUTO_RESUME','EXTEND','ACCOMMODATION')),
  seconds    int         NOT NULL DEFAULT 0,
  reason     text,
  actor_id   uuid,
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_time_adj_attempt ON delivery.attempt_time_adjustments (attempt_id, created_at);

-- Least privilege (ARCHITECTURE §6.4.8): history tables are append-only for the app.
REVOKE UPDATE, DELETE, TRUNCATE ON delivery.answer_revisions FROM exam_app;
REVOKE ALL ON delivery.answer_revisions_default FROM exam_app;
REVOKE UPDATE, DELETE, TRUNCATE ON delivery.system_checks FROM exam_app;
REVOKE UPDATE, DELETE, TRUNCATE ON delivery.consents FROM exam_app;
REVOKE UPDATE, DELETE, TRUNCATE ON delivery.attempt_time_adjustments FROM exam_app;
REVOKE DELETE, TRUNCATE ON delivery.late_answer_submissions FROM exam_app;
REVOKE DELETE, TRUNCATE ON delivery.answers FROM exam_app;
