package demo;

import static demo.Store.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.*;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;

@Component
@Profile("p1")
@EnableScheduling
class RunWorker {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final DeepSeek client;
    private final Versions versions;
    private final ObjectMapper json;
    private final Diffs diffs;
    private final Feedback feedback;
    private volatile Long active;

    RunWorker(JdbcTemplate db,TransactionTemplate tx,DeepSeek client,Versions versions,ObjectMapper json,
              Diffs diffs,Feedback feedback) {
        this.db=db;
        this.tx=tx;
        this.client=client;
        this.versions=versions;
        this.json=json;
        this.diffs=diffs;
        this.feedback=feedback;
    }

    private record Job(long oid,long rid,String task,JsonNode snapshot) {}

    @Scheduled(fixedDelay=350)
    void poll() {
        Job job=tx.execute(status->db.query("""
            with next as (
                select id from generation_run where status='QUEUED'
                order by created_at,id limit 1 for update skip locked
            )
            update generation_run r set status='RUNNING',updated_at=clock_timestamp()
            from next where r.id=next.id returning r.ontology_id,r.id,r.task,r.snapshot
            """,(rs,i)->new Job(rs.getLong(1),rs.getLong(2),rs.getString(3),parseJson(rs.getString(4))))
            .stream().findFirst().orElse(null));
        if (job==null) return;
        active=job.rid();
        try { execute(job); }
        finally { active=null; }
    }

    @Scheduled(fixedDelay=30000)
    void heartbeat() {
        Long rid=active;
        if (rid!=null)
            db.update("update generation_run set updated_at=clock_timestamp() where id=? and status='RUNNING'",rid);
    }

    @Scheduled(fixedDelay=15000)
    void recover() {
        var lost=db.query("""
            select ontology_id,id,task from generation_run
            where status='RUNNING' and updated_at<now()-interval '300 seconds'
            """,(rs,i)->new Job(rs.getLong(1),rs.getLong(2),rs.getString(3),null));
        for (var job:lost)
            finish(job,null,null,null,new Finding("ERROR","WORKER_LOST","","任务心跳中断，请检查后重新提交"));
    }

    private void execute(Job job) {
        ObjectNode usage=JsonNodeFactory.instance.objectNode();
        Finding error;
        try {
            JsonNode response=client.call(job.snapshot());
            // Keep counts only. Never persist upstream messages, reasoning or error bodies.
            for (String field:List.of("prompt_tokens","completion_tokens","total_tokens",
                    "prompt_cache_hit_tokens","prompt_cache_miss_tokens")) {
                var count=response.path("usage").path(field);
                if (count.isIntegralNumber() && count.canConvertToLong() && count.longValue()>=0)
                    usage.set(field,count);
            }
            var content=DeepSeek.content(response);
            var refs=job.snapshot().required("refs");
            if (job.task().equals("CLARIFY")) {
                checkQuestions(content,refs);
                finish(job,content,null,usage,null);
            } else {
                var context=json.createObjectNode();
                var fragments=context.putArray("fragments");
                refs.fieldNames().forEachRemaining(id->fragments.addObject().put("id",id));
                var coverage=content instanceof ObjectNode obj ? obj.remove("coverage") : null;
                if(job.snapshot().path("promptVersion").asText().equals("v2.1")&&!content.has("schemaVersion"))
                    throw invalid("/schemaVersion");
                var warnings=new Validation().check(content,context);
                reviewCoverage(job.snapshot().path("knowledge"),coverage,content,warnings);
                var model=Codec.roundTrip(content,warnings,job.snapshot().required("namespace").asText());
                if (job.task().equals("REVISE") && diffs.unchanged(job.oid(),
                        id(job.snapshot().at("/request/baseVersionId").asText()),job.snapshot(),model.model())) {
                    var notes=new ArrayList<>(model.findings());
                    notes.add(new Finding("WARNING","NO_CHANGE","","本轮模型和依据均未变化，请复核"));
                    model=new Preview(model.model(),model.turtle(),notes);
                }
                finish(job,null,model,usage,null);
            }
            return;
        } catch (Problem e) {
            error=e.finding;
        } catch (Validation.Invalid e) {
            error=new Finding("ERROR",e.code,e.path,e.getMessage());
        } catch (RuntimeException e) {
            error=new Finding("ERROR","RESULT_FAILED","","生成结果无法校验或保存，请检查模型配置");
        }
        finish(job,null,null,usage,error);
    }

    static void reviewCoverage(JsonNode hints,JsonNode coverage,JsonNode model,List<Finding> findings) {
        var addresses=Rules.entries(model);
        if(coverage!=null) {
            if(!coverage.isObject()) throw invalid("/coverage");
            coverage.fields().forEachRemaining(e->{
                if(!hints.has(e.getKey())||!e.getValue().isTextual()) throw invalid("/coverage");
            });
        }
        hints.fields().forEachRemaining(e->{
            var id=e.getKey();
            String target=coverage==null?"":coverage.path(id).asText();
            var row=addresses.get(target);
            var source=id.substring(0,id.lastIndexOf('#'));
            boolean linked=row!=null && java.util.stream.StreamSupport.stream(row.path("evidenceIds").spliterator(),false).anyMatch(v->source.equals(v.asText()));
            findings.add(new Finding(linked?"INFO":"WARNING",linked?"KNOWLEDGE_LINKED":"KNOWLEDGE_GAP",
                "/coverage/"+id,e.getValue().asText()+" · "+(linked?"已关联 "+target+"，请核对语义":
                    "未覆盖 "+(target.startsWith("?")?target.substring(1):""))));
        });
    }

    static void checkQuestions(JsonNode root,JsonNode refs) {
        fields(root,"","questions");
        var questions=root.path("questions");
        if (!questions.isArray() || questions.size()>5) throw invalid("/questions");
        var ids=new HashSet<String>();
        int i=0;
        for (var q:questions) {
            String path="/questions/"+i++;
            fields(q,path,"questionId","question","reason","options","evidenceIds");
            String key=q.path("questionId").asText();
            if (!key.matches("[A-Za-z][A-Za-z0-9.]*") || !ids.add(key)) throw invalid(path+"/questionId");
            for (String f:List.of("question","reason"))
                if (!q.path(f).isTextual() || q.get(f).asText().isBlank()) throw invalid(path+"/"+f);
            for (String f:List.of("options","evidenceIds")) {
                var list=q.path(f);
                if (!list.isArray() || f.equals("options") && list.size()>5) throw invalid(path+"/"+f);
                var seen=new HashSet<String>();
                int j=0;
                for (var value:list) {
                    String at=path+"/"+f+"/"+j++;
                    if (!value.isTextual() || value.asText().isBlank() || !seen.add(value.asText())) throw invalid(at);
                    if (f.equals("evidenceIds") && !refs.has(value.asText()))
                        throw fail(422,"INVALID_EVIDENCE",at,"问题引用了本次输入之外的证据");
                }
            }
        }
    }

    private void finish(Job job,JsonNode questions,Preview model,JsonNode usage,Finding error) {
        tx.executeWithoutResult(status->{
            db.queryForObject("select id from ontology where id=? for update",Long.class,job.oid());
            var locked=db.queryForList("""
                select findings from generation_run where id=? and ontology_id=? and status='RUNNING'
                and (? or updated_at<now()-interval '300 seconds') for update
                """,job.rid(),job.oid(),job.snapshot()!=null);
            if (locked.isEmpty()) return;
            var findings=(ArrayNode)parseJson(locked.getFirst().get("findings").toString());
            if (model!=null) {
                versions.save(job.oid(),job.rid(),model);
                findings.addAll((ArrayNode)json.valueToTree(model.findings()));
            }
            if (job.task().equals("REVISE")) feedback.finish(job.oid(),job.rid(),error==null);
            if (error!=null) findings.add((JsonNode)json.valueToTree(error));
            db.update("""
                update generation_run set status=?,questions=?::jsonb,findings=?::jsonb,
                  usage_json=?::jsonb,updated_at=clock_timestamp() where id=?
                """,error==null?"SUCCEEDED":"FAILED",questions==null?null:questions.toString(),
                findings.toString(),usage==null || usage.isEmpty()?null:usage.toString(),job.rid());
            db.update("update ontology set updated_at=clock_timestamp() where id=?",job.oid());
        });
    }
}
