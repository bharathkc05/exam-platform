-- identity schema: DPDP data-principal requests (ARCHITECTURE §5.2 "identity"; PRD PRV-3, AD-23). Export and erasure
-- requests with a 30-day SLA; proctoring does the cross-module work and reports back on identity.privacy.erasure.

CREATE TABLE identity.privacy_requests (
  id              uuid PRIMARY KEY,
  user_id         uuid        NOT NULL REFERENCES identity.users(id),
  kind            text        NOT NULL CHECK (kind IN ('EXPORT','ERASURE')),
  status          text        NOT NULL CHECK (status IN ('RECEIVED','DEFERRED','IN_PROGRESS','COMPLETED','REJECTED')),
  deferral_reason text,
  modules_pending text[]      NOT NULL DEFAULT '{}',
  export_object_key text,
  requested_at    timestamptz NOT NULL DEFAULT now(),
  due_at          timestamptz NOT NULL,
  completed_at    timestamptz,
  version         bigint      NOT NULL DEFAULT 0
);
CREATE INDEX ix_privacy_open ON identity.privacy_requests (status, due_at) WHERE status <> 'COMPLETED';
CREATE INDEX ix_privacy_user ON identity.privacy_requests (user_id, requested_at DESC);
-- One open request per user and kind.
CREATE UNIQUE INDEX ux_privacy_open_kind ON identity.privacy_requests (user_id, kind)
  WHERE status IN ('RECEIVED','DEFERRED','IN_PROGRESS');
