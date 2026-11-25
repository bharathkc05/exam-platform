-- delivery schema, part 3: per-item scores and score history (ARCHITECTURE §5.2 "delivery"; PRD GRD-1..6).

CREATE TABLE delivery.item_scores (
  attempt_id   uuid         NOT NULL REFERENCES delivery.exam_attempts(id),
  item_key     text         NOT NULL,
  status       text         NOT NULL CHECK (status IN ('PENDING','SCORED','EVALUATION_FAILED')),
  awarded      numeric(8,2),
  max_marks    numeric(8,2) NOT NULL,
  explanation  text,
  override_id  uuid,
  graded_at    timestamptz,
  PRIMARY KEY (attempt_id, item_key)
);
CREATE INDEX ix_item_scores_pending ON delivery.item_scores (attempt_id) WHERE status <> 'SCORED';

-- PRD GRD-6: every total an attempt ever had, with reason and actor.
CREATE TABLE delivery.score_history (
  id         uuid PRIMARY KEY,
  attempt_id uuid         NOT NULL REFERENCES delivery.exam_attempts(id),
  old_total  numeric(8,2),
  new_total  numeric(8,2) NOT NULL,
  reason     text         NOT NULL,
  actor_id   uuid,
  created_at timestamptz  NOT NULL DEFAULT now()
);
CREATE INDEX ix_score_history_attempt ON delivery.score_history (attempt_id, created_at);

REVOKE DELETE, TRUNCATE ON delivery.item_scores FROM exam_app;
REVOKE UPDATE, DELETE, TRUNCATE ON delivery.score_history FROM exam_app;
