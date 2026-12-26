package demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;

/** Never infer a source from a prefix alone. Both hint and chapter must exist in this run. */
final class EvidenceIds {
    static ArrayNode normalize(JsonNode output,JsonNode hints,JsonNode refs) {
        var changes=JsonNodeFactory.instance.arrayNode();
        visit(output,"",hints,refs,changes);
        return changes;
    }

    private static void visit(JsonNode node,String path,JsonNode hints,JsonNode refs,ArrayNode changes) {
        if (node.isArray()) {
            for (int i=0;i<node.size();i++) visit(node.get(i),path+"/"+i,hints,refs,changes);
        } else if (node.isObject()) {
            node.fields().forEachRemaining(entry->{
                String field=entry.getKey();
                String at=path+"/"+field.replace("~","~0").replace("/","~1");
                if (field.equals("evidenceIds") && entry.getValue() instanceof ArrayNode ids) {
                    var clean=ids.arrayNode();
                    var seen=new HashSet<String>();
                    for (int i=0;i<ids.size();i++) {
                        var value=ids.get(i);
                        if (!value.isTextual()) { clean.add(value); continue; }
                        String raw=value.asText(), id=raw.strip();
                        int split=id.lastIndexOf('#');
                        if (!refs.has(id) && split>0 && hints.has(id) && refs.has(id.substring(0,split)))
                            id=id.substring(0,split);
                        if (!refs.has(id)) { clean.add(value); continue; }
                        boolean duplicate=!seen.add(id);
                        if (duplicate || !raw.equals(id))
                            changes.addObject().put("path",at+"/"+i).put("from",raw).put("to",id).put("duplicate",duplicate);
                        if (!duplicate) clean.add(id);
                    }
                    ids.removeAll().addAll(clean);
                } else if (!field.equals("coverage")) visit(entry.getValue(),at,hints,refs,changes);
            });
        }
    }
}
