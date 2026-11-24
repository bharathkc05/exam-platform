-- infra schema: transactional outbox, consumer dedupe, idempotency keys, partition helper
-- (ARCHITECTURE §5.2 "infra", AD-2, AD-12, AD-16). Schemas and roles are created by deploy/postgres/init.

CREATE TABLE infra.outbox_events (
  id                uuid        NOT NULL,
  created_at        timestamptz NOT NULL DEFAULT now(),
  aggregate_type    text        NOT NULL,
  aggregate_id      uuid        NOT NULL,
  topic             text        NOT NULL,
  message_key       text        NOT NULL,
  event_type        text        NOT NULL,
  payload           jsonb       NOT NULL,
  headers           jsonb       NOT NULL DEFAULT '{}'::jsonb,
  published_at      timestamptz,
  publish_attempts  int         NOT NULL DEFAULT 0,
  last_error        text,
  PRIMARY KEY (id, created_at)
) PARTITION BY RANGE (created_at);

CREATE INDEX ix_outbox_unpublished ON infra.outbox_events (created_at, id) WHERE published_at IS NULL;
CREATE TABLE infra.outbox_events_default PARTITION OF infra.outbox_events DEFAULT;

CREATE FUNCTION infra.notify_outbox() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN PERFORM pg_notify('outbox_new', ''); RETURN NULL; END $$;
CREATE TRIGGER trg_outbox_notify AFTER INSERT ON infra.outbox_events
  FOR EACH STATEMENT EXECUTE FUNCTION infra.notify_outbox();

CREATE TABLE infra.processed_events (
  consumer_group text        NOT NULL,
  event_id       uuid        NOT NULL,
  processed_at   timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (consumer_group, event_id)
);
CREATE INDEX ix_processed_events_age ON infra.processed_events (processed_at);

CREATE TABLE infra.idempotency_keys (
  key           text        NOT NULL,
  user_id       uuid        NOT NULL,
  request_hash  text        NOT NULL,
  status_code   int         NOT NULL,
  response_body jsonb,
  created_at    timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (user_id, key)
);
CREATE INDEX ix_idempotency_age ON infra.idempotency_keys (created_at);

-- Runs with the owner's rights so the least-privilege app role can create partitions (ARCHITECTURE §6.4.8).
-- The app reaches partitioned data only through the parent, where PostgreSQL checks the parent's grants, so
-- each partition is stripped of app privileges: a direct DELETE on a partition must be impossible too.
CREATE FUNCTION infra.ensure_range_partitions(parent regclass, step interval, ahead int)
RETURNS void LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
DECLARE
  base   timestamptz := CASE WHEN step = interval '1 day' THEN date_trunc('day', now()) ELSE date_trunc('month', now()) END;
  fmt    text        := CASE WHEN step = interval '1 day' THEN 'YYYYMMDD' ELSE 'YYYYMM' END;
  i      int;
  lo     timestamptz;
  hi     timestamptz;
  part   text;
BEGIN
  FOR i IN 0..ahead LOOP
    lo := base + step * i;
    hi := base + step * (i + 1);
    part := parent::text || '_p' || to_char(lo, fmt);
    IF to_regclass(part) IS NULL THEN
      EXECUTE format('CREATE TABLE %s PARTITION OF %s FOR VALUES FROM (%L) TO (%L)', part, parent::text, lo, hi);
      EXECUTE format('REVOKE ALL ON %s FROM exam_app', part);
    END IF;
  END LOOP;
END $$;
REVOKE ALL ON FUNCTION infra.ensure_range_partitions(regclass, interval, int) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION infra.ensure_range_partitions(regclass, interval, int) TO exam_app;

SELECT infra.ensure_range_partitions('infra.outbox_events', interval '1 day', 7);

-- Least privilege (ARCHITECTURE §6.4.8): the app may INSERT/SELECT/UPDATE the outbox but never DELETE it,
-- and has no access to Flyway's history.
REVOKE DELETE, TRUNCATE ON infra.outbox_events FROM exam_app;
REVOKE ALL ON infra.outbox_events_default FROM exam_app;
REVOKE ALL ON infra.flyway_schema_history FROM exam_app;
