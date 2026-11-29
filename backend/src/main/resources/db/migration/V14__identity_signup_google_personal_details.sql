-- PRD AUTH-8 (self sign-up as candidate), AUTH-9 (Google sign-in), USR-6 (self-edited personal details).
-- email_verified: false only for self sign-ups with a password; invited, provisioned and Google accounts are verified.
ALTER TABLE identity.users
  ADD COLUMN email_verified        boolean NOT NULL DEFAULT true,
  ADD COLUMN google_subject        text,
  ADD COLUMN gender                text CHECK (gender IN ('MALE','FEMALE','NON_BINARY','PREFER_NOT_TO_SAY','SELF_DESCRIBED')),
  ADD COLUMN gender_self_described text CHECK (char_length(gender_self_described) BETWEEN 1 AND 50),
  ADD COLUMN contact_number        text CHECK (contact_number ~ '^\+91[6-9][0-9]{9}$'),
  ADD COLUMN college               text CHECK (char_length(college) BETWEEN 2 AND 150),
  ADD CONSTRAINT ck_users_gender_self_described
      CHECK ((gender_self_described IS NULL) = (gender IS DISTINCT FROM 'SELF_DESCRIBED'));

CREATE UNIQUE INDEX ux_users_google_subject ON identity.users (google_subject) WHERE google_subject IS NOT NULL;
