package demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;

/** Keep source indices even when identical statements share one modeling task. */
final class Knowledge {
    static void prepare(JsonNode fragments,ObjectNode snapshot) {
        var hints=snapshot.putObject("knowledge");
        var aliases=snapshot.putObject("knowledgeAliases");
        for (var fragment:fragments) {
            if (!fragment.has("knowledgeHints")) continue;
            var original=fragment.get("knowledgeHints");
            var normalized=((ObjectNode)fragment).putArray("knowledgeHints");
            var seen=new LinkedHashMap<String,ObjectNode>();
            int index=0;
            for (var hint:original) {
                String id=fragment.required("id").asText()+"#"+index++;
                String statement=(hint.isObject()?hint.required("statement"):hint).asText();
                hints.put(id,statement);
                var item=hint instanceof ObjectNode obj ? obj.deepCopy() : normalized.objectNode().put("statement",statement);
                String kind=item.path("type").asText("FACT");
                if ("TABLE".equals(item.path("origin").asText())) {
                    kind=statement.matches("(?s).*（(?:出处|来源|资料来源|参考文献)）：.*")?"REFERENCE":"TABLE";
                }
                // Never merge across chapters, differing qualifiers, or numerical thresholds.
                var identity=item.deepCopy();
                identity.remove("origin");
                identity.put("statement",statement.strip().replaceAll("\\s+"," "));
                String key=identity.toString();
                var prior=seen.get(key);
                if (prior!=null) {
                    aliases.put(id,prior.get("hintId").asText());
                    continue;
                }
                item.put("hintId",id).put("category",kind);
                seen.put(key,item);
                normalized.add(item);
            }
        }
    }
}
