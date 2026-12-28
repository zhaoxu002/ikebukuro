package demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;

final class Coverage {
    private static final Map<String,String> LABELS=Map.of(
        "LINKED","已关联","MERGED","已合并","EVIDENCE_ONLY","仅作证据","OUT_OF_SCOPE","范围外",
        "PARTIAL","部分覆盖","CONFLICT","存在冲突","OMITTED","未覆盖","INVALID","映射错误");
    private static final Set<String> WITH_TARGET=Set.of("LINKED","MERGED","PARTIAL");

    private static boolean text(JsonNode n) {
        return n.isTextual() && !n.asText().isBlank() && !n.asText().contains("\u0000");
    }

    private static boolean valid(JsonNode entry) {
        if (text(entry)) return true; // v2.3
        String status=entry.path("status").asText();
        if (!entry.isObject() || !LABELS.containsKey(status) || status.equals("INVALID")) return false;
        var targets=entry.path("targets");
        if (!targets.isArray()) return false;
        boolean needsTargets=WITH_TARGET.contains(status);
        if (needsTargets ? targets.isEmpty() : !targets.isEmpty()) return false;
        for (var t:targets) if (!text(t)) return false;
        if (!status.equals("LINKED") && !text(entry.path("reason"))) return false;
        return (!entry.has("reason") || text(entry.path("reason"))) && entry.size()==(entry.has("reason")?3:2);
    }

    static ObjectNode normalize(JsonNode hints,JsonNode raw,List<Finding> notes) {
        var result=JsonNodeFactory.instance.objectNode();
        if (!raw.isObject()) {
            if (!raw.isMissingNode() || !hints.isEmpty())
                notes.add(new Finding("ERROR","COVERAGE_IGNORED","/coverage","缺少有效的覆盖对象"));
            return result;
        }
        var rejected=new LinkedHashMap<String,JsonNode>();
        raw.fields().forEachRemaining(e->{
            var v=e.getValue();
            if (!hints.has(e.getKey()) || !valid(v)) rejected.put(e.getKey(),v);
            else result.set(e.getKey(),v.isTextual()?TextNode.valueOf(v.asText().strip()):v);
        });
        if (!rejected.isEmpty()) {
            // PostgreSQL jsonb cannot store NUL. Preserve it as an escaped diagnostic.
            String detail=JsonNodeFactory.instance.pojoNode(rejected).toString();
            notes.add(new Finding("ERROR","COVERAGE_IGNORED","/coverage",
                "未知编号或无效记录 "+rejected.size()+" 条，保留 "+result.size()+" 条。原始映射 "+detail));
        }
        return result;
    }

    static void review(JsonNode hints,JsonNode coverage,JsonNode model,List<Finding> findings) {
        review(hints,MissingNode.getInstance(),coverage,model,findings);
    }

    static void review(JsonNode hints,JsonNode aliases,JsonNode coverage,JsonNode model,List<Finding> findings) {
        review(hints,aliases,coverage,model,findings,new KnowledgeIndex());
    }

    static void review(JsonNode hints,JsonNode aliases,JsonNode coverage,JsonNode model,List<Finding> findings,KnowledgeIndex index) {
        var addresses=Rules.entries(model);
        hints.fields().forEachRemaining(e->{
            String id=e.getKey(), canonical=aliases.path(id).asText(id);
            var entry=coverage.path(canonical);
            String legacy=entry.asText("");
            String status=entry.path("status").asText(legacy.startsWith("?")?"OMITTED":"LINKED");
            String reason=entry.path("reason").asText(legacy.startsWith("?")?legacy.substring(1):"");
            var targets=new LinkedHashSet<String>();
            if (entry.isTextual() && !legacy.startsWith("?")) targets.add(legacy);
            for (var t:entry.path("targets")) targets.add(t.asText().strip());
            var verified=new LinkedHashSet<String>();
            var failures=new ArrayList<String>();
            String section=id.substring(0,id.lastIndexOf('#'));
            if (entry.isMissingNode()) failures.add("无有效覆盖记录");
            for (String raw:targets) {
                String address=raw.contains("/") ? raw : "K/"+raw;
                var row=addresses.get(address);
                if (row==null) failures.add(raw+" 找不到目标元素");
                else if (!java.util.stream.StreamSupport.stream(row.path("evidenceIds").spliterator(),false).anyMatch(v->section.equals(v.asText())))
                    failures.add(raw+" 目标元素未引用该章节 "+section);
                else verified.add(address);
            }
            if (!failures.isEmpty()) status="INVALID";
            else if (!id.equals(canonical) && status.equals("LINKED")) status="MERGED";
            if (index.conflict(canonical)!=null) {
                status="CONFLICT";
                reason=index.conflict(canonical);
            } else if (status.equals("LINKED") || status.equals("MERGED")) {
                String gap=index.gap(canonical,verified,addresses,section);
                if (gap!=null) {
                    status="PARTIAL";
                    reason=gap;
                }
            }
            String severity=switch(status) {
                case "LINKED","MERGED","EVIDENCE_ONLY","OUT_OF_SCOPE" -> "INFO";
                case "INVALID" -> "ERROR";
                default -> "WARNING";
            };
            String code=switch(status) {
                case "LINKED","MERGED" -> "KNOWLEDGE_LINKED";
                case "EVIDENCE_ONLY","OUT_OF_SCOPE" -> "KNOWLEDGE_EXCLUDED";
                default -> "KNOWLEDGE_GAP";
            };
            String message=e.getValue().asText()+" · "+LABELS.get(status)
                +(verified.isEmpty()?"":" "+String.join("、",verified))
                +(reason.isBlank()?"":" · "+reason)
                +(failures.isEmpty()?"":" · "+String.join("、",failures))
                +(id.equals(canonical)?"":" · 同 "+canonical);
            findings.add(new Finding(severity,code,"/coverage/"+id,message,null,
                new Finding.Mapping(status,entry.isMissingNode()?null:entry,List.copyOf(verified),canonical)));
        });
    }
}
