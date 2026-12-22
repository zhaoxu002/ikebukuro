-- Apply once to existing databases before starting the upgraded backend.
BEGIN;
CREATE TABLE markdown_job (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  source_id bigint NOT NULL,
  input_id bigint NOT NULL,
  output_id bigint,
  status text NOT NULL DEFAULT 'QUEUED' CHECK (status IN ('QUEUED','RUNNING','SUCCEEDED','FAILED')),
  error_message text,
  updated_at timestamptz NOT NULL DEFAULT now(),
  FOREIGN KEY (source_id,input_id) REFERENCES knowledge_source_version(source_id,id),
  FOREIGN KEY (source_id,output_id) REFERENCES knowledge_source_version(source_id,id),
  CHECK ((status='SUCCEEDED') = (output_id IS NOT NULL)),
  CHECK ((status='FAILED') = (error_message IS NOT NULL))
);
CREATE UNIQUE INDEX markdown_active ON markdown_job(source_id) WHERE status IN ('QUEUED','RUNNING');
CREATE INDEX markdown_latest ON markdown_job(source_id,id DESC);
CREATE INDEX markdown_pending ON markdown_job(id) WHERE status='QUEUED';
COMMIT;
