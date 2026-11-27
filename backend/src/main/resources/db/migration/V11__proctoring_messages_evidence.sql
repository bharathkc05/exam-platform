-- proctoring schema, part 3: proctor/candidate messages and the evidence registry (ARCHITECTURE §5.2 "proctoring";
-- PRD LIV-3, LIV-5, LIV-7, EVD-1). Objects live in MinIO; these rows only reference them.

CREATE TABLE proctoring.evidence_objects (
  id          uuid PRIMARY KEY,
  attempt_id  uuid        NOT NULL,
  exam_id     uuid        NOT NULL,
  flag_id     uuid REFERENCES proctoring.risk_flags(id),
  kind        text        NOT NULL CHECK (kind IN ('WEBCAM','SCREEN','BASELINE','MANUAL_CAPTURE')),
  object_key  text        NOT NULL UNIQUE,
  size_bytes  int         NOT NULL CHECK (size_bytes <= 512000),
  uploaded_at timestamptz NOT NULL DEFAULT now(),
  purge_after timestamptz,
  purged_at   timestamptz
);
CREATE INDEX ix_evidence_purge   ON proctoring.evidence_objects (purge_after) WHERE purged_at IS NULL;
CREATE INDEX ix_evidence_attempt ON proctoring.evidence_objects (attempt_id);

CREATE TABLE proctoring.proctor_messages (
  id          uuid PRIMARY KEY,
  attempt_id  uuid        NOT NULL,
  exam_id     uuid        NOT NULL,
  author_id   uuid        NOT NULL,
  direction   text        NOT NULL CHECK (direction IN ('PROCTOR_TO_CANDIDATE','CANDIDATE_TO_PROCTOR')),
  kind        text        NOT NULL CHECK (kind IN ('WARN','MESSAGE','RAISE_HAND')),
  body        text        NOT NULL CHECK (char_length(body) <= 500),
  acked_at    timestamptz,
  created_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_msgs_exam_open ON proctoring.proctor_messages (exam_id, created_at) WHERE kind = 'RAISE_HAND' AND acked_at IS NULL;
CREATE INDEX ix_msgs_attempt   ON proctoring.proctor_messages (attempt_id, created_at);
-- PRD LIV-5: at most one open raised hand per attempt.
CREATE UNIQUE INDEX ux_msgs_open_hand ON proctoring.proctor_messages (attempt_id) WHERE kind = 'RAISE_HAND' AND acked_at IS NULL;
