-- Ontology Model v2 | PostgreSQL 15+ | empty schema, single installation
BEGIN;
CREATE TABLE ontology (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 name varchar(120) NOT NULL CHECK (btrim(name)<>''),
 goal text NOT NULL CHECK (btrim(goal)<>''),
 namespace text NOT NULL UNIQUE CHECK (right(namespace,1)='#'),
 revision integer NOT NULL DEFAULT 1 CHECK (revision>0),
 workspace jsonb NOT NULL DEFAULT '{"sourceVersionIds":[],"allowPartial":false,"decisions":[]}' CHECK (jsonb_typeof(workspace)='object'),
 adopted_version_id bigint,
 created_at timestamptz NOT NULL DEFAULT now(),
 updated_at timestamptz NOT NULL DEFAULT now(),
 deleted_at timestamptz
);
CREATE INDEX ontology_list ON ontology(updated_at DESC,id DESC) WHERE deleted_at IS NULL;
CREATE TABLE knowledge_source (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  ontology_id bigint NOT NULL REFERENCES ontology(id),
  name varchar(255) NOT NULL CHECK (btrim(name) <> ''),
  kind text NOT NULL CHECK (kind IN ('SQL','MARKDOWN')),
  current_version_id bigint,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  deleted_at timestamptz
);
CREATE INDEX source_active ON knowledge_source (ontology_id,updated_at DESC,id DESC)
  WHERE deleted_at IS NULL;

CREATE TABLE knowledge_source_version (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  source_id bigint NOT NULL REFERENCES knowledge_source(id),
  version_no integer NOT NULL CHECK (version_no > 0),
  raw_content text NOT NULL CHECK (length(raw_content)>0),
  content_hash text NOT NULL CHECK (content_hash ~ '^[0-9a-f]{64}$'),
  parsed_content jsonb NOT NULL CHECK (
    (jsonb_typeof(parsed_content->'fragments')='array' AND
     jsonb_typeof(parsed_content->'issues')='array') IS TRUE),
  parse_status text NOT NULL CHECK (parse_status IN ('SUCCESS','PARTIAL','FAILED')),
  parser_version varchar(80) NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (source_id, version_no),
  UNIQUE (source_id, id)
);
ALTER TABLE knowledge_source ADD CONSTRAINT current_belongs_to_source
  FOREIGN KEY (id,current_version_id) REFERENCES knowledge_source_version(source_id,id);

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

CREATE TABLE generation_run (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  ontology_id bigint NOT NULL REFERENCES ontology(id),
  task text NOT NULL CHECK (task IN ('CLARIFY','GENERATE','REVISE','INCREMENT','IMPORT')),
  base_version_id bigint,
  questions jsonb,
  delta jsonb,
  UNIQUE(ontology_id,id),
  CONSTRAINT run_base_required CHECK ((task IN ('REVISE','INCREMENT')) = (base_version_id IS NOT NULL)),
  request_key varchar(64) NOT NULL CHECK (request_key ~ '^[A-Za-z0-9_-]{1,64}$'),
  request_hash text NOT NULL CHECK (request_hash ~ '^[0-9a-f]{64}$'),
  snapshot jsonb NOT NULL CHECK (jsonb_typeof(snapshot)='object'),
  status text NOT NULL DEFAULT 'QUEUED' CHECK (status IN ('QUEUED','RUNNING','SUCCEEDED','FAILED')),
  findings jsonb NOT NULL DEFAULT '[]' CHECK (jsonb_typeof(findings)='array'),
  usage_json jsonb,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (ontology_id,request_key)
);
CREATE INDEX run_queue ON generation_run (created_at,id) WHERE status='QUEUED';
CREATE INDEX run_history ON generation_run (ontology_id,id DESC);
CREATE TABLE model_version (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  ontology_id bigint NOT NULL REFERENCES ontology(id),
  run_id bigint NOT NULL UNIQUE,
  UNIQUE(ontology_id,id),
  FOREIGN KEY(ontology_id,run_id) REFERENCES generation_run(ontology_id,id),
  turtle text NOT NULL CHECK (length(turtle)>0),
  evidence_map jsonb NOT NULL CHECK (jsonb_typeof(evidence_map)='object'),
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX one_active_run ON generation_run(ontology_id)
 WHERE status IN ('QUEUED','RUNNING');
ALTER TABLE generation_run ADD CONSTRAINT valid_question_result CHECK (
 ((task='CLARIFY' AND status='SUCCEEDED') OR questions IS NULL OR (task='INCREMENT' AND status='SUCCEEDED'))
 AND (task<>'CLARIFY' OR status<>'SUCCEEDED' OR questions IS NOT NULL)
 AND (questions IS NULL OR jsonb_typeof(questions)='object'));
ALTER TABLE generation_run ADD FOREIGN KEY(ontology_id,base_version_id)
 REFERENCES model_version(ontology_id,id);
ALTER TABLE ontology ADD FOREIGN KEY(id,adopted_version_id)
 REFERENCES model_version(ontology_id,id);
CREATE INDEX model_history ON model_version(ontology_id,id DESC);
CREATE TABLE feedback (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 ontology_id bigint NOT NULL,
 base_version_id bigint NOT NULL,
 target text NOT NULL CHECK (target ~ '^(MODEL|K/[A-Za-z][A-Za-z0-9_]*|I/[A-Za-z][A-Za-z0-9_]*/[A-Za-z][A-Za-z0-9_]*)$'),
 body text NOT NULL CHECK(btrim(body)<>''),
 revision integer NOT NULL DEFAULT 1 CHECK(revision>0),
 status text NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT','LOCKED','SUBMITTED','WITHDRAWN')),
 run_id bigint,
 created_at timestamptz NOT NULL DEFAULT now(),
 updated_at timestamptz NOT NULL DEFAULT now(),
 CHECK ((status IN ('LOCKED','SUBMITTED'))=(run_id IS NOT NULL)),
 FOREIGN KEY(ontology_id,base_version_id) REFERENCES model_version(ontology_id,id)
);
ALTER TABLE generation_run ADD UNIQUE (ontology_id,base_version_id,id);
ALTER TABLE feedback ADD FOREIGN KEY(ontology_id,base_version_id,run_id)
 REFERENCES generation_run(ontology_id,base_version_id,id);
CREATE INDEX feedback_by_version ON feedback(ontology_id,base_version_id,status,id);
COMMIT;
