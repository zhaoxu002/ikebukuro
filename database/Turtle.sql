-- Apply once after Increment.sql. Imported candidates are saved synchronously.
BEGIN;
ALTER TABLE generation_run DROP CONSTRAINT generation_run_task_check;
ALTER TABLE generation_run ADD CONSTRAINT generation_run_task_check
 CHECK (task IN ('CLARIFY','GENERATE','REVISE','INCREMENT','IMPORT'));
COMMIT;
