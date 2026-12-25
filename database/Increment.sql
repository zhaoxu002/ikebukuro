-- Run once against the existing P4 schema before starting an increment-capable worker.
BEGIN;
ALTER TABLE generation_run
 ADD COLUMN delta jsonb,
 DROP CONSTRAINT generation_run_task_check,
 DROP CONSTRAINT generation_run_check,
 DROP CONSTRAINT valid_question_result;
ALTER TABLE generation_run
 ADD CONSTRAINT generation_run_task_check CHECK (task IN ('CLARIFY','GENERATE','REVISE','INCREMENT')),
 ADD CONSTRAINT run_base_required CHECK ((task IN ('REVISE','INCREMENT')) = (base_version_id IS NOT NULL));
ALTER TABLE generation_run ADD CONSTRAINT valid_question_result CHECK (
 ((task='CLARIFY' AND status='SUCCEEDED') OR questions IS NULL OR (task='INCREMENT' AND status='SUCCEEDED'))
 AND (task<>'CLARIFY' OR status<>'SUCCEEDED' OR questions IS NOT NULL)
 AND (questions IS NULL OR jsonb_typeof(questions)='object'));
COMMIT;
