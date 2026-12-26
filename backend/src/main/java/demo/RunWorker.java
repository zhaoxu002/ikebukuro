package demo;

import static demo.Store.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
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
    private static final Logger log=LoggerFactory.getLogger(RunWorker.class);
    private final boolean debugOutput;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final DeepSeek client;
    private final Versions versions;
    private final ObjectMapper json;
    private final Diffs diffs;
    private final Feedback feedback;
    private volatile Long active;

    RunWorker(JdbcTemplate db,TransactionTemplate tx,DeepSeek client,Versions versions,ObjectMapper json,
              Diffs diffs,Feedback feedback,@Value("${IKEBUKURO_LLM_DEBUG:false}") boolean debugOutput) {
        this.debugOutput=debugOutput;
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
            finish(job,null,null,null,null,new Finding("ERROR","WORKER_LOST","","任务心跳中断，请检查后重新提交"));
    }

    private void execute(Job job) {
        ObjectNode usage=JsonNodeFactory.instance.objectNode();
        Finding error;
        String stage="provider";
        try {
            JsonNode response=client.call(job.snapshot());
            // Keep counts only. Never persist upstream messages, reasoning or error bodies.
            for (String field:List.of("prompt_tokens","completion_tokens","total_tokens",
                    "prompt_cache_hit_tokens","prompt_cache_miss_tokens")) {
                var count=response.path("usage").path(field);
                if (count.isIntegralNumber() && count.canConvertToLong() && count.longValue()>=0)
                    usage.set(field,count);
            }
            stage="parse";
            if (debugOutput) {
                var reply=response.at("/choices/0/message/content");
                log.info("LLM run={} task={} chars={} assistant={}",job.rid(),job.task(),
                    reply.asText("").length(),excerpt(reply,16384));
            }
            var content=DeepSeek.content(response);
            stage="questions";
            var refs=job.snapshot().required("refs");
            boolean increment=job.task().equals("INCREMENT");
            if (job.task().equals("CLARIFY") || (increment && !content.path("questions").isEmpty())) {
                checkQuestions(content,refs);
                finish(job,content,null,usage,null,null);
            } else {
                var context=json.createObjectNode();
                var fragments=context.putArray("fragments");
                refs.fieldNames().forEachRemaining(id->fragments.addObject().put("id",id));
                var notes=new ArrayList<Finding>();
                JsonNode delta=null;
                stage="coverage";
                var hints=job.snapshot().path("knowledge");
                var raw=content.path("coverage");
                var coverage=normalizeCoverage(hints,raw,notes);
                if (!notes.isEmpty())
                    log.warn("LLM run={} task={} coverageType={} expected={} received={} accepted={} reason={}",
                        job.rid(),job.task(),raw.getNodeType(),hints.size(),raw.size(),coverage.size(),notes.getFirst().message());
                if (debugOutput) {
                    var ids=json.createArrayNode();
                    hints.fieldNames().forEachRemaining(ids::add);
                    log.info("LLM run={} expectedIds={} coverage={}",job.rid(),excerpt(ids,4096),excerpt(raw,8192));
                }
                stage="intake";
                if (increment) {
                    delta=content;
                    if (delta instanceof ObjectNode obj) obj.set("coverage",coverage);
                    var input=parseJson(job.snapshot().at("/payload/messages/1/content").asText());
                    var visible=(ObjectNode)input.required("baseModel");
                    var full=job.snapshot().has("mergeBase") ? (ObjectNode)job.snapshot().get("mergeBase") : visible;
                    content=ModelDelta.apply(full,delta,refs,notes,
                        full==visible ? null : Rules.entries(visible).keySet());
                } else {
                    var base=job.task().equals("REVISE")
                        ? parseJson(job.snapshot().at("/payload/messages/1/content").asText()).required("baseModel")
                        : MissingNode.getInstance();
                    if (content.has("schemaVersion")) RuleIntake.prepare(content,content,base,refs,false,notes);
                    if (content instanceof ObjectNode obj) obj.remove("coverage");
                }
                if (Set.of("v2.1","v2.2","v2.3").contains(job.snapshot().path("promptVersion").asText())
                    && !content.has("schemaVersion")) throw invalid("/schemaVersion");
                stage="validation";
                var warnings=new Validation().check(content,context);
                warnings.addAll(notes);
                reviewCoverage(hints,coverage,content,warnings);
                stage="projection";
                var model=Codec.roundTrip(content,warnings,job.snapshot().required("namespace").asText());
                if ((increment || job.task().equals("REVISE")) && diffs.unchanged(job.oid(),
                        id(job.snapshot().at("/request/baseVersionId").asText()),job.snapshot(),model.model())) {
                    notes=new ArrayList<>(model.findings());
                    notes.add(new Finding("WARNING","NO_CHANGE","","本轮模型和依据均未变化，请复核"));
                    model=new Preview(model.model(),model.turtle(),notes);
                }
                stage="save";
                finish(job,null,model,usage,delta,null);
                log.info("LLM run={} task={} concepts={} rules={} review={} linked={} gaps={}",job.rid(),job.task(),
                    content.path("concepts").size(),content.path("policies").size()+content.path("constraints").size(),
                    warnings.stream().filter(f->f.review()!=null).count(),
                    warnings.stream().filter(f->f.code().equals("KNOWLEDGE_LINKED")).count(),
                    warnings.stream().filter(f->f.code().equals("KNOWLEDGE_GAP")).count());
            }
            return;
        } catch (Problem e) {
            error=e.finding;
        } catch (Validation.Invalid e) {
            error=new Finding("ERROR",e.code,e.path,e.getMessage());
        } catch (RuntimeException e) {
            log.error("LLM run={} stage={} exception={} location={}",job.rid(),stage,e.getClass().getName(),
                Arrays.stream(e.getStackTrace()).filter(f->f.getClassName().startsWith("demo.")).findFirst().orElse(null));
            error=new Finding("ERROR","RESULT_FAILED","","生成结果无法校验或保存，请检查模型配置");
        }
        log.warn("LLM run={} task={} stage={} code={} path={}",job.rid(),job.task(),stage,error.code(),
            excerpt(TextNode.valueOf(error.path()),256));
        finish(job,null,null,usage,null,error);
    }

    // Keep untrusted output on one log line. Never log the request, headers or reasoning.
    static String excerpt(JsonNode node,int limit) {
        if (node.isMissingNode()) return "MISSING";
        String text=node.toString();
        return text.length()<=limit ? text : text.substring(0,limit)+"…";
    }

    // Coverage is advisory. Only canonical entries may enter the persisted change set.
    static ObjectNode normalizeCoverage(JsonNode hints,JsonNode raw,List<Finding> notes) {
        var result=JsonNodeFactory.instance.objectNode();
        if (!raw.isObject()) {
            if (!raw.isMissingNode() || !hints.isEmpty())
                notes.add(new Finding("WARNING","COVERAGE_IGNORED","/coverage",
                    "知识覆盖应为对象，实际为 "+raw.getNodeType()+"，已按未提供处理"));
            return result;
        }
        int unknown=0,invalid=0;
        var entries=raw.fields();
        while (entries.hasNext()) {
            var entry=entries.next();
            var value=entry.getValue();
            if (!hints.has(entry.getKey())) unknown++;
            else if (!value.isTextual() || value.asText().isBlank() || value.asText().indexOf(0)>=0) invalid++;
            else result.put(entry.getKey(),value.asText().strip());
        }
        if (unknown+invalid>0)
            notes.add(new Finding("WARNING","COVERAGE_IGNORED","/coverage",
                "已忽略 "+unknown+" 个未知知识点编号、"+invalid+" 个无效值，保留 "+result.size()+" 条待核对记录"));
        return result;
    }

    static void reviewCoverage(JsonNode hints,JsonNode coverage,JsonNode model,List<Finding> findings) {
        var addresses=Rules.entries(model);
        hints.fields().forEachRemaining(e->{
            var id=e.getKey();
            String target=coverage.path(id).asText("");
            var row=addresses.get(target);
            var source=id.substring(0,id.lastIndexOf('#'));
            boolean linked=row!=null && java.util.stream.StreamSupport.stream(row.path("evidenceIds").spliterator(),false).anyMatch(v->source.equals(v.asText()));
            String reason=target.isEmpty()?"无有效覆盖记录":target.startsWith("?")?target.substring(1):
                row==null?"找不到目标元素":"目标元素未引用该章节";
            findings.add(new Finding(linked?"INFO":"WARNING",linked?"KNOWLEDGE_LINKED":"KNOWLEDGE_GAP",
                "/coverage/"+id,e.getValue().asText()+" · "+(linked?"已关联 "+target+"，请核对语义":
                    "未覆盖 · "+reason)));
        });
    }

    static void checkQuestions(JsonNode root,JsonNode refs) {
        fields(root,"","questions");
        var questions=root.path("questions");
        if (!questions.isArray()) throw invalid("/questions");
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
        // Validate every ID and citation before collapsing typographical duplicates.
        var seenQuestions=new HashSet<String>();
        var it=questions.elements();
        while (it.hasNext()) {
            String text=it.next().get("question").asText().strip().replaceAll("[?？]+$","").stripTrailing();
            if (!seenQuestions.add(text)) it.remove();
        }
    }

    private void finish(Job job,JsonNode questions,Preview model,JsonNode usage,JsonNode delta,Finding error) {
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
                  usage_json=?::jsonb,delta=?::jsonb,updated_at=clock_timestamp() where id=?
                """,error==null?"SUCCEEDED":"FAILED",questions==null?null:questions.toString(),
                findings.toString(),usage==null || usage.isEmpty()?null:usage.toString(),delta==null?null:delta.toString(),job.rid());
            db.update("update ontology set updated_at=clock_timestamp() where id=?",job.oid());
        });
    }
}
