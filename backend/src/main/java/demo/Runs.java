package demo;

import static demo.Store.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

@RestController
@RequestMapping("/api/v1/ontologies/{ontologyId}")
@Profile("p1")
class Runs {
    private final JdbcTemplate db;
    private final Store store;
    private final Inputs inputs;
    private final DeepSeek client;
    private final Feedback feedback;

    Runs(JdbcTemplate db, Store store, Inputs inputs, DeepSeek client, Feedback feedback) {
        this.db=db;
        this.store=store;
        this.inputs=inputs;
        this.client=client;
        this.feedback=feedback;
    }

    private static int revision(JsonNode n,String path) {
        var rev=n.path("revision");
        if (!rev.isIntegralNumber() || !rev.canConvertToInt() || rev.intValue()<1) throw invalid(path+"/revision");
        return rev.intValue();
    }

    private static String reference(JsonNode n,String field,String path) {
        var value=n.path(field);
        if (!value.isTextual()) throw invalid(path+"/"+field);
        try { id(value.textValue()); }
        catch (Problem e) { throw invalid(path+"/"+field); }
        return value.textValue();
    }

    // Construct canonical objects in lexical key order. Array order is part of the request.
    static ObjectNode request(byte[] data) {
        var n=body(data,"revision","task","baseVersionId","feedback","contextMode","staged","harness");
        String task=n.path("task").asText();
        if (!Set.of("CLARIFY","GENERATE","REVISE","INCREMENT").contains(task)) throw invalid("/task");
        var result=JsonNodeFactory.instance.objectNode();
        if (n.has("harness") && (!Set.of("GENERATE","INCREMENT").contains(task) || !n.get("harness").isBoolean()
                || n.path("harness").asBoolean() && n.path("staged").asBoolean())) throw invalid("/harness");
        if (n.has("staged") && (!task.equals("GENERATE") || !n.get("staged").isBoolean())) throw invalid("/staged");
        if (!task.equals("INCREMENT") && n.has("contextMode")) throw invalid("/contextMode");
        if (task.equals("REVISE")) {
            result.put("baseVersionId",reference(n,"baseVersionId",""));
            if (!n.path("feedback").isArray()) throw invalid("/feedback");
            var selected=result.putArray("feedback");
            for (var item:n.get("feedback")) {
                String path="/feedback/"+selected.size();
                fields(item,path,"feedbackId","revision");
                selected.addObject().put("feedbackId",reference(item,"feedbackId",path))
                    .put("revision",revision(item,path));
            }
        } else if (task.equals("INCREMENT")) {
            fields(n,"","revision","task","baseVersionId","contextMode","harness");
            if (n.path("harness").asBoolean()) result.put("harness",true);
            if (n.has("contextMode")) {
                String mode=required(n,"contextMode",8);
                if (!Set.of("AUTO","FULL","LOCAL").contains(mode)) throw invalid("/contextMode");
                result.put("contextMode",mode);
            }
            result.put("baseVersionId",reference(n,"baseVersionId",""));
        } else {
            fields(n,"","revision","task","staged","harness");
            if (n.path("harness").asBoolean()) result.put("harness",true);
            if (n.path("staged").asBoolean()) result.put("staged",true);
        }
        return result.put("revision",revision(n,"")).put("task",task);
    }

    static String hash(ObjectNode request) {
        try {
            byte[] bytes=request.toString().getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private ObjectNode prepare(long oid,ObjectNode request,boolean submit) {
        store.lock(oid);
        if (submit && db.queryForObject("""
            SELECT EXISTS(SELECT FROM markdown_job j JOIN knowledge_source s ON s.id=j.source_id
                WHERE s.ontology_id=? AND s.deleted_at IS NULL AND j.status IN ('QUEUED','RUNNING'))
            """,Boolean.class,oid))
            throw fail(409,"PARSE_ACTIVE","","资料正在后台解析，请完成后再提交建模任务");
        return inputs.snapshot(oid,request,submit);
    }

    @PostMapping("/context-estimates")
    @Transactional
    public ObjectNode estimate(@PathVariable String ontologyId,@RequestBody(required=false) byte[] data) {
        return (ObjectNode)prepare(id(ontologyId),request(data),false).get("budget");
    }

    @PostMapping("/runs")
    @Transactional
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ObjectNode submit(@PathVariable String ontologyId,
            @RequestHeader("Idempotency-Key") String key,@RequestBody(required=false) byte[] data) {
        long oid=id(ontologyId);
        if (!key.matches("[A-Za-z0-9_-]{1,64}")) throw fail(400,"INVALID_SHAPE","","请求键格式错误");
        // Acquire the parent before looking up the key. A concurrent retry waits for
        // the first commit and can replay it even while the worker is running.
        if (db.queryForList("select id from ontology where id=? and deleted_at is null for update",Long.class,oid).isEmpty())
            throw missing();
        var req=request(data);
        String digest=hash(req);
        var prior=db.queryForList("select id,request_hash from generation_run where ontology_id=? and request_key=?",oid,key);
        if (!prior.isEmpty()) {
            if (!digest.equals(prior.getFirst().get("request_hash")))
                throw fail(409,"IDEMPOTENCY_CONFLICT","","该请求键已用于其他请求");
            return get(ontologyId,prior.getFirst().get("id").toString());
        }
        ObjectNode snapshot=prepare(oid,req,true);
        if (!snapshot.at("/budget/fits").asBoolean())
            throw fail(422,"CONTEXT_LIMIT_EXCEEDED","","本次输入超过上下文上限，请减少所选资料");
        client.check(snapshot);
        Long base=req.has("baseVersionId") ? id(req.get("baseVersionId").asText()) : null;
        Long rid=db.queryForObject("""
            insert into generation_run(ontology_id,task,request_key,request_hash,snapshot,findings,base_version_id)
            values (?,?,?,?,?::jsonb,?::jsonb,?) returning id
            """,Long.class,oid,req.get("task").asText(),key,digest,snapshot.toString(),
            snapshot.at("/budget/findings").toString(),base);
        if (req.path("task").asText().equals("REVISE")) feedback.bind(oid,rid,snapshot.required("feedback"));
        db.update("update ontology set updated_at=clock_timestamp() where id=?",oid);
        return get(ontologyId,rid.toString());
    }

    @PostMapping("/runs/{runId}/stop")
    @Transactional
    public ObjectNode stop(@PathVariable String ontologyId,@PathVariable String runId) {
        int changed=db.update("""
            update generation_run set findings=findings || ?::jsonb
            where ontology_id=? and id=? and status in ('QUEUED','RUNNING')
            and snapshot->'request'->>'harness'='true'
            and not findings @> '[{"code":"STOP_REQUESTED"}]'::jsonb
            """, """
            [{"severity":"INFO","code":"STOP_REQUESTED","path":"","message":"正在停止，已发出的请求可能计费"}]
            """,id(ontologyId),id(runId));
        var result=get(ontologyId,runId);
        if (changed==0 && !result.path("findings").findValuesAsText("code").contains("STOP_REQUESTED"))
            throw fail(409,"NOT_ACTIVE","","没有可停止的自动复核任务");
        return result;
    }

    @GetMapping("/runs/{runId}")
    public ObjectNode get(@PathVariable String ontologyId,@PathVariable String runId) {
        return db.query("""
            select r.id,r.task,r.status,r.findings,r.created_at,r.questions,m.id mid,r.base_version_id,
               r.snapshot->>'modelName' model_name,r.usage_json,
               case when r.status in ('SUCCEEDED','FAILED') then
                   greatest(0,round(extract(epoch from (r.updated_at-r.created_at))*1000))::bigint
               end duration_ms,
               r.snapshot->'request'->'feedback' feedback_refs,
               (r.snapshot->>'goal'=o.goal and
                r.snapshot->'workspace'->'sourceVersionIds'=o.workspace->'sourceVersionIds' and
                r.snapshot->'workspace'->'allowPartial'=o.workspace->'allowPartial') matches
            from generation_run r join ontology o on o.id=r.ontology_id
            left join model_version m on m.run_id=r.id
            where r.ontology_id=? and r.id=? and o.deleted_at is null
            """,(rs,i)->{
                var run=JsonNodeFactory.instance.objectNode().put("runId",rs.getString("id"))
                    .put("task",rs.getString("task")).put("status",rs.getString("status"))
                    .put("createdAt",rs.getTimestamp("created_at").toInstant().toString());
                if (rs.getString("model_name")!=null) run.put("modelName",rs.getString("model_name"));
                if (rs.getObject("duration_ms")!=null) run.put("durationMs",rs.getLong("duration_ms"));
                if (rs.getString("usage_json")!=null) {
                    var raw=parseJson(rs.getString("usage_json"));
                    var usage=JsonNodeFactory.instance.objectNode();
                    for (var field:List.of("prompt","completion","total")) {
                        var count=raw.path(field+"_tokens");
                        if (count.isIntegralNumber() && count.canConvertToLong() && count.longValue()>=0)
                            usage.set(field+"Tokens",count);
                    }
                    if (!usage.isEmpty()) run.set("usage",usage);
                }
                run.set("findings",parseJson(rs.getString("findings")));
                if (rs.getString("base_version_id")!=null) {
                    run.put("baseVersionId",rs.getString("base_version_id"));
                }
                if (rs.getString("feedback_refs")!=null) {
                    var ids=run.putArray("feedbackIds");
                    parseJson(rs.getString("feedback_refs")).forEach(f->ids.add(f.required("feedbackId").asText()));
                }
                if (rs.getString("questions")!=null) {
                    run.set("result",parseJson(rs.getString("questions")));
                    run.put("clarificationMatches",rs.getBoolean("matches"));
                }
                if (rs.getString("mid")!=null) run.put("modelVersionId",rs.getString("mid"));
                return run;
            },id(ontologyId),id(runId)).stream().findFirst().orElseThrow(Store::missing);
    }
}
