-- audit schema: hash-chained, append-only audit log (PRD AUD-1/AUD-2, AD-11, AD-12; ARCHITECTURE §5.2 "audit").
-- The single audit-writer consumer assigns gapless sequence numbers from chain_head (no sequence object is needed:
-- the head row is locked per append, which also serializes the chain).

CREATE TABLE audit.audit_logs (
  seq          bigint      NOT NULL,
  event_id     uuid        NOT NULL,
  occurred_at  timestamptz NOT NULL,
  recorded_at  timestamptz NOT NULL DEFAULT now(),
  actor_id     uuid,
  actor_role   text,
  action       text        NOT NULL,
  target_type  text        NOT NULL,
  target_id    uuid,
  exam_id      uuid,
  attempt_id   uuid,
  ip           inet,
  reason       text,
  details      jsonb       NOT NULL DEFAULT '{}'::jsonb,
  prev_hash    bytea       NOT NULL,
  hash         bytea       NOT NULL,
  PRIMARY KEY (seq, recorded_at)
) PARTITION BY RANGE (recorded_at);
CREATE TABLE audit.audit_logs_default PARTITION OF audit.audit_logs DEFAULT;
SELECT infra.ensure_range_partitions('audit.audit_logs', interval '1 month', 2);
CREATE INDEX ix_audit_seq     ON audit.audit_logs (seq);
CREATE INDEX ix_audit_target  ON audit.audit_logs (target_type, target_id, recorded_at);
CREATE INDEX ix_audit_exam    ON audit.audit_logs (exam_id, recorded_at) WHERE exam_id IS NOT NULL;
CREATE INDEX ix_audit_actor   ON audit.audit_logs (actor_id, recorded_at);
CREATE INDEX ix_audit_action  ON audit.audit_logs (action, recorded_at);

CREATE TABLE audit.chain_head (
  id        smallint PRIMARY KEY CHECK (id = 1),
  last_seq  bigint NOT NULL,
  last_hash bytea  NOT NULL
);
INSERT INTO audit.chain_head VALUES (1, 0, decode(repeat('00', 32), 'hex'));

CREATE FUNCTION audit.forbid_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'audit.audit_logs is append-only'; END $$;
CREATE TRIGGER trg_audit_immutable BEFORE UPDATE OR DELETE ON audit.audit_logs
  FOR EACH ROW EXECUTE FUNCTION audit.forbid_mutation();

-- AUD-2: the app role may only INSERT/SELECT audit rows; the head may only be read and advanced.
REVOKE UPDATE, DELETE, TRUNCATE ON audit.audit_logs FROM exam_app;
REVOKE ALL ON audit.audit_logs_default FROM exam_app;
REVOKE INSERT, DELETE, TRUNCATE ON audit.chain_head FROM exam_app;
