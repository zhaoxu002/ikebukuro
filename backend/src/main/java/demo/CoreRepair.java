package demo;

import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import static demo.Store.*;

/** A response can address only fields that failed preflight, never a valid sibling. */
final class CoreRepair {
    private static final JsonNodeFactory JSON=JsonNodeFactory.instance;

    // Fresh skeletons only. Preserve labels and never turn a dangling reference
    // into a valid edge by accidentally allocating its identifier.
    static int encodeUnicodeKeys(ObjectNode core) {
        var occupied=new HashSet<String>();
        var concepts=new HashMap<String,String>();
        var refs=List.of("owner","source","target","child","parent");
        for (String group:Validation.GROUPS.subList(0,4)) for (var row:core.path(group)) {
            occupied.add(row.path("key").asText());
            for (String field:refs) occupied.add(row.path(field).asText());
        }
        int count=0;
        for (String group:Validation.GROUPS.subList(0,3)) for (var row:core.path(group)) {
            String key=row.path("key").asText();
            if (!key.matches("[\\p{L}][\\p{L}\\p{N}_]*") || key.chars().allMatch(c->c<128)) continue;
            var encoded=new StringBuilder("U");
            key.codePoints().forEach(c->encoded.append('_').append(Integer.toHexString(c)));
            String replacement=encoded.toString();
            if (occupied.contains(replacement)) continue;
            ((ObjectNode)row).put("key",replacement);
            if (group.equals("concepts")) concepts.put(key,replacement);
            count++;
        }
        for (String group:Validation.GROUPS.subList(1,4)) for (var row:core.path(group))
            for (String field:refs) {
                String replacement=concepts.get(row.path(field).asText());
                if (replacement!=null) ((ObjectNode)row).put(field,replacement);
            }
        return count;
    }

    static ArrayNode describe(JsonNode core,List<Validation.Invalid> errors) {
        var result=JSON.arrayNode();
        for (var error:errors) {
            var item=result.addObject().put("path",error.path).put("code",error.code).put("message",error.getMessage());
            var value=core.at(error.path);
            if (value.isValueNode()) item.set("value",value);
        }
        return result;
    }

    static ObjectNode request(ObjectNode input,ObjectNode core,ArrayNode issues,JsonNode refs) {
        var data=JSON.objectNode();
        data.set("goal",input.path("goal"));
        data.set("errors",issues);
        var rows=data.putObject("rows");
        var keys=data.putArray("conceptKeys");
        for (var c:core.path("concepts")) if (c.path("key").isTextual()) keys.add(c.get("key"));
        var ids=data.putArray("allowedEvidenceIds");
        refs.fieldNames().forEachRemaining(id->{if (!id.equals("G1")) ids.add(id);});
        for (var issue:issues) {
            var pointer=JsonPointer.compile(issue.get("path").asText());
            if (!pointer.matches() && !pointer.tail().matches()) {
                String row="/"+pointer.getMatchingProperty()+"/"+pointer.tail().getMatchingProperty();
                if (core.at(row).isObject()) rows.set(row,core.at(row));
            }
        }
        // Keep source text for grounding, omit derived hints and the rest of the generated draft.
        var fragments=data.putArray("fragments");
        for (var fragment:input.path("fragments")) {
            var copy=(ObjectNode)fragment.deepCopy();
            copy.remove("knowledgeHints");
            fragments.add(copy);
        }
        data.set("answers",input.path("answers"));
        return data;
    }

    static ObjectNode apply(ObjectNode core,ArrayNode errors,JsonNode reply) {
        fields(reply,"","fixes");
        if (!reply.path("fixes").isArray()) throw invalid("/fixes");
        var allowed=new HashSet<String>();
        for (var error:errors) allowed.add(error.get("path").asText());
        var next=core.deepCopy();
        for (var fix:reply.get("fixes")) {
            String path=required(fix,"path",512);
            if (!allowed.remove(path) || !fix.has("value") || fix.size()!=2) throw invalid("/fixes/path");
            var pointer=JsonPointer.compile(path);
            var parent=next.at(pointer.head());
            var key=pointer.last();
            var value=fix.get("value");
            if (parent instanceof ArrayNode array
                    && key.getMatchingIndex()>=0 && key.getMatchingIndex()<array.size()) {
                if (value.isNull() || array.get(key.getMatchingIndex()).isObject()) throw invalid(path);
                array.set(key.getMatchingIndex(),value);
            } else if (parent instanceof ObjectNode row) {
                if (value.isNull()) row.remove(key.getMatchingProperty());
                else row.set(key.getMatchingProperty(),value);
            } else throw invalid(path);
        }
        return next;
    }
}
