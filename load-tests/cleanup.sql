-- Removes everything the load-test seed created (load-tests/seed.js): "Load test …" exams with their attempts,
-- answers, snapshots, scores and proctoring rows; "Load paper …" papers; "Load bank …" banks and questions; LT-* cohorts;
-- and the load.*@example.test / ui.*@example.test accounts. Local and test environments only.
--
-- Run as the schema owner after a backup:
--   docker compose exec -T postgres pg_dump -U exam_owner -Fc exam > backups/before-cleanup.dump
--   docker compose exec -T postgres psql -U exam_owner -d exam -v ON_ERROR_STOP=1 -f - < load-tests/cleanup.sql
--
-- audit.audit_logs is append-only (CLAUDE.md invariant 10) and is left untouched: its rows keep the IDs, and the hash
-- chain stays verifiable. Published questions can only be deleted once no paper refers to them (V15 trigger), so the
-- load papers are removed before their questions.
BEGIN;

CREATE TEMP TABLE c_users ON COMMIT DROP AS
  SELECT id FROM identity.users WHERE email LIKE 'load.%@example.test' OR email LIKE 'ui.%@example.test';
CREATE TEMP TABLE c_exams ON COMMIT DROP AS
  SELECT id FROM delivery.exams WHERE title LIKE 'Load test %' OR owner_id IN (SELECT id FROM c_users);
CREATE TEMP TABLE c_attempts ON COMMIT DROP AS
  SELECT id FROM delivery.exam_attempts
   WHERE exam_id IN (SELECT id FROM c_exams) OR user_id IN (SELECT id FROM c_users);

-- proctoring
DELETE FROM proctoring.review_notes WHERE case_id IN (SELECT id FROM proctoring.review_cases WHERE attempt_id IN (SELECT id FROM c_attempts));
DELETE FROM proctoring.review_cases     WHERE attempt_id IN (SELECT id FROM c_attempts) OR exam_id IN (SELECT id FROM c_exams);
DELETE FROM proctoring.risk_flags       WHERE attempt_id IN (SELECT id FROM c_attempts) OR exam_id IN (SELECT id FROM c_exams);
DELETE FROM proctoring.attempt_risk     WHERE attempt_id IN (SELECT id FROM c_attempts) OR exam_id IN (SELECT id FROM c_exams);
DELETE FROM proctoring.evidence_objects WHERE attempt_id IN (SELECT id FROM c_attempts) OR exam_id IN (SELECT id FROM c_exams);
DELETE FROM proctoring.proctor_messages WHERE attempt_id IN (SELECT id FROM c_attempts) OR exam_id IN (SELECT id FROM c_exams);
DELETE FROM proctoring.attempt_purges   WHERE attempt_id IN (SELECT id FROM c_attempts) OR exam_id IN (SELECT id FROM c_exams);
DELETE FROM proctoring.exam_retention   WHERE exam_id IN (SELECT id FROM c_exams);

-- delivery
DELETE FROM delivery.answer_revisions         WHERE attempt_id IN (SELECT id FROM c_attempts);
DELETE FROM delivery.answers                  WHERE attempt_id IN (SELECT id FROM c_attempts);
DELETE FROM delivery.item_scores              WHERE attempt_id IN (SELECT id FROM c_attempts);
DELETE FROM delivery.score_history            WHERE attempt_id IN (SELECT id FROM c_attempts);
DELETE FROM delivery.late_answer_submissions  WHERE attempt_id IN (SELECT id FROM c_attempts);
DELETE FROM delivery.attempt_time_adjustments WHERE attempt_id IN (SELECT id FROM c_attempts);
DELETE FROM delivery.consents                 WHERE attempt_id IN (SELECT id FROM c_attempts) OR user_id IN (SELECT id FROM c_users);
DELETE FROM delivery.system_checks            WHERE attempt_id IN (SELECT id FROM c_attempts);
DELETE FROM delivery.snapshot_failures        WHERE attempt_id IN (SELECT id FROM c_attempts) OR exam_id IN (SELECT id FROM c_exams);
DELETE FROM delivery.paper_snapshots          WHERE attempt_id IN (SELECT id FROM c_attempts) OR exam_id IN (SELECT id FROM c_exams);
DELETE FROM delivery.exam_attempts            WHERE id IN (SELECT id FROM c_attempts);
DELETE FROM delivery.exam_candidates          WHERE exam_id IN (SELECT id FROM c_exams) OR user_id IN (SELECT id FROM c_users);
DELETE FROM delivery.exam_cohorts             WHERE exam_id IN (SELECT id FROM c_exams);
DELETE FROM delivery.exam_owners              WHERE exam_id IN (SELECT id FROM c_exams) OR user_id IN (SELECT id FROM c_users);
DELETE FROM delivery.proctor_assignments      WHERE exam_id IN (SELECT id FROM c_exams);
DELETE FROM delivery.exams                    WHERE id IN (SELECT id FROM c_exams);

-- assessment (papers first, so their questions are no longer referenced)
DELETE FROM assessment.grading_overrides WHERE exam_id IN (SELECT id FROM c_exams);
DELETE FROM assessment.papers            WHERE owner_id IN (SELECT id FROM c_users);
DELETE FROM assessment.questions         WHERE bank_id IN (SELECT id FROM assessment.question_banks WHERE owner_id IN (SELECT id FROM c_users));
DELETE FROM assessment.question_banks    WHERE owner_id IN (SELECT id FROM c_users);

-- identity
DELETE FROM identity.cohort_members  WHERE user_id IN (SELECT id FROM c_users)
                                        OR cohort_id IN (SELECT id FROM identity.cohorts WHERE code LIKE 'LT-%');
DELETE FROM identity.cohorts         WHERE code LIKE 'LT-%';
DELETE FROM infra.idempotency_keys   WHERE user_id IN (SELECT id FROM c_users);
DELETE FROM identity.refresh_tokens  WHERE user_id IN (SELECT id FROM c_users);
DELETE FROM identity.action_tokens   WHERE user_id IN (SELECT id FROM c_users);
DELETE FROM identity.privacy_requests WHERE user_id IN (SELECT id FROM c_users);
DELETE FROM identity.users           WHERE id IN (SELECT id FROM c_users);

COMMIT;
