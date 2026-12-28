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
           @Value("${DEEPSEEK_OUTPUT_LIMIT:32768}") int outputLimit) throws IOException {
        if (contextLimit<1 || outputLimit<1) throw new IllegalArgumentException("Invalid deployment token limits");
        this.db=db;
        this.feedback=feedback;
        this.diffs=diffs;
        this.prompt=new InputsPrompt();
        this.model=model;
        this.contextLimit=contextLimit;
        this.outputLimit=Math.min(100000,outputLimit);
    }

    ObjectNode snapshot(long oid,ObjectNode request,boolean submit) {
        String task=request.path("task").asText();
        if (!Set.of("CLARIFY","GENERATE","REVISE","INCREMENT").contains(task)) throw invalid("/task");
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
            .put("goal",goal).put("modelName",model).put("promptVersion","v2.4").put("formatterVersion","compact-1");
        snap.set("workspace",ws);
        snap.set("request",request.deepCopy());
        snap.putArray("feedback");
        var refs=snap.putObject("refs");
        refs.putObject("G1").put("kind","GOAL");
        var input=JsonNodeFactory.instance.objectNode();
        input.putObject("goal").put("id","G1").put("text",goal);
        var warnings=JsonNodeFactory.instance.arrayNode();
        var base=request.has("baseVersionId") ? diffs.load(oid,id(request.required("baseVersionId").asText())) : null;
        var selection=task.equals("INCREMENT") ? incrementalSelection(oid,ws,base.snapshot(),snap,warnings) : ws;
        files(oid,selection,refs,input.putArray("fragments"));
        Knowledge.prepare(input.get("fragments"),snap);
        KnowledgeIndex.build(input);
        var answers=snap.putArray("answers");
        var sent=input.putArray("answers");
        if (!task.equals("CLARIFY")) {
            var deferred=JsonNodeFactory.instance.arrayNode();
            answers(oid,goal,ws,answers,request,base,deferred);
            if (task.equals("INCREMENT") && !deferred.isEmpty()) input.set("deferredQuestions",deferred);
            for (int i=0;i<answers.size();i++) {
                String key="A"+(i+1);
                refs.putObject(key).put("kind","ANSWER").put("answerIndex",i);
                sent.addObject().put("id",key).setAll((ObjectNode)answers.get(i));
            }
        }
        int reserved=task.equals("CLARIFY")?Math.min(4096,outputLimit):outputLimit;
        if (task.equals("INCREMENT")) input.set("baseModel",inherit(base,snap));
        if (task.equals("REVISE")) {
            long revisionBase=id(request.required("baseVersionId").asText());
            boolean changed=!base.snapshot().path("workspace").equals(ws)
                || !goal.equals(base.snapshot().path("goal").asText());
            var selected=feedback.select(oid,revisionBase,request.required("feedback"),submit);
            if (selected.isEmpty() && !changed)
                throw fail(422,"NOTHING_TO_REVISE","/feedback","请选择意见或先修改建模输入");
            snap.set("feedback",selected);
            if (base.snapshot().has("processedVersions")) {
                // A revision of an incremental model must retain its inherited sources too.
                var versions=new LinkedHashSet<JsonNode>();
                base.snapshot().get("processedVersions").forEach(versions::add);
                ws.required("sourceVersionIds").forEach(versions::add);
                snap.putArray("processedVersions").addAll(versions);
                input.set("baseModel",inherit(base,snap));
            } else input.set("baseModel",Diffs.rebind(base.model(),base.snapshot(),snap,warnings));
            var notes=input.putArray("feedback");
            for (var note:selected)
                notes.addObject().put("target",note.required("target").asText()).put("text",note.required("text").asText());
        }
        boolean harness=request.path("harness").asBoolean();
        boolean staged=task.equals("GENERATE") && (harness || request.path("staged").asBoolean());
        var body=prompt.payload(model,staged?"CORE":task,reserved,input);
        if (task.equals("INCREMENT")) {
            String mode=request.path("contextMode").asText("AUTO");
            int full=budget(body).path("inputTokens").asInt();
            if (!mode.equals("FULL")) {
                var local=LocalContext.narrow(input);
                var compact=prompt.payload(model,task,reserved,local);
                int reduced=budget(compact).path("inputTokens").asInt();
                boolean matched=!local.at("/baseModel/concepts").isEmpty();
                if (mode.equals("LOCAL") || (reduced<full && (matched || full+reserved>contextLimit))) {
                    snap.set("mergeBase",input.get("baseModel"));
                    body=compact;
                    input=local;
                    warnings.addObject().put("severity","INFO").put("code","LOCAL_CONTEXT").put("path","")
                        .put("message","局部上下文包含 "+local.at("/baseModel/concepts").size()+" / "+
                            input.at("/baseModel/concepts").size()+" 个概念详情，完整输入估算 "+full+
                            "，本次 "+reduced+" tokens。未展开项保留在原模型中");
                    if (!matched) warnings.addObject().put("severity","WARNING").put("code","INDEX_ONLY")
                        .put("path","").put("message","未命中概念，仅发送索引。若需核对同义词或规则，请使用完整上下文");
                }
            }
        }
        snap.set("payload",body);
        var estimate=budget(body);
        if (staged || harness) {
            int peak=estimate.path("inputTokens").asInt();
            if (staged) {
                var rules=prompt.payload(model,"RULES",reserved,input);
                snap.set("rulePrompt",rules.at("/messages/0/content"));
                peak=Math.max(peak,budget(rules).path("inputTokens").asInt());
            }
            if (harness) {
                var prompts=snap.putObject("harnessPrompts");
                snap.put("promptVersion","v2.7");
                for (var phase:List.of("INSPECT","AUDIT","REPAIR","CORE_FIX")) {
                    var payload=prompt.payload(model,phase,reserved,input);
                    prompts.set(phase,payload.at("/messages/0/content"));
                    peak=Math.max(peak,budget(payload).path("inputTokens").asInt());
                }
            }
            estimate.put("inputTokens",peak);
            warnings.addObject().put("severity","INFO").put("code",harness?"HARNESS":"STAGED").put("path","")
                .put("message",harness?"自动复核会重复发送资料、回答、候选及问题，最多 15 次调用。显示单次基础预算，动态内容逐次检查，按实际调用计费，可停止后续调用。":"两次调用，显示较大一次的估算，尚未含骨架。第二次会再次发送资料和骨架，超限时停止，已调用部分可能计费。");
        }
        int peak=estimate.path("inputTokens").asInt();
        int adjusted=reserve(reserved,contextLimit,peak);
        body.put("max_tokens",adjusted);
        estimate.put("reservedOutput",adjusted).put("fits",(long)peak+adjusted<=contextLimit);
        if (adjusted<reserved) warnings.addObject().put("severity","WARNING").put("code","OUTPUT_ADJUSTED")
            .put("path","").put("message","根据剩余上下文调整单次输出上限为 "+adjusted+" tokens");
        ((ArrayNode)estimate.get("findings")).addAll(warnings);
        snap.set("budget",estimate);
        return snap;
    }

    // Compare pinned versions against every previously processed version, even if its
    // original was archived or none of its fragments became evidence.
    private ObjectNode incrementalSelection(long oid, JsonNode ws, JsonNode prior, ObjectNode snap, ArrayNode warnings) {
        var seen=prior.has("processedVersions") ? prior.get("processedVersions") : prior.at("/workspace/sourceVersionIds");
        var processed=snap.putArray("processedVersions");
        seen.forEach(processed::add);
        var selected=(ObjectNode)ws.deepCopy();
        var next=selected.putArray("sourceVersionIds");
        var hashes=new HashSet<String>();
        var sources=new HashSet<Long>();
        for (var row:db.queryForList("""
            SELECT v.source_id,v.content_hash,v.parser_version FROM knowledge_source_version v
            JOIN knowledge_source s ON s.id=v.source_id WHERE s.ontology_id=?
            AND v.id IN (SELECT value::bigint FROM jsonb_array_elements_text(?::jsonb))
            """,oid,seen.toString())) {
            hashes.add(row.get("content_hash")+":"+row.get("parser_version"));
            sources.add((Long)row.get("source_id"));
        }
        int updates=0;
        for (var version:ws.required("sourceVersionIds")) {
            var rows=db.queryForList("""
                SELECT v.source_id,v.content_hash,v.parser_version FROM knowledge_source_version v
                JOIN knowledge_source s ON s.id=v.source_id
                WHERE s.ontology_id=? AND s.deleted_at IS NULL AND v.id=?
                """,oid,id(version.asText()));
            if (rows.isEmpty()) throw missing();
            var row=rows.getFirst();
            if (!hashes.add(row.get("content_hash")+":"+row.get("parser_version"))) continue;
            if (sources.contains((Long)row.get("source_id"))) updates++;
            next.add(version);
            processed.add(version);
        }
        if (next.isEmpty()) throw fail(422,"NO_INCREMENT","/workspace/sourceVersionIds",
            "没有新增或更新的资料，请选择新资料，或通过修订调整已有模型");
        warnings.addObject().put("severity","INFO").put("code","INCREMENT_INPUT").put("path","")
            .put("message","历史资料版本 "+seen.size()+"，新增 "+(next.size()-updates)+"，更新 "+updates+
                "，跳过重复 "+(ws.path("sourceVersionIds").size()-next.size()));
        if (updates>0) warnings.addObject().put("severity","WARNING").put("code","SOURCE_UPDATED").put("path","")
            .put("message","已保留旧版依据，请复核更新资料中的规则变化及可能失效的事实");
        return selected;
    }

    static ObjectNode inherit(Diffs.Version base,ObjectNode snap) {
        if (base.snapshot().has("turtleKey")) snap.set("turtleKey",base.snapshot().get("turtleKey"));
        var model=base.model().deepCopy();
        var refs=(ObjectNode)snap.required("refs");
        var answers=(ArrayNode)snap.required("answers");
        var names=new LinkedHashMap<String,String>();
        for (var part:Rules.entries(model).values()) {
            var ids=(ArrayNode)part.required("evidenceIds");
            for (int i=0;i<ids.size();i++) {
                String old=ids.get(i).asText();
                String name=names.computeIfAbsent(old,key->{
                    var ref=(ObjectNode)base.snapshot().required("refs").required(key).deepCopy();
                    if (ref.has("answerIndex")) {
                        var answer=base.snapshot().required("answers").required(ref.get("answerIndex").asInt());
                        ref.put("answerIndex",answers.size());
                        answers.add(answer);
                    }
                    if ("GOAL".equals(ref.path("kind").asText()) && !ref.has("goal"))
                        ref.set("goal",base.snapshot().required("goal"));
                    String assigned="B"+(names.size()+1);
                    refs.set(assigned,ref);
                    return assigned;
                });
                ids.set(i,JsonNodeFactory.instance.textNode(name));
            }
        }
        return model;
    }

    ObjectNode extractionRequest(String system,ObjectNode input) {
        var payload=InputsPrompt.chat(model,system,outputLimit,input);
        fitOutput(payload,contextLimit);
        if (!budget(payload).path("fits").asBoolean())
            throw fail(422,"CONTEXT_LIMIT","/content","超出智能解析上下文，请拆分文档或选择静态解析");
        return JsonNodeFactory.instance.objectNode().set("payload",payload);
    }

    // Keep a useful minimum. If even that doesn't fit, fail the existing admission check.
    static int reserve(int requested,int context,int input) {
        return Math.max(Math.min(requested,8192),Math.min(requested,context-input));
    }

    static void fitOutput(ObjectNode payload,int context) {
        int input=payload.toString().getBytes(UTF_8).length+1024;
        payload.put("max_tokens",reserve(payload.required("max_tokens").asInt(),context,input));
    }

    int extractionBytes(String system) {
        var empty=InputsPrompt.chat(model,system,outputLimit,JsonNodeFactory.instance.objectNode());
        return Math.min(24000,contextLimit-empty.toString().getBytes(UTF_8).length-1152-Math.min(8192,outputLimit));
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
                    var lines=new LinkedHashSet<Integer>();
                    for (var unit:f.path("units")) if (!Set.of("MATCHED","NO_FACT").contains(unit.path("state").asText()))
                        lines.add(unit.at("/span/startLine").asInt()-span.path("startLine").asInt()+1);
                    if (!lines.isEmpty()) lines.forEach(section.putArray("reviewLines")::add);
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

    private void answers(long oid,String goal,JsonNode ws,ArrayNode result,ObjectNode request,Diffs.Version base,ArrayNode deferred) {
        var stale=fail(422,"STALE_QUESTIONS","/workspace/clarificationRunId","当前问答与目标或资料不符");
        var decisions=ws.required("decisions");
        if (!ws.has("clarificationRunId")) {
            if (!decisions.isEmpty()) throw stale;
            return;
        }
        var rows=db.queryForList("""
            SELECT questions,base_version_id,snapshot->>'goal' goal,snapshot->'workspace' workspace FROM generation_run
            WHERE id=? AND ontology_id=? AND questions IS NOT NULL AND status='SUCCEEDED'
            """,id(ws.get("clarificationRunId").asText()),oid);
        if (rows.isEmpty()) throw stale;
        var row=rows.getFirst();
        boolean continuing=base!=null && ws.get("clarificationRunId").equals(base.snapshot().at("/workspace/clarificationRunId"));
        if (row.get("base_version_id")!=null && !continuing && (!request.path("task").asText().equals("INCREMENT")
                || !row.get("base_version_id").toString().equals(request.path("baseVersionId").asText())))
            throw fail(422,"STALE_QUESTIONS","/workspace/clarificationRunId","本轮回答仅适用于原增量起点，请切回原起点或清除问答");
        var previous=parseJson(row.get("workspace").toString());
        if (!goal.equals(row.get("goal")) || !ws.get("sourceVersionIds").equals(previous.path("sourceVersionIds"))
            || !ws.get("allowPartial").equals(previous.path("allowPartial"))) throw stale;
        Map<String,String> questions=new LinkedHashMap<>();
        for (var q:parseJson(row.get("questions").toString()).required("questions"))
            questions.put(q.get("questionId").asText(),q.get("question").asText());
        for (var d:decisions) {
            String question=questions.remove(d.path("questionId").textValue());
            if (question==null) throw stale;
            switch (d.path("state").asText()) {
                case "ANSWERED" -> result.addObject().put("question",question).put("answer",required(d,"text",0));
                case "SKIPPED","UNSURE" -> { if (d.has("text")) throw stale; deferred.add(question); }
                default -> throw stale;
            }
        }
        questions.values().forEach(deferred::add);
    }
}
