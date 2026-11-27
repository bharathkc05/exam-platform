-- proctoring schema: evidence retention bookkeeping (PRD PRV-2, F27; AD-13). Evidence and baselines live under
-- evidence/{examId}/{attemptId}/ in MinIO; these tables record when each exam becomes due and which attempts are purged.

CREATE TABLE proctoring.exam_retention (
  exam_id        uuid PRIMARY KEY,
  released_at    timestamptz NOT NULL,
  retention_days int         NOT NULL CHECK (retention_days BETWEEN 30 AND 180),
  purge_due_at   timestamptz NOT NULL,
  completed_at   timestamptz,
  created_at     timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_retention_due ON proctoring.exam_retention (purge_due_at) WHERE completed_at IS NULL;

CREATE TABLE proctoring.attempt_purges (
  attempt_id      uuid PRIMARY KEY,
  exam_id         uuid        NOT NULL,
  reason          text        NOT NULL CHECK (reason IN ('RETENTION','ERASURE')),
  objects_deleted int         NOT NULL DEFAULT 0,
  purged_at       timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_attempt_purges_exam ON proctoring.attempt_purges (exam_id);
