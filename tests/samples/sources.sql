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
