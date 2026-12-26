package demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Function;
import static demo.Store.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** One frozen generation request. All intermediate drafts stay private to the run. */
final class Harness {
    private static final int MAX_REPAIRS=5;
    private static final JsonNodeFactory JSON=JsonNodeFactory.instance;
    private final JsonNode snapshot, refs;
    private final ObjectNode input, hints, context=JSON.objectNode(), usage;
    private final Function<JsonNode,JsonNode> provider;
    private final Consumer<ObjectNode> record;
    private final List<Finding> notices=new ArrayList<>();
    private int calls, repairs;
    private JsonNode questions, delta;

    JsonNode questions() { return questions; }
    JsonNode delta() { return delta; }

    Harness(JsonNode snapshot,ObjectNode usage,Function<JsonNode,JsonNode> provider,Consumer<ObjectNode> record) {
        this.snapshot=snapshot;
        this.usage=usage;
        this.provider=provider;
        this.record=record;
        input=(ObjectNode)parseJson(snapshot.at("/payload/messages/1/content").asText());
        hints=(ObjectNode)snapshot.required("knowledge").deepCopy();
        refs=snapshot.required("refs");
        var fragments=context.putArray("fragments");
        refs.fieldNames().forEachRemaining(id->fragments.addObject().put("id",id));
    }

    private void event(String message,JsonNode details) {
        var f=JSON.objectNode().put("severity","INFO").put("code","HARNESS_STEP")
            .put("path","/harness/"+calls).put("message",message);
        if (details!=null) f.set("step",details);
        record.accept(f);
    }

    private JsonNode call(String phase,String name,ObjectNode data) {
        var body=(ObjectNode)snapshot.required("payload").deepCopy();
        var system=switch(phase) {
            case "CORE","INCREMENT" -> body.at("/messages/0/content");
            case "RULES" -> snapshot.required("rulePrompt");
            default -> snapshot.required("harnessPrompts").required(phase);
        };
        ((ObjectNode)body.at("/messages/0")).set("content",system);
        ((ObjectNode)body.at("/messages/1")).put("content",data.toString());
        if (body.toString().getBytes(UTF_8).length+1024L+body.required("max_tokens").asInt()
                >snapshot.at("/budget/contextLimit").asInt())
            throw fail(422,"CONTEXT_LIMIT","/harness",name+"超出上下文，未发出请求");
        if (calls>=15) throw fail(422,"CALL_LIMIT","/harness","已达调用上限");
        calls++;
        event("第 "+calls+" 次调用 · "+name,null);
        var request=JSON.objectNode();
        request.set("payload",body);
        var response=provider.apply(request);
        var counts=JSON.objectNode();
        RunWorker.addUsage(counts,response);
        RunWorker.addUsage(usage,response);
        event(name+"返回",counts);
        var result=DeepSeek.content(response);
        if (result.toString().contains("\\u0000") || !UTF_8.newEncoder().canEncode(result.toString()))
            throw invalid("/harness");
        return result;
    }

    private void inspect() {
        var chapters=new HashMap<String,ObjectNode>();
        for (var f:input.path("fragments"))
            if (f.has("text") && f.has("id")) chapters.put(f.get("id").asText(),(ObjectNode)f);
        if (chapters.isEmpty()) return;
        for (int pass=1;pass<=2;pass++) {
            var reply=call("INSPECT","原文复核 "+pass,input);
            fields(reply,"","changes");
            if (!reply.path("changes").isArray()) throw invalid("/changes");
            var applied=JSON.arrayNode();
            for (var change:reply.get("changes")) {
                try {
                    fields(change,"","section","quote","statement","category","replace");
                    String section=required(change,"section",100), quote=required(change,"quote",1000);
                    String statement=required(change,"statement",1000), kind=required(change,"category",20);
                    var chapter=chapters.get(section);
                    if (chapter==null || !chapter.get("text").asText().contains(quote)
                            || !Set.of("ENTITY","RELATION","RULE","CONDITION","EXCEPTION").contains(kind))
                        throw invalid("/changes");
                    var rows=chapter.withArray("knowledgeHints");
                    String id=change.has("replace")?required(change,"replace",128):section+"#R"+pass+"_"+applied.size();
                    int index=-1;
                    boolean duplicate=false;
                    for (int i=0;i<rows.size();i++) {
                        if (rows.get(i).path("statement").asText().equals(statement)) duplicate=true;
                        if (rows.get(i).path("hintId").asText().equals(id)) index=i;
                    }
                    if (duplicate) continue;
                    if (change.has("replace") && index<0) throw invalid("/replace");
                    var row=JSON.objectNode().put("hintId",id).put("statement",statement).put("category",kind);
                    if (index<0) rows.add(row); else rows.set(index,row);
                    hints.put(id,statement);
                    applied.add(((ObjectNode)change).deepCopy().put("hintId",id));
                } catch (Problem bad) {
                    notices.add(new Finding("WARNING","HINT_REJECTED","/changes","复核建议缺少有效原文或编号，未采纳"));
                }
            }
            event("核对原文后更新 "+applied.size()+" 条知识点",applied);
            if (applied.isEmpty()) break;
        }
    }

    private ObjectNode initial(String phase,ObjectNode data,ObjectNode core) {
        String name=core==null?"生成骨架":"生成规则";
        String prior="";
        while (true) {
            var result=call(phase,name,data);
            try {
                if (core==null) {
                    fields(result,"","concepts","relations","dataProperties","inheritances");
                    new Validation().check(result,context);
                    return (ObjectNode)result;
                }
                var draft=RunWorker.combine(core,result);
                validate(draft);
                return draft;
            } catch (Validation.Invalid | Problem bad) {
                String path=bad instanceof Validation.Invalid v?v.path:((Problem)bad).finding.path();
                String issue=path+" "+bad.getMessage();
                if (repairs>=MAX_REPAIRS || issue.equals(prior)) throw bad;
                prior=issue;
                repairs++;
                event(name+"校验未通过，重试 · "+issue,null);
                data.set("previous",result);
                data.put("correction","仅修正以下错误，返回本阶段完整结果："+issue);
            }
        }
    }

    record Candidate(ObjectNode model,ObjectNode coverage,List<Finding> findings,ObjectNode delta) {}

    private Candidate merge(ObjectNode proposal) {
        var notes=new ArrayList<Finding>();
        var coverage=Coverage.normalize(hints,proposal.path("coverage"),notes);
        proposal.set("coverage",coverage);
        var visible=(ObjectNode)input.required("baseModel");
        var full=snapshot.has("mergeBase") ? (ObjectNode)snapshot.get("mergeBase") : visible;
        var model=ModelDelta.apply(full,proposal,refs,notes,
            full==visible ? null : Rules.entries(visible).keySet());
        var existing=Rules.entries(full);
        for (var f:new Validation().check(model,context)) {
            String[] parts=f.path().split("/");
            if (parts.length>=3 && existing.containsKey(Codec.address(model.at("/"+parts[1]+"/"+parts[2])))) continue;
            notes.add(f);
        }
        Coverage.review(hints,snapshot.path("knowledgeAliases"),coverage,model,notes);
        return new Candidate(model,coverage,notes,proposal);
    }

    private Candidate validate(ObjectNode draft) {
        var model=draft.deepCopy();
        var notes=new ArrayList<Finding>();
        var coverage=Coverage.normalize(hints,model.path("coverage"),notes);
        model.remove("coverage");
        RuleIntake.prepare(model,model,MissingNode.getInstance(),refs,false,notes);
        notes.addAll(new Validation().check(model,context));
        Coverage.review(hints,snapshot.path("knowledgeAliases"),coverage,model,notes);
        return new Candidate(model,coverage,notes,null);
    }

    private ObjectNode payload(Candidate candidate) {
        var data=input.deepCopy();
        if (candidate.delta==null) data.set("candidate",candidate.model);
        else {
            // Never send the hidden mergeBase, even during audit and repair.
            data.set("candidate",candidate.delta.get("add"));
            data.set("updates",candidate.delta.get("update"));
            data.set("additionalEvidence",candidate.delta.get("evidence"));
            data.put("scope","只复核本轮新增和变更，baseModel 只读。不可修改旧行。");
        }
        data.set("coverage",candidate.coverage);
        return data;
    }

    private void audit(Candidate candidate) {
        var reply=call("AUDIT","独立语义复核",payload(candidate));
        fields(reply,"","issues");
        if (!reply.path("issues").isArray()) throw invalid("/issues");
        var addresses=Rules.entries(candidate.delta==null?candidate.model:candidate.delta.path("add"));
        if (candidate.delta!=null) addresses.putAll(Rules.entries(input.path("baseModel")));
        for (var issue:reply.get("issues")) {
            fields(issue,"","target","source","problem","human");
            String target=required(issue,"target",256), source=required(issue,"source",100);
            if (!(addresses.containsKey(target)||hints.has(target)||refs.has(target))
                || !refs.has(source)||!issue.path("human").isBoolean()) throw invalid("/issues");
            boolean human=issue.get("human").asBoolean();
            candidate.findings.add(new Finding("WARNING",human?"NEEDS_CLARIFICATION":"SEMANTIC_GAP",
                "/audit/"+target,source+" · "+required(issue,"problem",1000)));
        }
        event("语义复核发现 "+reply.get("issues").size()+" 项",reply.get("issues"));
    }

    static String target(Candidate c,Finding f) {
        if (f.mapping()!=null) return f.mapping().canonicalId();
        if (f.review()!=null) return "K/"+f.review().original().path("key").asText();
        if (f.path().startsWith("/audit/")) return f.path().substring(7);
        String[] parts=f.path().split("/");
        if (parts.length>=3 && Validation.GROUPS.contains(parts[1])) {
            var row=c.model.at("/"+parts[1]+"/"+parts[2]);
            if (row.isObject()) return Codec.address(row);
        }
        return f.path();
    }

    private static boolean manual(Finding f) {
        return f.code().equals("NEEDS_CLARIFICATION") || f.mapping()!=null && f.mapping().status().equals("CONFLICT");
    }

    private static Map<String,Finding> problems(Candidate c) {
        var issues=new LinkedHashMap<String,Finding>();
        for (var f:c.findings) if (!f.severity().equals("INFO")) {
            String key=f.code()+"@"+target(c,f);
            if (f.code().equals("SEMANTIC_GAP") || manual(f)) key+=":"+f.message();
            issues.put(key,f);
        }
        return issues;
    }

    static boolean improved(Candidate before,Candidate after) {
        if (before.model.equals(after.model) && before.coverage.equals(after.coverage)) return false;
        var previous=problems(before);
        var next=problems(after);
        if (next.size()>=previous.size() || !previous.keySet().containsAll(next.keySet())) return false;
        var linked=new HashSet<String>();
        for (var f:after.findings) if (f.code().equals("KNOWLEDGE_LINKED")) linked.add(f.path());
        for (var f:before.findings) {
            if (f.code().equals("KNOWLEDGE_LINKED") && !linked.contains(f.path())) return false;
            if (manual(f) && !after.findings.contains(f)) return false;
            if (f.mapping()!=null && f.code().equals("KNOWLEDGE_GAP") && !linked.contains(f.path())
                && !after.findings.contains(f)) return false;
        }
        return true;
    }

    private ObjectNode repairInput(Candidate c) {
        var data=payload(c);
        var problems=data.putArray("problems");
        for (var f:problems(c).values()) {
            if (manual(f)) continue;
            var row=problems.addObject().put("target",target(c,f)).put("code",f.code()).put("message",f.message());
            if (f.review()!=null) row.set("rejectedRule",f.review().original());
        }
        return data;
    }

    private Candidate patch(Candidate base,JsonNode patch) {
        fields(patch,"","upsert","remove","coverage");
        var upsert=patch.path("upsert");
        fields(upsert,"/upsert",Validation.GROUPS.toArray(String[]::new));
        if (!patch.path("remove").isArray() || !patch.path("coverage").isObject()) throw invalid("/patch");
        var proposal=base.delta==null?null:base.delta.deepCopy();
        var draft=proposal==null?base.model.deepCopy():(ObjectNode)proposal.required("add");
        for (String group:Validation.GROUPS) draft.withArray(group);
        var allowed=new HashSet<String>();
        var removable=new HashSet<String>();
        for (var f:problems(base).values()) if (!manual(f)) {
            String id=target(base,f);
            allowed.add(id);
            if (f.code().equals("SEMANTIC_GAP")) {
                removable.add(id);
                for (var mapping:base.findings)
                    if (mapping.mapping()!=null && mapping.mapping().verified().contains(id))
                        allowed.add(mapping.mapping().canonicalId());
            }
            if (f.mapping()!=null) allowed.addAll(f.mapping().verified());
        }
        for (var f:base.findings) if (manual(f)) {
            allowed.remove(target(base,f));
            removable.remove(target(base,f));
        }
        var touched=new HashSet<String>();
        var existing=Rules.entries(draft);
        for (var item:patch.get("remove")) {
            String addr=item.asText();
            if (!removable.contains(addr)||!existing.containsKey(addr)||!touched.add(addr)) throw invalid("/remove");
            for (var group:Validation.GROUPS) {
                var rows=(ArrayNode)draft.get(group);
                for (int i=0;i<rows.size();i++) if (Codec.address(rows.get(i)).equals(addr)) rows.remove(i);
            }
        }
        for (String group:Validation.GROUPS) {
            if (!upsert.has(group)) continue;
            if (!upsert.get(group).isArray()) throw invalid("/upsert");
            var rows=(ArrayNode)draft.get(group);
            for (var row:upsert.get(group)) {
                if (!row.isObject() || !(row.hasNonNull("key") || row.hasNonNull("child") && row.hasNonNull("parent")))
                    throw invalid("/upsert");
                String addr=Codec.address(row);
                if (!touched.add(addr) || !row.path("evidenceIds").isArray()) throw invalid("/upsert");
                boolean supported=false;
                for (var evidence:row.get("evidenceIds"))
                    if (!"G1".equals(evidence.asText()) && refs.has(evidence.asText())) supported=true;
                if (!supported) throw invalid("/upsert/evidenceIds");
                if (!existing.containsKey(addr)) rows.add(row);
                else {
                    if (!allowed.contains(addr)) throw invalid("/upsert");
                    int i=0;
                    while (i<rows.size() && !Codec.address(rows.get(i)).equals(addr)) i++;
                    if (i==rows.size()) throw invalid("/upsert");
                    for (var old:rows.get(i).path("evidenceIds"))
                        if (!java.util.stream.StreamSupport.stream(row.path("evidenceIds").spliterator(),false).anyMatch(old::equals))
                            throw invalid("/upsert/evidenceIds");
                    rows.set(i,row);
                }
            }
        }
        var coverage=base.coverage.deepCopy();
        patch.get("coverage").fields().forEachRemaining(e->{
            if (!allowed.contains(e.getKey()) || !hints.has(e.getKey())) throw invalid("/coverage");
            coverage.set(e.getKey(),e.getValue());
        });
        if (proposal!=null) {
            var inherited=Rules.entries(snapshot.has("mergeBase") ? snapshot.get("mergeBase") : input.get("baseModel"));
            for (String addr:touched) if (inherited.containsKey(addr))
                throw invalid("/upsert");
            proposal.set("coverage",coverage);
        } else draft.set("coverage",coverage);
        var candidate=proposal==null?validate(draft):merge(proposal);
        if (candidate.findings.stream().anyMatch(f->f.code().equals("COVERAGE_IGNORED"))) throw invalid("/coverage");
        for (var f:base.findings) if (f.review()!=null && !touched.contains(target(base,f))) candidate.findings.add(f);
        return candidate;
    }

    Preview generate() {
        try {
            inspect();
        } catch (Problem bad) {
            if (!bad.finding.code().equals("INVALID_SHAPE")) throw bad;
            notices.add(new Finding("WARNING","HINT_REJECTED","/changes","原文复核格式无效，仅使用已核实的提示"));
        }
        Candidate best;
        if (input.has("baseModel")) {
            var result=call("INCREMENT","合并新增资料",input);
            if (!result.path("questions").isEmpty()) {
                RunWorker.checkQuestions(result,refs);
                questions=result;
                event("停止 · 需要确认业务问题",null);
                return null;
            }
            if (!(result instanceof ObjectNode proposal)) throw invalid("/delta");
            best=merge(proposal);
        } else {
            var core=initial("CORE",input.deepCopy(),null);
            var data=input.deepCopy();
            data.set("skeleton",core);
            best=validate(initial("RULES",data,core));
        }
        var baseline=JSON.objectNode();
        baseline.set("model",best.delta==null?best.model:best.delta);
        baseline.set("coverage",best.coverage);
        event("初稿校验完成，待核对 "+problems(best).size()+" 项",baseline);
        String reason;
        int stalled=0;
        try {
            audit(best);
            String feedback="";
            while (true) {
                var issues=problems(best);
                if (issues.isEmpty()) { reason="校验通过，未发现待修复项"; break; }
                if (issues.values().stream().allMatch(Harness::manual)) { reason="剩余问题需要人工澄清"; break; }
                if (repairs>=MAX_REPAIRS) { reason="已达到五轮修复上限"; break; }
                if (stalled>=2) { reason="连续两轮无改善"; break; }
                var repair=repairInput(best);
                if (!feedback.isEmpty()) repair.put("lastRejection",feedback);
                repairs++;
                var changes=call("REPAIR","定向修复 "+repairs,repair);
                stalled++;
                Candidate trial;
                try {
                    trial=patch(best,changes);
                } catch (Validation.Invalid | Problem bad) {
                    feedback="修复未通过校验 "+(bad instanceof Validation.Invalid v?v.path:((Problem)bad).finding.path());
                    event(feedback,changes);
                    continue;
                }
                audit(trial);
                if (improved(best,trial)) {
                    best=trial;
                    stalled=0;
                    feedback="";
                    event("已采用修复，剩余 "+problems(best).size()+" 项",changes);
                } else {
                    feedback="问题未减少或出现退化，保留上一版。请换用有依据的修复方案。";
                    event(feedback,changes);
                }
            }
        } catch (Problem bad) {
            if (bad.finding.code().equals("HARNESS_STOPPED")) throw bad;
            reason="复核未完成，保留最近有效候选 · "+bad.finding.message();
            notices.add(new Finding("WARNING","REVIEW_INCOMPLETE",bad.finding.path(),reason));
        }
        if (!notices.isEmpty() && reason.startsWith("校验通过")) reason="模型校验通过，仍有复核提示";
        event("停止 · "+reason+"，共 "+calls+" 次调用，"+repairs+" 轮修复",null);
        delta=best.delta;
        best.findings.addAll(notices);
        return Codec.roundTrip(best.model,best.findings,snapshot.required("namespace").asText());
    }
}
