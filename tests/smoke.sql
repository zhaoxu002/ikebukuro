-- Fresh database only. Run immediately after schema, with ON_ERROR_STOP enabled.
BEGIN;
INSERT INTO ontology(name,goal,namespace) VALUES ('采购','交付','https://example.org/a#'),('另一个','隔离','https://example.org/b#');
INSERT INTO knowledge_source(ontology_id,name,kind) VALUES (1,'a.sql','SQL');
INSERT INTO knowledge_source_version(source_id,version_no,raw_content,content_hash,parsed_content,parse_status,parser_version)
 SELECT 1,v,t,repeat('a',64),'{"fragments":[],"issues":[]}'::jsonb,'FAILED','test' FROM (VALUES (1,'old'),(2,'new')) AS x(v,t);
UPDATE knowledge_source SET current_version_id=2,deleted_at=now() WHERE id=1;
INSERT INTO generation_run(ontology_id,task,request_key,request_hash,snapshot,status)
 VALUES (1,'GENERATE','k1',repeat('a',64),'{"sourceVersionIds":["1"]}','SUCCEEDED');
INSERT INTO model_version(ontology_id,run_id,turtle,evidence_map) VALUES(1,1,'# smoke','{}');
UPDATE ontology SET adopted_version_id=1 WHERE id=1;
INSERT INTO feedback(ontology_id,base_version_id,target,body) VALUES(1,1,'MODEL','补充');
INSERT INTO generation_run(ontology_id,task,base_version_id,request_key,request_hash,snapshot)
 VALUES(1,'REVISE',1,'k2',repeat('a',64),'{}');
UPDATE feedback SET status='LOCKED',run_id=2 WHERE id=1;
DO $$ BEGIN
 IF (SELECT raw_content FROM knowledge_source_version WHERE id=(SELECT (snapshot->'sourceVersionIds'->>0)::bigint FROM generation_run WHERE id=1)) IS DISTINCT FROM 'old' THEN RAISE EXCEPTION 'history'; END IF;
 BEGIN UPDATE ontology SET adopted_version_id=1 WHERE id=2; RAISE EXCEPTION 'wrong ownership'; EXCEPTION WHEN foreign_key_violation THEN NULL; END;
 BEGIN INSERT INTO generation_run(ontology_id,task,request_key,request_hash,snapshot) VALUES(1,'GENERATE','k3',repeat('a',64),'{}'); RAISE EXCEPTION 'parallel'; EXCEPTION WHEN unique_violation THEN NULL; END;
 BEGIN UPDATE feedback SET run_id=NULL WHERE id=1; RAISE EXCEPTION 'lost lock'; EXCEPTION WHEN check_violation THEN NULL; END;
END $$;
UPDATE generation_run SET status='FAILED' WHERE id=2;
UPDATE feedback SET status='DRAFT',run_id=NULL,revision=revision+1 WHERE id=1;
SELECT 'PG_PASS' WHERE EXISTS(SELECT 1 FROM ontology WHERE adopted_version_id=1);
ROLLBACK;
