package demo;

import static demo.Store.*;
import static java.nio.charset.StandardCharsets.UTF_8;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Called under the ontology row lock, both for estimates and for admission to the queue. */
@Component
@Profile("p1")
class Inputs {
    private final JdbcTemplate db;
    private final InputsPrompt prompt;
    private final String model;
    private final int contextLimit, outputLimit;

    private final Feedback feedback;
    private final Diffs diffs;

    Inputs(JdbcTemplate db,Feedback feedback,Diffs diffs, @Value("${DEEPSEEK_MODEL:deepseek-flash}") String model,
           @Value("${DEEPSEEK_CONTEXT_LIMIT:131072}") int contextLimit,
           @Value("${DEEPSEEK_OUTPUT_LIMIT:24576}") int outputLimit) throws IOException {
        if (contextLimit<1 || outputLimit<1) throw new IllegalArgumentException("Invalid deployment token limits");
        this.db=db;
        this.feedback=feedback;
        this.diffs=diffs;
        this.prompt=new InputsPrompt();
        this.model=model;
        this.contextLimit=Math.min(131072,contextLimit);
        this.outputLimit=outputLimit;
    }

    ObjectNode snapshot(long oid,ObjectNode request,boolean submit) {
        String task=request.path("task").asText();
        if (!Set.of("CLARIFY","GENERATE","REVISE").contains(task)) throw invalid("/task");
        var rows=db.queryForList("""
            SELECT goal,namespace,revision,workspace FROM ontology WHERE id=? AND deleted_at IS NULL
            """,oid);
        if (rows.isEmpty()) throw missing();
        var row=rows.getFirst();
        if (request.path("revision").asInt()!=(int)row.get("revision"))
            throw fail(409,"STALE_REVISION","/revision","本体已更新，请刷新后重试");
        String goal=(String)row.get("goal");
        JsonNode ws=parseJson(row.get("workspace").toString());
        var snap=JsonNodeFactory.instance.objectNode().put("namespace",(String)row.get("namespace"))
            .put("goal",goal).put("modelName",model).put("promptVersion","v2.1").put("formatterVersion","compact-1");
        snap.set("workspace",ws);
        snap.set("request",request.deepCopy());
        snap.putArray("feedback");
        var refs=snap.putObject("refs");
        refs.putObject("G1").put("kind","GOAL");
        var input=JsonNodeFactory.instance.objectNode();
        input.putObject("goal").put("id","G1").put("text",goal);
        files(oid,ws,refs,input.putArray("fragments"));
        var hints=snap.putObject("knowledge");
        for(var fragment:input.get("fragments")) {
            int n=0;
            for(var hint:fragment.path("knowledgeHints"))
                hints.set(fragment.get("id").asText()+"#"+n++,hint.isObject() ? hint.required("statement") : hint);
        }
        var answers=snap.putArray("answers");
        var sent=input.putArray("answers");
        if (!task.equals("CLARIFY")) {
            answers(oid,goal,ws,answers);
            for (int i=0;i<answers.size();i++) {
                String key="A"+(i+1);
                refs.putObject(key).put("kind","ANSWER").put("answerIndex",i);
                sent.addObject().put("id",key).setAll((ObjectNode)answers.get(i));
            }
        }
        int reserved=Math.min(task.equals("CLARIFY")?4096:24576,outputLimit);
        var warnings=JsonNodeFactory.instance.arrayNode();
        if (task.equals("REVISE")) {
            long base=id(request.required("baseVersionId").asText());
            var changed=db.queryForList("""
                select (o.goal is distinct from r.snapshot->>'goal'
                     or o.workspace is distinct from r.snapshot->'workspace')
                from ontology o join model_version m on m.ontology_id=o.id
                join generation_run r on r.id=m.run_id and r.ontology_id=o.id
                where o.id=? and m.id=? and r.status='SUCCEEDED' and o.deleted_at is null
                """,Boolean.class,oid,base);
            if (changed.isEmpty()) throw missing();
            var selected=feedback.select(oid,base,request.required("feedback"),submit);
            if (selected.isEmpty() && !changed.getFirst())
                throw fail(422,"NOTHING_TO_REVISE","/feedback","请选择意见或先修改建模输入");
            snap.set("feedback",selected);
            input.set("baseModel",diffs.remap(oid,base,snap,warnings));
            var notes=input.putArray("feedback");
            for (var note:selected)
                notes.addObject().put("target",note.required("target").asText()).put("text",note.required("text").asText());
        }
        var body=prompt.payload(model,task,reserved,input);
        snap.set("payload",body);
        var estimate=budget(body);
        ((ArrayNode)estimate.get("findings")).addAll(warnings);
        snap.set("budget",estimate);
        return snap;
    }

    ObjectNode extractionRequest(String system,ObjectNode input) {
        var payload=InputsPrompt.chat(model,system,Math.min(8192,outputLimit),input);
        if (!budget(payload).path("fits").asBoolean())
            throw fail(422,"CONTEXT_LIMIT","/content","超出智能解析上下文，请拆分文档或选择静态解析");
        return JsonNodeFactory.instance.objectNode().set("payload",payload);
    }

    ObjectNode budget(ObjectNode body) {
        long bytes=body.toString().getBytes(UTF_8).length;
        int reserved=body.get("max_tokens").intValue();
        var budget=JsonNodeFactory.instance.objectNode().put("inputTokens",bytes+1024)
            .put("contextLimit",contextLimit).put("outputLimit",outputLimit)
            .put("reservedOutput",reserved).put("fits",bytes+1024+reserved<=contextLimit);
        budget.putArray("findings").addObject().put("severity","WARNING")
            .put("code","ESTIMATE_APPROXIMATE").put("path","")
            .put("message","按完整请求的 UTF-8 字节数加 1024 估算，实际用量以模型返回为准");
        return budget;
    }

    private void files(long oid,JsonNode ws,ObjectNode refs,ArrayNode target) {
        var versions=ws.required("sourceVersionIds");
        Set<Long> sources=new HashSet<>();
        for (int index=0;index<versions.size();index++) {
            String path="/workspace/sourceVersionIds/"+index;
            String version=versions.get(index).asText();
            // Read only the pinned version. The latest upload may be different or unusable.
            var rows=db.queryForList("""
                SELECT v.source_id,v.parse_status,v.parsed_content,v.raw_content FROM knowledge_source_version v
                JOIN knowledge_source s ON s.id=v.source_id
                WHERE s.ontology_id=? AND s.deleted_at IS NULL AND v.id=?
                """,oid,id(version));
            if (rows.isEmpty()) throw missing();
            var row=rows.getFirst();
            if (!sources.add((Long)row.get("source_id")))
                throw fail(422,"DUPLICATE_SOURCE",path,"同一资料只能选一个版本");
            String status=(String)row.get("parse_status");
            if (status.equals("PARTIAL")) {
                if (!ws.path("allowPartial").booleanValue())
                    throw fail(422,"PARTIAL_NOT_ALLOWED",path,"请先确认使用部分解析的资料");
            } else if (!status.equals("SUCCESS"))
                throw fail(422,"PARSE_FAILED",path,"解析失败的资料不能入选");
            var fragments=parseJson(row.get("parsed_content").toString()).required("fragments");
            if (fragments.isEmpty()) throw fail(422,"PARSE_FAILED",path,"该版本没有可使用的内容");
            append(index+1,version,(String)row.get("raw_content"),fragments,refs,target);
        }
    }

    // Preserve source order and group adjacent DDL facts. Never quote a whole TABLE:
    // its span also covers all columns, constraints, comments and default values.
    static void append(int ordinal,String version,String raw,JsonNode fragments,ObjectNode refs,ArrayNode target) {
        String previous=null;
        ArrayNode items=null;
        for (var f:fragments) {
            String local=f.required("localId").asText();
            String key="S"+ordinal+"."+local;
            String kind=f.required("kind").asText();
            if (refs.has(key)) throw new IllegalStateException("Duplicate fragment");
            refs.putObject(key).put("kind","FILE").put("versionId",version).put("localId",local);
            if (kind.equals("SECTION") || kind.equals("RAW_DDL")) {
                previous=null;
                var span=f.required("span");
                var section=target.addObject().put("id",key).put("kind",kind)
                    .put("text",raw.substring(span.required("start").intValue(),span.required("end").intValue()));
                if (kind.equals("SECTION")) {
                    section.set("titlePath",f.required("titlePath"));
                    if (f.has("knowledge")) {
                        var hints=section.putArray("knowledgeHints");
                        for (var point:f.get("knowledge")) {
                            if (point.has("type") || point.has("origin")) {
                                var hint = (ObjectNode)point.deepCopy();
                                hint.remove("quote");
                                hints.add(hint);
                            } else hints.add(point.required("statement"));
                        }
                    }
                }
                continue;
            }
            String table=f.required("table").asText();
            if (!table.equals(previous)) {
                items=target.addObject().put("table",table).putArray("items");
                previous=table;
            }
            var item=items.addObject().put("id",key).put("kind",kind);
            List<String> allowed=switch (kind) {
                case "TABLE" -> List.of("comment");
                case "COLUMN" -> List.of("column","sqlType","nullable","comment");
                case "CONSTRAINT" -> List.of("constraintType","columns","refTable","refColumns","expression");
                default -> throw new IllegalStateException("Unknown fragment kind");
            };
            for (String field:allowed) if (f.has(field)) item.set(field,f.get(field));
        }
    }

    private void answers(long oid,String goal,JsonNode ws,ArrayNode result) {
        var stale=fail(422,"STALE_QUESTIONS","/workspace/clarificationRunId","当前问答与目标或资料不符");
        var decisions=ws.required("decisions");
        if (!ws.has("clarificationRunId")) {
            if (!decisions.isEmpty()) throw stale;
            return;
        }
        var rows=db.queryForList("""
            SELECT questions,snapshot->>'goal' goal,snapshot->'workspace' workspace FROM generation_run
            WHERE id=? AND ontology_id=? AND task='CLARIFY' AND status='SUCCEEDED'
            """,id(ws.get("clarificationRunId").asText()),oid);
        if (rows.isEmpty()) throw stale;
        var row=rows.getFirst();
        var previous=parseJson(row.get("workspace").toString());
        if (!goal.equals(row.get("goal")) || !ws.get("sourceVersionIds").equals(previous.path("sourceVersionIds"))
            || !ws.get("allowPartial").equals(previous.path("allowPartial"))) throw stale;
        Map<String,String> questions=new HashMap<>();
        for (var q:parseJson(row.get("questions").toString()).required("questions"))
            questions.put(q.get("questionId").asText(),q.get("question").asText());
        for (var d:decisions) {
            String question=questions.remove(d.path("questionId").textValue());
            if (question==null) throw stale;
            switch (d.path("state").asText()) {
                case "ANSWERED" -> result.addObject().put("question",question).put("answer",required(d,"text",0));
                case "SKIPPED","UNSURE" -> { if (d.has("text")) throw stale; }
                default -> throw stale;
            }
        }
    }
}
