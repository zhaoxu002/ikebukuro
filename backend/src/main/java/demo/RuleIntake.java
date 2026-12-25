package demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;

/** Normalize only provider output. Final validation still checks the entire candidate. */
final class RuleIntake {
    static void prepare(JsonNode model,JsonNode output,JsonNode base,JsonNode refs,
                        boolean increment,List<Finding> notes) {
        if (Rules.GROUPS.stream().noneMatch(g -> output.path(g).isArray() && !output.path(g).isEmpty())) return;
        var rules=new Validation().ruleContext(model,refs);
        for (String group:Rules.GROUPS) {
            if (!(output.path(group) instanceof ArrayNode rows)) continue;
            boolean policy=group.equals("policies");
            var previous=new HashMap<String,JsonNode>();
            for (var row:base.path(group)) previous.put(row.path("key").asText(),row);
            var accepted=rows.arrayNode();
            for (int i=0;i<rows.size();i++) {
                var original=rows.get(i);
                var prior=previous.get(original.path("key").asText());
                String path=(increment?"/add/":"/")+group+"/"+i;
                var changes=new ArrayList<Finding>();
                try {
                    JsonNode row=original.deepCopy();
                    if (row instanceof ObjectNode obj) {
                        if (policy && !obj.has("exceptions")) {
                            Rules.require(prior==null || prior.path("exceptions").isEmpty(),path+"/exceptions",
                                "原政策有例外，不能将缺失的 exceptions 视为删除");
                            obj.putArray("exceptions");
                            changes.add(new Finding("WARNING","DEFAULTED_EXCEPTIONS",path+"/exceptions",
                                "模型未返回 exceptions，已补为空数组，请核对原文是否有例外"));
                        }
                        if (normalize(obj,rules.properties))
                            changes.add(new Finding("INFO","NORMALIZED_NUMBER",path,"已按声明类型转换数值格式"));
                    }
                    rules.checkRow(row,path,policy);
                    if (increment) {
                        checkNewEvidence(row,refs,path);
                        int j=0;
                        for (var ex:row.path("exceptions")) checkNewEvidence(ex,refs,path+"/exceptions/"+j++);
                    }
                    accepted.add(row);
                    notes.addAll(changes);
                } catch (Validation.Invalid error) {
                    // A revision replaces the whole draft. Restore same-key rules and
                    // let final validation reject an incompatible base. Deltas already retain them.
                    if (prior!=null && !increment) accepted.add(prior.deepCopy());
                    var ids=new LinkedHashSet<String>();
                    collect(original,refs,increment,ids);
                    for (var ex:original.path("exceptions")) collect(ex,refs,increment,ids);
                    String action=prior==null?"未纳入候选模型":"已保留原规则";
                    notes.add(new Finding("WARNING","RULE_REVIEW",error.path,
                        (policy?"政策":"约束")+"待复核，"+action+"。"+error.getMessage(),
                        new Finding.Review(original,List.copyOf(ids),prior!=null)));
                }
            }
            rows.removeAll().addAll(accepted);
        }
    }

    private static boolean eligible(String id,JsonNode refs,boolean increment) {
        if (id.equals("G1") || !refs.has(id)) return false;
        return !increment || (!id.startsWith("B") && Set.of("FILE","ANSWER").contains(refs.path(id).path("kind").asText()));
    }

    private static void checkNewEvidence(JsonNode row,JsonNode refs,String path) {
        for (var id:row.path("evidenceIds"))
            Rules.require(eligible(id.asText(),refs,true),path+"/evidenceIds","增量规则必须引用本轮资料或已答内容");
    }

    private static void collect(JsonNode row,JsonNode refs,boolean increment,Set<String> ids) {
        if (!row.path("evidenceIds").isArray()) return;
        for (var id:row.path("evidenceIds"))
            if (id.isTextual() && eligible(id.asText(),refs,increment)) ids.add(id.asText());
    }

    // Only canonical integer strings and exact integer nodes. Never round floating point values.
    private static JsonNode number(JsonNode value,String type) {
        if (type.equals("decimal") && value.isIntegralNumber()) return TextNode.valueOf(value.asText());
        if (type.equals("integer") && value.isTextual() && value.asText().matches("0|-?[1-9][0-9]{0,18}")) {
            try {
                long n=Long.parseLong(value.asText());
                return n==(int)n ? IntNode.valueOf((int)n) : LongNode.valueOf(n);
            } catch (NumberFormatException ignored) { /* leave out-of-range strings for validation */ }
        }
        return value;
    }

    private static boolean convert(JsonNode obj,String field,String type) {
        if (!(obj instanceof ObjectNode row) || !row.has(field)) return false;
        var value=row.get(field);
        var normalized=number(value,type);
        if (value==normalized) return false;
        row.set(field,normalized);
        return true;
    }

    private static boolean normalize(ObjectNode row,Map<String,JsonNode> properties) {
        boolean changed=false;
        String kind=row.path("kind").asText();
        if (kind.equals("COUNT")) {
            changed|=convert(row,"min","integer");
            changed|=convert(row,"max","integer");
        }
        var property=properties.get(row.path("property").asText());
        if (property!=null) {
            String type=property.path("dataType").asText();
            if (kind.equals("RANGE")) {
                changed|=convert(row.path("lower"),"value",type);
                changed|=convert(row.path("upper"),"value",type);
            }
            if (kind.equals("IN") && row.path("values") instanceof ArrayNode values)
                for (int i=0;i<values.size();i++) {
                    var value=values.get(i);
                    var normalized=number(value,type);
                    if (normalized!=value) { values.set(i,normalized); changed=true; }
                }
        }
        changed|=conditions(row,properties);
        for (var ex:row.path("exceptions")) changed|=conditions(ex,properties);
        return changed;
    }

    private static boolean conditions(JsonNode row,Map<String,JsonNode> properties) {
        boolean changed=false;
        for (var condition:row.path("when")) {
            var property=properties.get(condition.path("property").asText());
            if (property!=null) changed|=convert(condition,"value",property.path("dataType").asText());
        }
        return changed;
    }
}
