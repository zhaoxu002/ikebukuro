package demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.text.Normalizer;
import java.util.*;

/** A per-request index. Shared subjects never replace provenance or merge evidence IDs. */
final class KnowledgeIndex {
    private final Map<String,JsonNode> facts=new LinkedHashMap<>();
    private final Map<String,Set<String>> names=new LinkedHashMap<>();
    private final Map<String,String> conflicts=new LinkedHashMap<>();
    private final ObjectNode review=JsonNodeFactory.instance.objectNode();

    private static String norm(String s) {
        return Normalizer.normalize(s,Normalizer.Form.NFKC).strip().replaceAll("\\s+"," ");
    }
    private String canonical(String s) {
        var choices=names.get(norm(s));
        return choices!=null && choices.size()==1 ? choices.iterator().next() : norm(s);
    }

    static KnowledgeIndex build(ObjectNode input) {
        var index=new KnowledgeIndex();
        for (var f:input.path("fragments")) for (var hint:f.path("knowledgeHints")) {
            String id=hint.path("hintId").asText(), subject=norm(hint.path("subject").asText());
            index.facts.put(id,hint);
            for (var alias:hint.path("aliases"))
                index.names.computeIfAbsent(norm(alias.asText()),k->new LinkedHashSet<>()).add(subject);
        }
        index.group();
        input.remove("knowledgeReview");
        if (!index.review.isEmpty()) input.set("knowledgeReview",index.review);
        return index;
    }

    private void group() {
        var subjects=new LinkedHashMap<String,List<String>>();
        var shared=new LinkedHashMap<List<String>,List<String>>();
        var rules=new HashMap<List<String>,String>();
        var bounds=new HashMap<List<String>,String>();
        facts.forEach((id,f)->{
            String raw=norm(f.path("subject").asText());
            if (raw.isBlank()) return;
            String subject=canonical(raw);
            for (var alias:f.path("aliases")) if (names.get(norm(alias.asText())).size()>1)
                conflicts.put(id,"别名 "+alias.asText()+" 指向多个主体，请核实");
            if (names.containsKey(raw) && names.get(raw).size()>1)
                conflicts.put(id,"同一别名对应多个实体，请确认 "+raw+" 的含义");
            subjects.computeIfAbsent(subject,k->new ArrayList<>()).add(id);
            var identity=new ArrayList<String>();
            identity.add(subject);
            for (String key:List.of("category","condition","predicate","object","exception","action","actor","modality","effect"))
                identity.add(norm(f.path(key).asText()));
            if (f.has("threshold")) for (String key:List.of("property","op","value","unit"))
                identity.add(norm(f.path("threshold").path(key).asText()));
            if (f.has("effect") || f.has("predicate")) shared.computeIfAbsent(identity,k->new ArrayList<>()).add(id);
            if (!f.has("action") || !f.has("modality")) return;
            var key=new ArrayList<>(List.of(subject,canonical(f.path("actor").asText()),norm(f.get("action").asText()),
                norm(f.path("exception").asText()),norm(f.path("condition").asText())));
            String first=rules.putIfAbsent(key,id);
            if (first!=null) {
                String a=facts.get(first).path("modality").asText(), b=f.get("modality").asText();
                if (a.equals("MUST_NOT")!=b.equals("MUST_NOT")) flag(first,id,"相同条件下禁止与允许或要求并存");
            }
            if (f.has("threshold")) {
                var t=f.get("threshold");
                String value=t.path("value").asText();
                var scope=new ArrayList<>(key);
                scope.set(4,scope.get(4).replace(value,"#"));
                scope.addAll(List.of(norm(t.path("property").asText()),t.path("unit").asText(),t.path("op").asText()));
                String other=bounds.putIfAbsent(scope,id);
                if (other!=null && new java.math.BigDecimal(value).compareTo(
                        new java.math.BigDecimal(facts.get(other).at("/threshold/value").asText()))!=0)
                    flag(other,id,"同类规则的数值门槛不同，请确认适用范围及版本");
            }
        });
        subjects.forEach((name,ids)->{
            if (ids.size()>1 && ids.stream().anyMatch(id->!norm(facts.get(id).path("subject").asText()).equals(name))) {
                var group=review.withArray("entities").addObject().put("name",name);
                ids.forEach(group.putArray("hintIds")::add);
            }
        });
        shared.values().forEach(ids->{
            if (ids.size()>1) ids.forEach(review.withArray("sharedFacts").addArray()::add);
        });
        conflicts.forEach((id,reason)->review.withArray("conflicts").addObject().put("hintId",id).put("reason",reason));
    }

    private void flag(String a,String b,String reason) {
        conflicts.put(a,reason+" · 对照 "+b);
        conflicts.put(b,reason+" · 对照 "+a);
    }

    String conflict(String id) { return conflicts.get(id); }

    private static boolean conditional(JsonNode rule) {
        return rule.has("conditionText") || !rule.path("when").isEmpty();
    }

    private static boolean threshold(JsonNode fact,JsonNode rule) {
        if (!fact.has("threshold")) return true;
        var t=fact.get("threshold");
        String n=t.get("value").asText();
        if (rule.has("conditionText")) {
            String text=rule.get("conditionText").asText();
            return MarkdownKnowledge.matchesThreshold(text,t);
        }
        for (var term:rule.path("when")) {
            if (!term.path("op").equals(t.path("op"))) continue;
            try {
                if (new java.math.BigDecimal(n).compareTo(new java.math.BigDecimal(term.path("value").asText()))==0) return true;
            } catch (NumberFormatException ignored) { /* nonnumeric condition */ }
        }
        return false;
    }

    String gap(String id,Set<String> verified,Map<String,ObjectNode> addresses,String section) {
        var fact=facts.get(id);
        if (fact==null) return null;
        String kind=fact.path("category").asText(fact.path("type").asText());
        for (var addr:verified) {
            var row=addresses.get(addr);
            switch (kind) {
                case "ENTITY" -> { if (row.has("label") && !row.has("source")) return null; }
                case "RELATION" -> {
                    if (row.has("source") || row.has("child")) {
                        var a=addresses.get("K/"+row.path(row.has("source")?"source":"child").asText());
                        var b=addresses.get("K/"+row.path(row.has("target")?"target":"parent").asText());
                        if (a!=null && b!=null && fact.has("object") && fact.has("subject") &&
                            canonical(a.path("label").asText()).equals(canonical(fact.get("object").asText())) &&
                            canonical(b.path("label").asText()).equals(canonical(fact.get("subject").asText())) &&
                            !a.equals(b)) continue;
                        return null;
                    }
                }
                case "RULE","CONDITION" -> {
                    if (!row.has("scope") || fact.path("modality").asText().equals("MAY") && !row.has("modality")) continue;
                    if ((kind.equals("CONDITION") || fact.has("condition")) && !conditional(row)) continue;
                    if (row.has("modality") && fact.has("modality") && !row.get("modality").equals(fact.get("modality"))) continue;
                    if (threshold(fact,row)) return null;
                }
                case "EXCEPTION" -> {
                    if (addr.contains("/exceptions/") && conditional(row) && threshold(fact,row)) return null;
                    for (var ex:row.path("exceptions")) for (var e:ex.path("evidenceIds"))
                        if (e.asText().equals(section) && conditional(ex) && threshold(fact,ex)) return null;
                }
                default -> { return null; }
            }
        }
        return switch (kind) {
            case "ENTITY" -> "未关联概念或数据属性";
            case "RELATION" -> "缺少关系或继承，或关系方向可能颠倒";
            case "EXCEPTION" -> "缺少引用同一章节的政策例外";
            case "RULE","CONDITION" -> "检查是否缺少规则，或条件、门槛、义务类型不匹配";
            default -> null;
        };
    }
}
