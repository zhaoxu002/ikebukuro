package demo;

import static demo.Store.*;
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

    Runs(JdbcTemplate db, Store store, Inputs inputs, DeepSeek client) {
        this.db=db;
        this.store=store;
        this.inputs=inputs;
        this.client=client;
    }

    private static ObjectNode request(byte[] data) {
        var n=body(data,"revision","task");
        if (!Set.of("CLARIFY","GENERATE").contains(n.path("task").asText())) throw invalid("/task");
        var rev=n.path("revision");
        if (!rev.isIntegralNumber() || !rev.canConvertToInt() || rev.intValue()<1) throw invalid("/revision");
        // Both supported requests have exactly these two scalar fields, in lexical order.
        return JsonNodeFactory.instance.objectNode().put("revision",rev.intValue()).put("task",n.get("task").asText());
    }

    static String hash(ObjectNode request) {
        try {
            byte[] bytes=request.toString().getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private ObjectNode prepare(long oid,ObjectNode request) {
        store.lock(oid);
        return inputs.snapshot(oid,request);
    }

    @PostMapping("/context-estimates")
    @Transactional
    public ObjectNode estimate(@PathVariable String ontologyId,@RequestBody(required=false) byte[] data) {
        return (ObjectNode)prepare(id(ontologyId),request(data)).get("budget");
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
        ObjectNode snapshot=prepare(oid,req);
        if (!snapshot.at("/budget/fits").asBoolean())
            throw fail(422,"CONTEXT_LIMIT_EXCEEDED","","本次输入超过上下文上限，请减少所选资料");
        client.check(snapshot);
        Long rid=db.queryForObject("""
            insert into generation_run(ontology_id,task,request_key,request_hash,snapshot,findings)
            values (?,?,?,?,?::jsonb,?::jsonb) returning id
            """,Long.class,oid,req.get("task").asText(),key,digest,snapshot.toString(),
            snapshot.at("/budget/findings").toString());
        db.update("update ontology set updated_at=clock_timestamp() where id=?",oid);
        return get(ontologyId,rid.toString());
    }

    @GetMapping("/runs/{runId}")
    public ObjectNode get(@PathVariable String ontologyId,@PathVariable String runId) {
        return db.query("""
            select r.id,r.task,r.status,r.findings,r.created_at,r.questions,m.id mid,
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
                run.set("findings",parseJson(rs.getString("findings")));
                if (rs.getString("questions")!=null) {
                    run.set("result",parseJson(rs.getString("questions")));
                    run.put("clarificationMatches",rs.getBoolean("matches"));
                }
                if (rs.getString("mid")!=null) run.put("modelVersionId",rs.getString("mid"));
                return run;
            },id(ontologyId),id(runId)).stream().findFirst().orElseThrow(Store::missing);
    }
}
