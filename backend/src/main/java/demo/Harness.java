package demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.function.Consumer;
import java.util.function.Function;
import static demo.Store.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** One frozen generation request. All intermediate drafts stay private to the run. */
final class Harness {
    private static final Logger log=LoggerFactory.getLogger(Harness.class);
    private static final int MAX_REPAIRS=5, MAX_CALLS=15, MAX_INSPECTIONS=6;
    private final long runId;
    private static final JsonNodeFactory JSON=JsonNodeFactory.instance;
    private final JsonNode snapshot, refs;
    private final ObjectNode input, hints, context=JSON.objectNode(), usage;
    private final Function<JsonNode,JsonNode> provider;
    private final Consumer<ObjectNode> record;
    private final List<Finding> notices=new ArrayList<>();
    private KnowledgeIndex knowledge;
    private int calls, repairs;
    private JsonNode questions, delta;

    JsonNode questions() { return questions; }
    JsonNode delta() { return delta; }

    Harness(long runId,JsonNode snapshot,ObjectNode usage,Function<JsonNode,JsonNode> provider,Consumer<ObjectNode> record) {
        this.runId=runId;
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

    private static String safe(String id) {
        return id.matches("[A-Za-z0-9_./#-]{1,128}") ? id : "[redacted]";
    }

    private void normalize(JsonNode result) {
        var changes=EvidenceIds.normalize(result,hints,refs);
        if (changes.isEmpty()) return;
        event("自动校正或去重 "+changes.size()+" 个证据编号",changes);
        log.info("LLM run={} call={} normalizedEvidence={}",runId,calls,changes.size());
        for (int i=0;i<Math.min(20,changes.size());i++) {
            var change=changes.get(i);
            log.info("LLM run={} evidence path={} from={} to={} duplicate={}",runId,
                safe(change.path("path").asText()),safe(change.path("from").asText().strip()),
                safe(change.path("to").asText()),change.path("duplicate").asBoolean());
        }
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
        Inputs.fitOutput(body,snapshot.at("/budget/contextLimit").asInt());
        long bytes=body.toString().getBytes(UTF_8).length;
        int reserved=body.required("max_tokens").asInt(), limit=snapshot.at("/budget/contextLimit").asInt();
        if (bytes+1024L+reserved>limit) {
            log.warn("LLM run={} phase={} contextExceeded bytes={} reserved={} limit={}",runId,phase,bytes,reserved,limit);
            throw fail(422,"CONTEXT_LIMIT","/harness",name+"超出上下文，未发出请求");
        }
        if (calls>=MAX_CALLS) throw fail(422,"CALL_LIMIT","/harness","已达调用上限");
        calls++;
        var info=JSON.objectNode().put("phase",phase).put("requestBytes",bytes).put("maxTokens",reserved)
            .put("fragments",data.path("fragments").size()).put("repairs",repairs);
        event("第 "+calls+" 次调用 · "+name,info);
        log.info("LLM run={} call={} start={}",runId,calls,info);
        var request=JSON.objectNode();
        request.set("payload",body);
        long start=System.nanoTime();
        JsonNode response;
        try {
            response=provider.apply(request);
        } catch (Problem error) {
            log.warn("LLM run={} call={} phase={} failed={} elapsedMs={}",runId,calls,phase,
                error.finding.code(),(System.nanoTime()-start)/1_000_000);
            throw error;
        }
        var counts=JSON.objectNode();
        RunWorker.addUsage(counts,response);
        RunWorker.addUsage(usage,response);
        counts.put("phase",phase).put("elapsedMs",(System.nanoTime()-start)/1_000_000)
            .put("finish",safe(response.at("/choices/0/finish_reason").asText()))
            .put("responseChars",response.at("/choices/0/message/content").asText("").length());
        log.info("LLM run={} call={} returned={} totalTokens={}",runId,calls,counts,usage.path("total_tokens"));
        event(name+"返回",counts);
        JsonNode result;
        try {
            result=DeepSeek.content(response);
        } catch (Problem bad) {
            log.warn("LLM run={} call={} phase={} parseFailed={}",runId,calls,phase,bad.finding.code());
            throw bad;
        }
        if (result.toString().contains("\\u0000") || !UTF_8.newEncoder().canEncode(result.toString()))
            throw invalid("/harness");
        if (Set.of("CORE","RULES","INCREMENT","REPAIR").contains(phase)) normalize(result);
        return result;
    }

    private void inspect() {
        var chapters=new LinkedHashMap<String,ObjectNode>();
        int bytes=0;
        for (var f:input.path("fragments")) {
            if (!f.has("id") || f.path("text").asText().isBlank()) continue;
            chapters.put(f.get("id").asText(),(ObjectNode)f);
            bytes+=f.toString().getBytes(UTF_8).length;
        }
        if (chapters.isEmpty()) return;
        // Balance contiguous sections by UTF-8 size. Never split a quote or renumber hints.
        int count=Math.min(Math.min(chapters.size(),MAX_INSPECTIONS),Math.max(1,(bytes+23999)/24000));
        var batches=new ArrayList<List<String>>();
        var batch=new ArrayList<String>();
        int remaining=chapters.size(), weight=0;
        for (var entry:chapters.entrySet()) {
            batch.add(entry.getKey());
            weight+=entry.getValue().toString().getBytes(UTF_8).length;
            int left=count-batches.size();
            if (--remaining==0 || left>1 && (weight>=bytes/left || remaining==left-1)) {
                batches.add(batch);
                batch=new ArrayList<>();
                bytes-=weight;
                weight=0;
            }
        }
        var unconfirmed=new LinkedHashSet<String>(chapters.keySet());
        var retry=new ArrayList<List<String>>();
        for (var ids:batches) {
            var pending=inspectBatch(chapters,ids,1,unconfirmed);
            if (!pending.isEmpty()) retry.add(pending);
        }
        for (var ids:retry) {
            if (calls<MAX_INSPECTIONS) inspectBatch(chapters,ids,2,unconfirmed);
        }
        if (!unconfirmed.isEmpty())
            notices.add(new Finding("WARNING","INSPECTION_INCOMPLETE","/fragments",
                "缺少可核实的原文复核回执："+String.join("、",unconfirmed)));
    }

    private List<String> inspectBatch(Map<String,ObjectNode> chapters,List<String> ids,int pass,Set<String> unconfirmed) {
        var data=JSON.objectNode();
        data.set("goal",input.path("goal"));
        data.set("answers",input.path("answers"));
        var fragments=data.putArray("fragments");
        ids.forEach(id->fragments.add(chapters.get(id)));
        var checked=new LinkedHashSet<String>();
        var applied=JSON.arrayNode();
        var pending=new LinkedHashSet<String>(ids);
        try {
            var reply=call("INSPECT","原文复核 · 批次 "+(calls+1),data);
            fields(reply,"","changes","checked");
            if (!reply.path("changes").isArray()) throw invalid("/changes");
            for (var id:ids) {
                var quote=reply.path("checked").path(id);
                if (quote.isTextual() && !quote.asText().isBlank() && quote.asText().length()<=240
                        && chapters.get(id).get("text").asText().contains(quote.asText())) {
                    checked.add(id);
                    pending.remove(id);
                }
            }
            for (var change:reply.get("changes")) {
                try {
                    fields(change,"","section","quote","statement","category","replace","fact");
                    String section=required(change,"section",100), quote=required(change,"quote",1000);
                    String statement=required(change,"statement",1000), kind=required(change,"category",20);
                    var chapter=chapters.get(section);
                    if (!checked.contains(section) || chapter==null || !chapter.get("text").asText().contains(quote)
                            || !Set.of("ENTITY","RELATION","RULE","CONDITION","EXCEPTION").contains(kind))
                        throw invalid("/changes");
                    var rows=chapter.withArray("knowledgeHints");
                    String id=change.has("replace")?required(change,"replace",128):section+"#R"+pass+"_"+applied.size();
                    int index=-1;
                    for (int i=0;i<rows.size();i++)
                        if (rows.get(i).path("hintId").asText().equals(id)) index=i;
                    if (change.has("replace") && index<0) throw invalid("/replace");
                    var row=JSON.objectNode();
                    if (change.has("fact")) {
                        if (!(change.get("fact") instanceof ObjectNode fields)) throw invalid("/fact");
                        var point=fields.deepCopy().put("type",kind).put("statement",statement).put("quote",quote);
                        row=MarkdownKnowledge.validate(point);
                        row.remove("quote");
                        if (index>=0 && kind.equals(rows.get(index).path("type").asText())) {
                            for (String key:List.of("condition","action","actor","modality","threshold","aliases"))
                                if (rows.get(index).has(key) && !row.has(key)) throw invalid("/fact/"+key);
                        }
                    } else if (index>=0 && rows.get(index).has("type")) {
                        // An old-style text edit must never silently discard or contradict qualifiers.
                        throw invalid("/fact");
                    } else if (snapshot.path("promptVersion").asText().equals("v2.7")) throw invalid("/fact");
                    row.put("statement",statement).put("category",kind);
                    boolean duplicate=false;
                    for (var prior:rows) {
                        ObjectNode comparable=prior.deepCopy();
                        comparable.remove("hintId");
                        if (row.equals(comparable)) duplicate=true;
                    }
                    if (duplicate) continue;
                    row.put("hintId",id);
                    if (index<0) rows.add(row); else rows.set(index,row);
                    hints.put(id,statement);
                    pending.add(section);
                    applied.add(((ObjectNode)change).deepCopy().put("hintId",id));
                } catch (Problem bad) {
                    notices.add(new Finding("WARNING","HINT_REJECTED","/changes","复核建议缺少有效原文、编号或结构化字段，未采纳"));
                }
            }
        } catch (Problem bad) {
            if (!bad.finding.code().equals("INVALID_SHAPE")) throw bad;
            log.warn("LLM run={} call={} invalidInspection path={}",runId,calls,safe(bad.finding.path()));
        }
        var missing=new ArrayList<>(ids);
        missing.removeAll(checked);
        var summary=JSON.objectNode().put("pass",pass).put("expected",ids.size()).put("verified",checked.size());
        checked.forEach(summary.putArray("checked")::add);
        missing.forEach(summary.putArray("missing")::add);
        summary.set("changes",applied);
        event("章节回执已核实 "+checked.size()+"/"+ids.size()+"，更新 "+applied.size()+" 条知识点",summary);
        log.info("LLM run={} call={} inspect pass={} sections={} verified={} missing={} applied={}",
            runId,calls,pass,ids.size(),checked.size(),missing,applied.size());
        unconfirmed.removeAll(checked);
        return List.copyOf(pending);
    }

    private ObjectNode skeleton() {
        var response=call("CORE","生成骨架",input);
        if (!(response instanceof ObjectNode core)) throw invalid("/skeleton");
        int encoded=CoreRepair.encodeUnicodeKeys(core);
        if (encoded>0) event("已转换 "+encoded+" 个非 ASCII 标识并同步概念引用",null);
        int stalled=0;
        while (true) {
            var errors=Validation.coreErrors(core,refs);
            log.info("LLM run={} call={} skeleton concepts={} properties={} relations={} inheritances={} errors={}",
                runId,calls,core.path("concepts").size(),core.path("dataProperties").size(),
                core.path("relations").size(),core.path("inheritances").size(),errors.size());
            if (errors.isEmpty()) {
                new Validation().check(core,context);
                event("骨架校验通过，共 "+core.path("concepts").size()+" 个概念",null);
                return core;
            }
            var issues=CoreRepair.describe(core,errors);
            event("骨架校验发现 "+errors.size()+" 处错误",issues);
            for (int i=0;i<Math.min(30,issues.size());i++) {
                var issue=issues.get(i);
                String path=issue.path("path").asText();
                String value=path.contains("/evidenceIds/") ? safe(issue.path("value").asText()) : "[redacted]";
                log.warn("LLM run={} call={} error={}/{} code={} path={} value={} allowedIds={}",
                    runId,calls,i+1,issues.size(),issue.path("code").asText(),safe(path),value,refs.size());
            }
            if (repairs>=MAX_REPAIRS || stalled>=2 || calls+3>MAX_CALLS) {
                var first=errors.getFirst();
                throw new Validation.Invalid(first.code,first.path,"骨架仍有 "+errors.size()+" 处错误，"+first.getMessage());
            }
            repairs++;
            var data=CoreRepair.request(input,core,issues,refs);
            try {
                var fix=call("CORE_FIX","局部修复骨架 "+repairs,data);
                var trial=CoreRepair.apply(core,issues,fix);
                normalize(trial);
                var remaining=Validation.coreErrors(trial,refs);
                var paths=new HashSet<String>();
                errors.forEach(e->paths.add(e.path));
                boolean accept=remaining.size()<errors.size() && remaining.stream().allMatch(e->paths.contains(e.path));
                log.info("LLM run={} repair={} paths={} errorsBefore={} errorsAfter={} accepted={}",
                    runId,repairs,fix.get("fixes").size(),errors.size(),remaining.size(),accept);
                event((accept?"已采用":"未采用")+"局部修复，错误 "+errors.size()+" → "+remaining.size(),fix);
                if (accept) { core=trial; stalled=0; }
                else stalled++;
            } catch (Problem bad) {
                if (!bad.finding.code().equals("INVALID_SHAPE")) throw bad;
                stalled++;
                log.warn("LLM run={} repair={} rejected path={}",runId,repairs,safe(bad.finding.path()));
                event("修复格式或路径无效，保留原骨架",null);
            }
        }
    }

    private ObjectNode initialRules(ObjectNode data,ObjectNode core) {
        String prior="";
        while (true) {
            var result=call("RULES","生成规则",data);
            ObjectNode draft;
            Candidate candidate;
            try {
                draft=RunWorker.combine(core,result);
                candidate=validate(draft);
            } catch (Validation.Invalid | Problem bad) {
                String path=bad instanceof Validation.Invalid v?v.path:((Problem)bad).finding.path();
                String issue=path+" "+bad.getMessage();
                if (repairs>=MAX_REPAIRS || issue.equals(prior)) throw bad;
                prior=issue;
                repairs++;
                event("规则校验未通过，重试 · "+issue,null);
                data.set("previous",result);
                data.put("correction","仅修正以下错误，返回本阶段完整结果："+issue);
                continue;
            }
            return correctRejectedRules(data,core,draft,candidate);
        }
    }

    // Intake quarantines invalid rows instead of throwing. Give them one bounded
    // correction before audit, without losing valid rules or shrinking coverage.
    private ObjectNode correctRejectedRules(ObjectNode data,ObjectNode core,ObjectNode draft,Candidate before) {
        var errors=JSON.arrayNode();
        for (var f:before.findings) if (f.review()!=null)
            errors.addObject().put("path",f.path()).put("message",f.message());
        if (errors.isEmpty() || repairs>=MAX_REPAIRS || calls+2>MAX_CALLS) return draft;
        var retry=data.deepCopy();
        retry.set("errors",errors);
        retry.set("previous",draft.deepCopy().retain("constraints","policies","coverage"));
        retry.put("correction","逐项修正 errors，保留所有有效规则，禁止删行。政策 when 无效时，按原文改为 conditionText，删除 when，保留 key、证据和原义。COUNT 方向有误只能换用同一 scope 上语义匹配的出向关系，禁止交换计数主体。同步更新 coverage，返回完整规则阶段结果。");
        repairs++;
        try {
            var fixed=RunWorker.combine(core,call("RULES","纠正规则字段",retry));
            // Prefer the complete correction when it preserves every valid row.
            // Otherwise retry only narrowly scoped substitutions on rejected rows.
            try {
                var after=validate(fixed);
                var entries=Rules.entries(after.model);
                boolean retained=Rules.GROUPS.stream().allMatch(group->{
                    if (fixed.path(group).size()!=draft.path(group).size()) return false;
                    for (var row:before.model.path(group))
                        if (!row.equals(entries.get(Codec.address(row)))) return false;
                    return true;
                });
                if (retained && improved(before,after)) {
                    event("规则纠正通过，已保留有效规则",null);
                    return fixed;
                }
            } catch (Validation.Invalid invalid) {
                log.warn("LLM run={} full rule correction invalid code={}",runId,invalid.code);
            }
            var partial=correctRejectedFields(draft,before,fixed);
            if (partial!=null && improved(before,validate(partial))) {
                event("已局部纠正规则条件或计数属性，其他字段保持不变",null);
                return partial;
            }
        } catch (Problem bad) {
            if (!bad.finding.code().equals("INVALID_SHAPE")) throw bad;
        } catch (Validation.Invalid bad) {
            log.warn("LLM run={} rejected rule correction code={}",runId,bad.code);
        }
        event("规则纠正未通过，保留原候选",null);
        return draft;
    }

    private static ObjectNode correctRejectedFields(ObjectNode draft,Candidate before,ObjectNode fixed) {
        var patched=draft.deepCopy();
        boolean changed=false;
        for (var finding:before.findings) {
            if (finding.review()==null) continue;
            var original=finding.review().original();
            if (!original.path("key").isTextual()) continue;
            boolean policy=finding.path().matches("/policies/[0-9]+/when(/.*)?") && !original.has("conditionText");
            boolean count=finding.path().matches("/constraints/[0-9]+/property") && "COUNT".equals(original.path("kind").asText());
            if (!policy && !count) continue;
            String group=policy?"policies":"constraints";
            var matches=new ArrayList<JsonNode>();
            for (var row:fixed.path(group))
                if (original.get("key").equals(row.get("key"))) matches.add(row);
            if (matches.size()!=1) continue;
            var row=matches.getFirst();
            if (policy && (row.has("when") || !row.path("conditionText").isTextual())) continue;
            if (count && !row.path("property").isTextual()) continue;
            var oldFields=((ObjectNode)original.deepCopy()).without(policy?"when":"property");
            var newFields=((ObjectNode)row.deepCopy()).without(policy?"conditionText":"property");
            if (!oldFields.equals(newFields)) continue;
            int index=Integer.parseInt(finding.path().split("/")[2]);
            patched.withArray(group).set(index,row.deepCopy());
            changed=true;
        }
        return changed?patched:null;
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
        Coverage.review(hints,snapshot.path("knowledgeAliases"),coverage,model,notes,knowledge);
        return new Candidate(model,coverage,notes,proposal);
    }

    private Candidate validate(ObjectNode draft) {
        var model=draft.deepCopy();
        var notes=new ArrayList<Finding>();
        var coverage=Coverage.normalize(hints,model.path("coverage"),notes);
        model.remove("coverage");
        RuleIntake.prepare(model,model,MissingNode.getInstance(),refs,false,notes);
        notes.addAll(new Validation().check(model,context));
        Coverage.review(hints,snapshot.path("knowledgeAliases"),coverage,model,notes,knowledge);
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

    private JsonNode audit(Candidate candidate,JsonNode previousIssues) {
        var data=payload(candidate);
        if (previousIssues!=null) data.set("previousIssues",previousIssues);
        var addresses=Rules.entries(candidate.delta==null?candidate.model:candidate.delta.path("add"));
        if (candidate.delta!=null) addresses.putAll(Rules.entries(input.path("baseModel")));
        addresses.keySet().forEach(data.putArray("elementTargets")::add);
        refs.fieldNames().forEachRemaining(data.putArray("sourceIds")::add);
        var reply=call("AUDIT","独立语义复核",data);
        try {
            acceptAudit(candidate,reply,addresses.keySet());
        } catch (Problem bad) {
            if (!bad.finding.code().equals("INVALID_SHAPE") || calls>=MAX_CALLS) throw bad;
            String path=bad.finding.path();
            event("复核格式错误，重新核对一次 · "+path,null);
            data.set("previousAudit",reply);
            data.put("correction","上次响应字段不合规："+path+"。找不到目标元素时，target 和 source 均填该问题对应的 sourceIds 原文章节编号。完整返回 issues。");
            reply=call("AUDIT","纠正复核格式",data);
            acceptAudit(candidate,reply,addresses.keySet());
        }
        return reply.get("issues");
    }

    private void acceptAudit(Candidate candidate,JsonNode reply,Set<String> addresses) {
        fields(reply,"","issues");
        if (!reply.path("issues").isArray()) throw invalid("/issues");
        // A malformed tail must not leave partial findings in the next attempt.
        var pending=new ArrayList<Finding>();
        for (var issue:reply.get("issues")) {
            String path="/issues/"+pending.size();
            fields(issue,path,"target","source","problem","human");
            String target=required(issue,"target",256), source=required(issue,"source",100);
            if (!(addresses.contains(target)||hints.has(target)||refs.has(target))) {
                if (!addresses.contains("K/"+target)) throw invalid(path+"/target");
                target="K/"+target;
                ((ObjectNode)issue).put("target",target);
            }
            if (!refs.has(source)) throw invalid(path+"/source");
            if (!issue.path("human").isBoolean()) throw invalid(path+"/human");
            boolean human=issue.get("human").asBoolean();
            pending.add(new Finding("WARNING",human?"NEEDS_CLARIFICATION":"SEMANTIC_GAP",
                "/audit/"+target,source+" · "+required(issue,"problem",1000)));
        }
        candidate.findings.addAll(pending);
        log.info("LLM run={} call={} auditIssues={} unresolved={} human={}",runId,calls,
            reply.get("issues").size(),problems(candidate).size(),candidate.findings.stream().filter(Harness::manual).count());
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

    private record RepairScope(Set<String> allowed,Set<String> removable) {}

    private static RepairScope repairScope(Candidate base) {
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
        return new RepairScope(allowed,removable);
    }

    private ObjectNode repairInput(Candidate c) {
        var data=payload(c);
        var scope=repairScope(c);
        var existing=Rules.entries(data.path("candidate"));
        scope.allowed().stream().filter(existing::containsKey).sorted()
            .forEach(data.putArray("editableAddresses")::add);
        scope.removable().stream().filter(existing::containsKey).sorted()
            .forEach(data.putArray("removableAddresses")::add);
        scope.allowed().stream().filter(hints::has).sorted()
            .forEach(data.putArray("allowedCoverageIds")::add);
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
        var scope=repairScope(base);
        var allowed=scope.allowed();
        var removable=scope.removable();
        var touched=new HashSet<String>();
        var existing=Rules.entries(draft);
        var skipped=JSON.arrayNode();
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
                    if (!allowed.contains(addr)) {
                        skipped.add(addr);
                        continue;
                    }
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
        if (!skipped.isEmpty()) {
            event("保留 "+skipped.size()+" 个修复范围外的原始元素",skipped);
            if (touched.size()==skipped.size() && patch.get("coverage").isEmpty()) throw invalid("/upsert");
            skipped.forEach(id->touched.remove(id.asText()));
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
        inspect();
        knowledge=KnowledgeIndex.build(input);
        SourceUnits.warn(input,notices);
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
            var core=skeleton();
            var data=input.deepCopy();
            data.set("skeleton",core);
            hints.fieldNames().forEachRemaining(data.putArray("allowedCoverageIds")::add);
            var directions=data.putArray("outgoingCounts");
            for (var relation:core.path("relations"))
                directions.addObject().put("scope",relation.get("source").asText())
                    .put("property",relation.get("key").asText());
            best=validate(initialRules(data,core));
        }
        var baseline=JSON.objectNode();
        baseline.set("model",best.delta==null?best.model:best.delta);
        baseline.set("coverage",best.coverage);
        log.info("LLM run={} candidate hints={} coverage={} linked={} gaps={} rules={} pendingRules={}",
            runId,hints.size(),best.coverage.size(),best.findings.stream().filter(f->f.code().equals("KNOWLEDGE_LINKED")).count(),
            best.findings.stream().filter(f->f.code().equals("KNOWLEDGE_GAP")).count(),
            best.model.path("policies").size()+best.model.path("constraints").size(),
            best.findings.stream().filter(f->f.review()!=null).count());
        event("初稿校验完成，待核对 "+problems(best).size()+" 项",baseline);
        String reason;
        int stalled=0;
        try {
            var previousIssues=audit(best,null);
            String feedback="";
            while (true) {
                var issues=problems(best);
                if (issues.isEmpty()) { reason="校验通过，未发现待修复项"; break; }
                if (issues.values().stream().allMatch(Harness::manual)) { reason="剩余问题需要人工澄清"; break; }
                if (repairs>=MAX_REPAIRS) { reason="已达到五轮修复上限"; break; }
                if (calls+2>MAX_CALLS) { reason="剩余调用额度不足以修复并复查"; break; }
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
                    log.warn("LLM run={} repair={} rejected code={}",runId,repairs,
                        bad instanceof Validation.Invalid v?v.code:((Problem)bad).finding.code());
                    event(feedback,changes);
                    continue;
                }
                var trialIssues=audit(trial,previousIssues);
                boolean accepted=improved(best,trial);
                log.info("LLM run={} repair={} issuesBefore={} issuesAfter={} accepted={}",
                    runId,repairs,problems(best).size(),problems(trial).size(),accepted);
                if (accepted) {
                    previousIssues=trialIssues;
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
        log.info("LLM run={} complete calls={} repairs={} open={} notices={} usage={} reason={}",
            runId,calls,repairs,problems(best).size(),notices.size(),usage,reason);
        event("停止 · "+reason+"，共 "+calls+" 次调用，"+repairs+" 轮修复",null);
        delta=best.delta;
        best.findings.addAll(notices);
        return Codec.roundTrip(best.model,best.findings,snapshot.required("namespace").asText());
    }
}
