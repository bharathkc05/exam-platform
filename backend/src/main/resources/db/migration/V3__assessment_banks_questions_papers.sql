-- assessment schema: banks, versioned questions, papers with frozen pools (ARCHITECTURE §5.2 "assessment").
-- hidden_test_cases (CODE, P3) and grading_overrides (regrading, M7) arrive with their milestones.

CREATE TABLE assessment.question_banks (
  id          uuid PRIMARY KEY,
  name        text NOT NULL,
  description text,
  owner_id    uuid NOT NULL,
  created_at  timestamptz NOT NULL DEFAULT now(),
  version     bigint NOT NULL DEFAULT 0
);

CREATE TABLE assessment.questions (
  id            uuid PRIMARY KEY,
  lineage_id    uuid         NOT NULL,
  version_no    int          NOT NULL CHECK (version_no >= 1),
  bank_id       uuid         NOT NULL REFERENCES assessment.question_banks(id),
  type          text         NOT NULL CHECK (type IN ('MCQ_SINGLE','MCQ_MULTI','TRUE_FALSE','FILL_BLANK','CODE')),
  status        text         NOT NULL CHECK (status IN ('DRAFT','PUBLISHED','ARCHIVED')),
  is_current    boolean      NOT NULL DEFAULT false,
  stem          text         NOT NULL,
  difficulty    text         NOT NULL CHECK (difficulty IN ('EASY','MEDIUM','HARD')),
  tags          text[]       NOT NULL DEFAULT '{}',
  default_marks numeric(8,2) NOT NULL CHECK (default_marks > 0),
  payload       jsonb        NOT NULL,
  metadata      jsonb        NOT NULL DEFAULT '{}'::jsonb,
  created_by    uuid         NOT NULL,
  created_at    timestamptz  NOT NULL DEFAULT now(),
  published_at  timestamptz,
  row_version   bigint       NOT NULL DEFAULT 0,
  UNIQUE (lineage_id, version_no),
  CONSTRAINT ck_payload_kind CHECK (
       (type IN ('MCQ_SINGLE','MCQ_MULTI') AND payload->>'kind' = 'MCQ')
    OR (type NOT IN ('MCQ_SINGLE','MCQ_MULTI') AND payload->>'kind' = type)),
  CONSTRAINT ck_published_at CHECK ((status = 'DRAFT') = (published_at IS NULL))
);
CREATE UNIQUE INDEX ux_questions_one_draft   ON assessment.questions (lineage_id) WHERE status = 'DRAFT';
CREATE UNIQUE INDEX ux_questions_one_current ON assessment.questions (lineage_id) WHERE is_current;
CREATE INDEX ix_questions_pool ON assessment.questions (bank_id, difficulty, type) WHERE status = 'PUBLISHED' AND is_current;
CREATE INDEX ix_questions_bank ON assessment.questions (bank_id, id);
CREATE INDEX gin_questions_tags ON assessment.questions USING gin (tags);
CREATE INDEX gin_questions_metadata ON assessment.questions USING gin (metadata jsonb_path_ops);

-- Invariant 5 / PRD QB-4: published versions are immutable at the database level.
CREATE FUNCTION assessment.protect_published_question() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    IF OLD.status <> 'DRAFT' THEN RAISE EXCEPTION 'published question % is immutable', OLD.id; END IF;
    RETURN OLD;
  END IF;
  IF OLD.status <> 'DRAFT' AND (
       (NEW.lineage_id, NEW.version_no, NEW.bank_id, NEW.type, NEW.stem, NEW.difficulty, NEW.tags, NEW.default_marks, NEW.payload)
       IS DISTINCT FROM
       (OLD.lineage_id, OLD.version_no, OLD.bank_id, OLD.type, OLD.stem, OLD.difficulty, OLD.tags, OLD.default_marks, OLD.payload)
     OR (OLD.status = 'ARCHIVED' AND NEW.status <> 'ARCHIVED')
     OR (OLD.status = 'PUBLISHED' AND NEW.status NOT IN ('PUBLISHED','ARCHIVED'))) THEN
    RAISE EXCEPTION 'published question % is immutable (only is_current/status->ARCHIVED may change)', OLD.id;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_protect_published BEFORE UPDATE OR DELETE ON assessment.questions
  FOR EACH ROW EXECUTE FUNCTION assessment.protect_published_question();

CREATE TABLE assessment.papers (
  id         uuid PRIMARY KEY,
  title      text NOT NULL,
  owner_id   uuid NOT NULL,
  status     text NOT NULL CHECK (status IN ('DRAFT','FROZEN')),
  frozen_at  timestamptz,
  created_at timestamptz NOT NULL DEFAULT now(),
  version    bigint NOT NULL DEFAULT 0,
  CHECK ((status = 'FROZEN') = (frozen_at IS NOT NULL))
);
CREATE INDEX ix_papers_owner ON assessment.papers (owner_id, created_at DESC);

CREATE TABLE assessment.paper_sections (
  id               uuid PRIMARY KEY,
  paper_id         uuid NOT NULL REFERENCES assessment.papers(id) ON DELETE CASCADE,
  ordinal          int  NOT NULL CHECK (ordinal BETWEEN 1 AND 10),
  title            text NOT NULL,
  instructions     text,
  duration_seconds int  CHECK (duration_seconds IS NULL OR duration_seconds > 0),
  shuffle_items    boolean NOT NULL DEFAULT false,
  UNIQUE (paper_id, ordinal)
);

CREATE TABLE assessment.paper_items (
  id              uuid PRIMARY KEY,
  section_id      uuid         NOT NULL REFERENCES assessment.paper_sections(id) ON DELETE CASCADE,
  ordinal         int          NOT NULL,
  selection       jsonb        NOT NULL,
  marks           numeric(8,2) NOT NULL CHECK (marks > 0),
  negative_marks  numeric(8,2) NOT NULL DEFAULT 0 CHECK (negative_marks >= 0),
  multi_policy    text         CHECK (multi_policy IN ('ALL_OR_NOTHING','PARTIAL')),
  shuffle_options boolean      NOT NULL DEFAULT true,
  UNIQUE (section_id, ordinal),
  CHECK (negative_marks <= marks),
  CHECK (selection->>'kind' IN ('FIXED','POOL'))
);

-- AD-14 / PRD EXM-4: the candidate set of every POOL item, materialized when the paper is frozen.
CREATE TABLE assessment.paper_pool_members (
  paper_item_id uuid NOT NULL REFERENCES assessment.paper_items(id) ON DELETE CASCADE,
  question_id   uuid NOT NULL REFERENCES assessment.questions(id),
  PRIMARY KEY (paper_item_id, question_id)
);
