package demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.text.Normalizer;
import java.util.*;

/** Select a closed neighborhood for the prompt. The worker always merges against the full base. */
final class LocalContext {
    private static final Set<String> LINKS=Set.of("source","target","owner","scope","child","parent",
        "actor","property","other","via");

    private static String normalize(String value) {
        return Normalizer.normalize(value,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).strip();
    }

    private static void collectText(JsonNode value,StringBuilder text) {
        if (value.isTextual()) text.append(value.asText()).append('\n');
        else if (value.isArray()) value.forEach(child->collectText(child,text));
        else if (value.isObject()) value.fields().forEachRemaining(e->{
            if (!Set.of("id","kind","type","origin").contains(e.getKey())) collectText(e.getValue(),text);
        });
    }

    private static boolean matches(String material,JsonNode row) {
        for (String key:List.of("label","key","requirement","conditionText")) {
            var term=normalize(row.path(key).asText());
            if (!term.isEmpty() && material.contains(term)) return true;
        }
        return false;
    }

    private static void links(JsonNode value,Set<String> out) {
        if (value.isObject()) value.fields().forEachRemaining(e -> {
            if (LINKS.contains(e.getKey()) && e.getValue().isTextual()) out.add("K/"+e.getValue().asText());
            else if (e.getValue().isContainerNode()) links(e.getValue(),out);
        });
        else if (value.isArray()) value.forEach(child -> links(child,out));
    }

    static ObjectNode narrow(ObjectNode input) {
        var model=input.required("baseModel");
        var material=new StringBuilder();
        for (var name:List.of("fragments","answers","deferredQuestions"))
            collectText(input.path(name),material);
        String text=normalize(material.toString());
        var dependencies=new HashMap<String,Set<String>>();
        var outgoing=new HashMap<String,Set<String>>();
        var selected=new HashSet<String>();
        for (var group:Validation.GROUPS) for (var row:model.path(group)) {
            String address=Codec.address(row);
            var refs=new HashSet<String>();
            links(row,refs);
            dependencies.put(address,refs);
            if (matches(text,row)) {
                selected.add(address);
                selected.addAll(refs);
            }
            // Include inherited definitions and scoped rules, but don't flood the graph
            // by recursively expanding every neighbor's unrelated relationships.
            for (String field:List.of("child","scope"))
                if (row.has(field)) outgoing.computeIfAbsent("K/"+row.get(field).asText(),k->new HashSet<>()).add(address);
        }
        var seeds=Set.copyOf(selected);
        dependencies.forEach((address,refs)->{
            if (!Collections.disjoint(seeds,refs)) selected.add(address);
        });
        var queue=new ArrayDeque<>(selected);
        while (!queue.isEmpty()) {
            String key=queue.remove();
            for (var edges:List.of(dependencies,outgoing))
                for (String ref:edges.getOrDefault(key,Set.of())) if (selected.add(ref)) queue.add(ref);
        }

        ObjectNode result=JsonNodeFactory.instance.objectNode().setAll(input);
        var subset=result.putObject("baseModel");
        if (model.has("schemaVersion")) subset.set("schemaVersion",model.get("schemaVersion"));
        var index=result.putArray("conceptIndex");
        var reserved=result.putArray("reservedKeys");
        for (var group:Validation.GROUPS) {
            var rows=subset.putArray(group);
            for (var row:model.path(group)) {
                if (selected.contains(Codec.address(row))) rows.add(row);
                else if (group.equals("concepts")) index.addArray().add(row.get("key")).add(row.get("label"));
                else if (row.has("key")) reserved.add(row.get("key"));
            }
        }
        return result;
    }
}
