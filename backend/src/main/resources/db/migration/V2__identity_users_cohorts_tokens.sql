-- identity schema: users, cohorts, refresh tokens, single-use action tokens (ARCHITECTURE §5.2 "identity").
-- privacy_requests (PRV-3) arrives with P2.

CREATE TABLE identity.users (
  id                          uuid PRIMARY KEY,
  email                       text        NOT NULL,
  full_name                   text        NOT NULL,
  external_id                 text,
  role                        text        NOT NULL CHECK (role IN ('ADMIN','EXAMINER','PROCTOR','STUDENT')),
  password_hash               text,
  status                      text        NOT NULL DEFAULT 'INVITED' CHECK (status IN ('INVITED','ACTIVE','DEACTIVATED','ANONYMIZED')),
  default_extra_time_pct      smallint    NOT NULL DEFAULT 0 CHECK (default_extra_time_pct BETWEEN 0 AND 100),
  default_accessibility_mode  boolean     NOT NULL DEFAULT false,
  tokens_valid_after          timestamptz NOT NULL DEFAULT now(),
  failed_login_count          int         NOT NULL DEFAULT 0,
  locked_until                timestamptz,
  created_at                  timestamptz NOT NULL DEFAULT now(),
  updated_at                  timestamptz NOT NULL DEFAULT now(),
  version                     bigint      NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX ux_users_email ON identity.users (lower(email));
CREATE UNIQUE INDEX ux_users_external_id ON identity.users (external_id) WHERE external_id IS NOT NULL;
CREATE INDEX ix_users_role_status ON identity.users (role, status);

CREATE TABLE identity.cohorts (
  id         uuid PRIMARY KEY,
  code       text NOT NULL UNIQUE,
  name       text NOT NULL,
  created_by uuid NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  version    bigint NOT NULL DEFAULT 0
);

CREATE TABLE identity.cohort_members (
  cohort_id uuid NOT NULL REFERENCES identity.cohorts(id) ON DELETE CASCADE,
  user_id   uuid NOT NULL REFERENCES identity.users(id),
  added_at  timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (cohort_id, user_id)
);
CREATE INDEX ix_cohort_members_user ON identity.cohort_members (user_id);

CREATE TABLE identity.refresh_tokens (
  id           uuid PRIMARY KEY,
  user_id      uuid        NOT NULL REFERENCES identity.users(id),
  family_id    uuid        NOT NULL,
  token_hash   bytea       NOT NULL UNIQUE,
  expires_at   timestamptz NOT NULL,
  revoked_at   timestamptz,
  replaced_by  uuid,
  created_at   timestamptz NOT NULL DEFAULT now(),
  ip           inet,
  user_agent   text
);
CREATE INDEX ix_refresh_user_active ON identity.refresh_tokens (user_id) WHERE revoked_at IS NULL;
CREATE INDEX ix_refresh_family ON identity.refresh_tokens (family_id);

CREATE TABLE identity.action_tokens (
  id         uuid PRIMARY KEY,
  user_id    uuid        NOT NULL REFERENCES identity.users(id),
  purpose    text        NOT NULL CHECK (purpose IN ('INVITE','PASSWORD_RESET')),
  token_hash bytea       NOT NULL UNIQUE,
  expires_at timestamptz NOT NULL,
  used_at    timestamptz,
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_action_tokens_open ON identity.action_tokens (user_id, purpose) WHERE used_at IS NULL;
