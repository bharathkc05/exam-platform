-- PRD QB-8 / PAP-5 (agreed 2026-11-30): banks and papers can be archived (hidden from lists and pickers, still valid
-- wherever they are used) and deleted only while nothing uses them.
ALTER TABLE assessment.question_banks ADD COLUMN archived_at timestamptz;
ALTER TABLE assessment.papers ADD COLUMN archived_at timestamptz;

-- Invariant 5 still holds: a published version never changes. What changes is DELETE: a published or archived
-- version may now be removed only when no paper item, frozen pool or grading override refers to it, i.e. when no exam
-- can have used it (snapshots only pin versions from frozen papers). Anything an exam relies on stays undeletable.
CREATE OR REPLACE FUNCTION assessment.protect_published_question() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    IF OLD.status <> 'DRAFT' AND (
         EXISTS (SELECT 1 FROM assessment.paper_items i WHERE i.selection->>'questionId' = OLD.id::text)
      OR EXISTS (SELECT 1 FROM assessment.paper_pool_members m WHERE m.question_id = OLD.id)
      OR EXISTS (SELECT 1 FROM assessment.grading_overrides g WHERE g.question_id = OLD.id)) THEN
      RAISE EXCEPTION 'published question % is used by a paper and cannot be deleted', OLD.id;
    END IF;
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
