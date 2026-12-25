package demo;

import static demo.Store.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("p1")
@RequestMapping("/api/v1/ontologies/{ontologyId}")
@Transactional(readOnly=true)
class Versions {
    private final JdbcTemplate db;
    private final Store store;
    private final Ontologies ontologies;

    Versions(JdbcTemplate db, Store store, Ontologies ontologies) {
        this.db=db;
        this.store=store;
        this.ontologies=ontologies;
    }

    // Called inside the worker's transaction while it owns the ontology and run locks.
    @Transactional(propagation=Propagation.MANDATORY)
    public long save(long oid,long rid,Preview preview) {
        return db.queryForObject("""
            insert into model_version(ontology_id,run_id,turtle,evidence_map)
            values (?,?,?,?::jsonb) returning id
            """,Long.class,oid,rid,preview.turtle(),Codec.evidenceMap(preview.model()).toString());
    }

    private static final String VISIBLE_MODELS="""
        from model_version m
        join generation_run r on r.id=m.run_id and r.ontology_id=m.ontology_id
        join ontology o on o.id=m.ontology_id
        where o.id=? and o.deleted_at is null and r.status='SUCCEEDED'
        """;

    @GetMapping("/model-versions")
    public List<ObjectNode> history(@PathVariable String ontologyId) {
        long oid=id(ontologyId);
        store.visible(oid);
        return db.query("""
            select m.id, m.run_id, r.base_version_id, m.created_at,
                   m.id=o.adopted_version_id as adopted,
                   (o.goal is distinct from r.snapshot->>'goal'
                    or o.workspace is distinct from r.snapshot->'workspace') as needs_review
            """+VISIBLE_MODELS+" order by m.created_at desc, m.id desc",(rs,i)->{
                var item=JsonNodeFactory.instance.objectNode()
                    .put("modelVersionId",rs.getString("id"))
                    .put("runId",rs.getString("run_id"))
                    .put("adopted",rs.getBoolean("adopted"))
                    .put("needsReview",rs.getBoolean("needs_review"))
                    .put("createdAt",rs.getTimestamp("created_at").toInstant().toString());
                String base=rs.getString("base_version_id");
                if (base!=null) item.put("baseVersionId",base);
                return item;
            },oid);
    }

    @GetMapping("/model-versions/{modelVersionId}")
    public ObjectNode get(@PathVariable String ontologyId,@PathVariable String modelVersionId) {
        return db.query("select m.id,m.run_id,m.turtle,m.evidence_map,r.findings,r.snapshot->>'turtleKey' turtle_key,r.task "+VISIBLE_MODELS+" and m.id=?",
            (rs,i)->{
                String turtle=rs.getString("turtle");
                var result=JsonNodeFactory.instance.objectNode()
                    .put("modelVersionId",rs.getString("id")).put("runId",rs.getString("run_id"))
                    .put("turtle",turtle);
                String sourceKey=rs.getString("turtle_key");
                if (sourceKey!=null) {
                    var original=original(id(ontologyId),sourceKey);
                    String raw=original.get("turtleSource").asText();
                    String base=original.get("baseIri").asText();
                    result.put("turtle",rs.getString("task").equals("IMPORT")
                        ? "@base <"+base+"> .\n"+raw
                        : TurtleProjection.export(original,turtle));
                    result.put("turtleOrigin",original.required("versionId").asText());
                }
                result.set("model",Codec.restore(turtle,parseJson(rs.getString("evidence_map"))));
                result.set("findings",parseJson(rs.getString("findings")));
                return result;
            },id(ontologyId),id(modelVersionId)).stream().findFirst().orElseThrow(Store::missing);
    }

    @PostMapping("/model-versions/{modelVersionId}/validate")
    public ObjectNode validateInstances(@PathVariable String ontologyId,@PathVariable String modelVersionId,
                                        @RequestBody byte[] bytes) {
        if(bytes.length>262144) throw invalid("/instances");
        var version=get(ontologyId,modelVersionId);
        var ns=db.queryForObject("select namespace from ontology where id=?",String.class,id(ontologyId));
        return new InstanceCheck(version.get("model"),ns).run(body(bytes,"instances").path("instances"));
    }

    @PostMapping("/model-versions/{modelVersionId}/adopt")
    @Transactional
    public ObjectNode adopt(@PathVariable String ontologyId,@PathVariable String modelVersionId,
                            @RequestBody(required=false) byte[] bytes) {
        long oid=id(ontologyId), mid=id(modelVersionId);
        var revision=body(bytes,"revision").path("revision");
        if (!revision.isIntegralNumber() || !revision.canConvertToInt() || revision.intValue()<1)
            throw invalid("/revision");
        store.lock(oid);
        int current=db.query("select o.revision "+VISIBLE_MODELS+" and m.id=?",
            (rs,i)->rs.getInt(1),oid,mid).stream().findFirst().orElseThrow(Store::missing);
        if (current!=revision.intValue()) throw fail(409,"STALE_REVISION","/revision","本体已更新，请刷新后重试");
        db.update("""
            update ontology set adopted_version_id=?,revision=revision+1,updated_at=clock_timestamp()
            where id=? and adopted_version_id is distinct from ?
            """,mid,oid,mid);
        return ontologies.get(ontologyId);
    }

    @GetMapping("/model-versions/{modelVersionId}/evidence/{evidenceId}")
    public ObjectNode modelEvidence(@PathVariable String ontologyId,@PathVariable String modelVersionId,
                                    @PathVariable String evidenceId) {
        return evidence(id(ontologyId),id(modelVersionId),evidenceId,VISIBLE_MODELS+"""
            and m.id=? and exists (
                select 1 from (
                    select value as ids from jsonb_each(m.evidence_map)
                    union all
                    select f->'review'->'evidenceIds' from jsonb_array_elements(r.findings) f
                    where f->>'code'='RULE_REVIEW'
                ) citations where jsonb_exists(citations.ids,?)
            )
            """);
    }

    @GetMapping("/runs/{runId}/evidence/{evidenceId}")
    public ObjectNode questionEvidence(@PathVariable String ontologyId,@PathVariable String runId,
                                       @PathVariable String evidenceId) {
        return evidence(id(ontologyId),id(runId),evidenceId,"""
            from generation_run r join ontology o on o.id=r.ontology_id
            where o.id=? and o.deleted_at is null and r.id=? and r.status='SUCCEEDED' and r.questions is not null
              and exists (
                select 1 from jsonb_array_elements(r.questions->'questions') q
                where jsonb_exists(q->'evidenceIds',?)
              )
            """);
    }

    private ObjectNode evidence(long oid,long owner,String key,String scope) {
        if (!key.matches("[A-Za-z][A-Za-z0-9.]*"))
            throw fail(400,"INVALID_SHAPE","/evidenceId","证据标识无效");
        // Having a ref in the snapshot alone does not grant access to the source.
        var snapshot=db.query("""
            select jsonb_build_object('ref', r.snapshot->'refs'->(?::text),
                                      'goal', r.snapshot->'goal', 'answers', r.snapshot->'answers')
            """+scope,(rs,i)->parseJson(rs.getString(1)),key,oid,owner,key)
            .stream().findFirst().orElseThrow(Store::missing);
        var ref=snapshot.path("ref");
        var result=JsonNodeFactory.instance.objectNode().put("evidenceId",key);
        return switch (ref.path("kind").asText()) {
            case "GOAL" -> result.put("kind","GOAL").put("quote",ref.path("goal").asText(snapshot.get("goal").asText()));
            case "ANSWER" -> {
                var answer=snapshot.path("answers").path(ref.path("answerIndex").asInt(-1));
                if (!answer.hasNonNull("answer") || !answer.hasNonNull("question")) throw missing();
                yield result.put("kind","ANSWER")
                    .put("quote",answer.get("question").asText()+"\n"+answer.get("answer").asText());
            }
            case "TURTLE" -> result.put("kind","TURTLE")
                .put("quote",original(oid,ref.required("turtleKey").asText()).required("turtleSource").asText());
            case "FILE" -> fileEvidence(oid,ref,result);
            default -> throw missing();
        };
    }

    private JsonNode original(long oid,String key) {
        return db.query("""
            select r.snapshot || jsonb_build_object('internal',m.turtle,'versionId',m.id::text)
            from generation_run r join model_version m on m.ontology_id=r.ontology_id and m.run_id=r.id
            where r.ontology_id=? and r.request_key=? and r.task='IMPORT' and r.status='SUCCEEDED'
            """,(rs,i)->parseJson(rs.getString(1)),oid,key).stream().findFirst().orElseThrow(Store::missing);
    }

    private ObjectNode fileEvidence(long oid, JsonNode ref, ObjectNode result) {
        // Archived sources remain readable only via a previously authorized evidence ID.
        return db.query("""
            select s.kind,s.name,s.id as source_id,v.id as version_id,v.raw_content,f.fragment
            from knowledge_source_version v
            join knowledge_source s on s.id=v.source_id
            join ontology o on o.id=s.ontology_id
            cross join lateral jsonb_array_elements(v.parsed_content->'fragments') f(fragment)
            where o.id=? and o.deleted_at is null and v.id=? and f.fragment->>'localId'=?
            """,(rs,i)->{
                var fragment=parseJson(rs.getString("fragment"));
                var span=fragment.get("span");
                String raw=rs.getString("raw_content");
                result.set("fragment",fragment);
                return result.put("kind",rs.getString("kind")).put("name",rs.getString("name"))
                    .put("sourceId",rs.getString("source_id")).put("versionId",rs.getString("version_id"))
                    .put("quote",raw.substring(span.get("start").intValue(),span.get("end").intValue()));
            },oid,id(ref.path("versionId").asText()),ref.path("localId").asText())
            .stream().findFirst().orElseThrow(Store::missing);
    }
}
