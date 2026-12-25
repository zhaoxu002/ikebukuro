package demo;

import static demo.Store.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;

/** Only new rows, description supplements and additional evidence can enter a candidate. */
final class ModelDelta {
    private static void evidence(JsonNode item,JsonNode refs) {
        var ids=item.path("evidenceIds");
        if (!ids.isArray() || ids.isEmpty()) throw invalid("/evidenceIds");
        var unique=new HashSet<String>();
        for (var id:ids) {
            var kind=refs.path(id.asText()).path("kind").asText();
            if (!id.isTextual() || !unique.add(id.asText()) || id.asText().startsWith("B")
                || !(kind.equals("FILE") || kind.equals("ANSWER")))
                throw fail(422,"INVALID_EVIDENCE","/evidenceIds","变更必须引用本轮资料或已答内容");
        }
    }

    private static void union(ObjectNode row,JsonNode item) {
        var ids=row.withArray("evidenceIds");
        var seen=new HashSet<JsonNode>();
        ids.forEach(seen::add);
        for (var id:item.path("evidenceIds")) if (seen.add(id)) ids.add(id);
    }

    private static ObjectNode meaning(ObjectNode row) {
        var body=row.deepCopy();
        body.remove(List.of("key","evidenceIds"));
        for (var ex:body.path("exceptions")) {
            if (!(ex instanceof ObjectNode item)) throw invalid("/exceptions");
            item.remove("evidenceIds");
        }
        return body;
    }

    private static boolean sameName(ObjectNode a,ObjectNode b) {
        if (!a.has("label") || !b.has("label")) return false;
        return a.path("label").asText().strip().equalsIgnoreCase(b.path("label").asText().strip())
            && a.path("owner").equals(b.path("owner")) && a.path("source").equals(b.path("source"))
            && a.path("target").equals(b.path("target"));
    }

    private static Store.Problem conflict(String address) {
        return fail(422,"DELTA_CONFLICT","/add","变更与已有元素 "+address+" 重复或矛盾，请核对依据后修订");
    }

    static ObjectNode apply(ObjectNode base,JsonNode delta,JsonNode refs,List<Finding> notes) {
        return apply(base,delta,refs,notes,null);
    }

    private static void checkVisible(Set<String> visible,String target,String op) {
        if (visible!=null && !visible.contains(target))
            throw fail(422,"OUTSIDE_CONTEXT","/"+op,"目标未展开，请切换到完整上下文");
    }

    static ObjectNode apply(ObjectNode base,JsonNode delta,JsonNode refs,List<Finding> notes,Set<String> visible) {
        fields(delta,"","add","update","evidence","questions","coverage","notices");
        if (!delta.path("coverage").isObject() || !delta.path("questions").isArray()
            || !delta.path("questions").isEmpty()) throw invalid("");
        var model=base.deepCopy();
        model.put("schemaVersion",2);
        for (var group:Rules.GROUPS) model.withArray(group);
        var rows=Rules.entries(model);
        var updated=new HashSet<String>();
        for (String op:List.of("update","evidence")) {
            if (!delta.path(op).isArray()) throw invalid("/"+op);
            for (var change:delta.get(op)) {
                String target=required(change,"target",0);
                checkVisible(visible,target,op);
                var row=rows.get(target);
                if (row==null) throw invalid("/"+op+"/target");
                evidence(change,refs);
                if (op.equals("update")) {
                    fields(change,"/update","target","description","evidenceIds");
                    if (!row.has("label") || !updated.add(target)) throw invalid("/update/target");
                    row.put("description",required(change,"description",0));
                } else fields(change,"/evidence","target","evidenceIds");
                union(row,change);
            }
        }
        var add=delta.path("add");
        fields(add,"/add",Validation.GROUPS.toArray(String[]::new));
        int added=0;
        for (String group:Validation.GROUPS) {
            // Core additions must be visible when checking new rules, before deduplication.
            if (group.equals(Rules.GROUPS.getFirst()))
                RuleIntake.prepare(model,add,base,refs,true,notes);
            if (!add.has(group)) continue;
            if (!add.get(group).isArray()) throw invalid("/add/"+group);
            var items=model.withArray(group);
            var addresses=new HashSet<String>();
            for (var item:items) addresses.add(Codec.address(item));
            for (var raw:add.get(group)) {
                if (!(raw instanceof ObjectNode row)) throw invalid("/add/"+group);
                if (group.equals("inheritances")) {
                    required(row,"child",0);
                    required(row,"parent",0);
                    if (row.has("key")) throw invalid("/add/inheritances");
                } else required(row,"key",0);
                evidence(row,refs);
                for (var ex:row.path("exceptions")) evidence(ex,refs);
                String address=Codec.address(row);
                var existing=rows.get(address);
                var value=meaning(row);
                if (existing!=null) {
                    checkVisible(visible,address,"add");
                    if (!addresses.contains(address) || !meaning(existing).equals(value)) throw conflict(address);
                    union(existing,row);
                    for (int i=0;i<row.path("exceptions").size();i++)
                        union((ObjectNode)existing.get("exceptions").get(i),row.get("exceptions").get(i));
                    continue;
                }
                for (var prior:items) {
                    var other=(ObjectNode)prior;
                    if (sameName(row,other) || meaning(other).equals(value))
                        throw conflict(Codec.address(other));
                    if (group.equals("policies") && !row.path("modality").equals(other.path("modality"))) {
                        var left=value.deepCopy();
                        var right=meaning(other);
                        left.remove("modality");
                        right.remove("modality");
                        if (left.equals(right)) throw conflict(Codec.address(other));
                    }
                }
                addresses.add(address);
                items.add(row.deepCopy());
                rows.put(address,(ObjectNode)items.get(items.size()-1));
                added++;
            }
        }
        if (!delta.path("notices").isArray()) throw invalid("/notices");
        for (var n:delta.get("notices")) {
            if (!n.isTextual() || n.asText().isBlank()) throw invalid("/notices");
            notes.add(new Finding("WARNING","DELTA_REVIEW","",n.asText()));
        }
        notes.add(new Finding("INFO","DELTA_SUMMARY","","新增 "+added+" 项，补充定义 "+updated.size()+
            " 项，追加依据操作 "+delta.get("evidence").size()+" 项"));
        return model;
    }
}
