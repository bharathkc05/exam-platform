-- assessment schema, part 2: exam-scoped grading overrides for regrading (PRD GRD-6; ARCHITECTURE §3.2, §5.2).
-- Question versions stay immutable; a corrected key or rule applies to one exam's paper item only.

CREATE TABLE assessment.grading_overrides (
  id               uuid PRIMARY KEY,
  exam_id          uuid        NOT NULL,
  paper_item_id    uuid        NOT NULL REFERENCES assessment.paper_items(id),
  question_id      uuid        NOT NULL REFERENCES assessment.questions(id),
  payload_override jsonb,
  rule_override    jsonb,
  reason           text        NOT NULL,
  created_by       uuid        NOT NULL,
  created_at       timestamptz NOT NULL DEFAULT now(),
  superseded_at    timestamptz,
  CHECK (payload_override IS NOT NULL OR rule_override IS NOT NULL)
);
CREATE UNIQUE INDEX ux_override_active ON assessment.grading_overrides (exam_id, paper_item_id, question_id)
  WHERE superseded_at IS NULL;

-- Overrides are history: superseded, never deleted.
REVOKE DELETE, TRUNCATE ON assessment.grading_overrides FROM exam_app;
