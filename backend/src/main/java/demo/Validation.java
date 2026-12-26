package demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;

class Validation {
    static final List<String> GROUPS = List.of("concepts","dataProperties","relations","inheritances","constraints","policies");
    private static final List<List<String>> REFS = List.of(List.of(),List.of("owner"),
        List.of("source","target"),List.of("child","parent"));
    private static final Set<String> TYPES = Set.of("string","boolean","integer","decimal","date","dateTime");
    private final List<Finding> warnings = new ArrayList<>();
    private final Set<String> keys = new HashSet<>(), concepts = new HashSet<>(),
        evidence = new HashSet<>(), connected = new HashSet<>();
    private final Map<String,Set<String>> parents = new HashMap<>();

    static class Invalid extends RuntimeException {
        final String code,path;
        Invalid(String code,String path,String message) {
            super(message);
            this.code=code;
            this.path=path;
        }
    }

    // Only the preflight collector continues after errors. Final validation always fails closed.
    private List<Invalid> errors;

    static List<Invalid> coreErrors(JsonNode model,JsonNode refs) {
        var check=new Validation();
        check.errors=new ArrayList<>();
        refs.fieldNames().forEachRemaining(check.evidence::add);
        check.fields(model,"",GROUPS.subList(0,4));
        check.checkCore(model);
        return check.errors;
    }

    private void problem(String code,String path,String message) {
        var error=new Invalid(code,path,message);
        if (errors==null) throw error;
        errors.add(error);
    }

    private void shape(boolean valid,String path) {
        if (!valid) problem("INVALID_SHAPE",path,"请检查字段、类型或非空约束");
    }

    private void fields(JsonNode n,String path,Collection<String> allowed) {
        shape(n.isObject(),path);
        n.fieldNames().forEachRemaining(k -> shape(allowed.contains(k),
            path+"/"+k.replace("~","~0").replace("/","~1")));
    }

    private void structure(JsonNode n,int group,String p) {
        var names = new HashSet<>(REFS.get(group));
        if (group!=3) names.addAll(List.of("key","label","description"));
        if (group==1) names.add("dataType");
        names.add("evidenceIds");
        fields(n,p,names);
        if (!n.isObject()) return;
        names.remove("evidenceIds");
        for (String f:names) {
            if (f.equals("description") && !n.has(f)) continue;
            shape(n.path(f).isTextual() && !n.get(f).asText().isBlank(),p+"/"+f);
            if (n.path(f).isTextual() && (f.equals("label") || f.equals("description")))
                ((ObjectNode)n).put(f,n.get(f).asText().strip());
        }
        if (group!=3) shape(n.path("key").asText().matches("[A-Za-z][A-Za-z0-9_]*"),p+"/key");
        var ids=n.path("evidenceIds");
        shape(ids.isArray(),p+"/evidenceIds");
        if (!ids.isArray()) return;
        Set<String> seen=new HashSet<>();
        for (int i=0;i<ids.size();i++)
            shape(ids.get(i).isTextual() && seen.add(ids.get(i).asText()),p+"/evidenceIds/"+i);
    }

    List<Finding> check(JsonNode model,JsonNode context) {
        boolean v2=model.has("schemaVersion");
        var allowed=new ArrayList<>(GROUPS.subList(0,4));
        if(v2) {
            allowed.add("schemaVersion");
            allowed.addAll(Rules.GROUPS);
        }
        fields(model,"",allowed);
        context.get("fragments").forEach(f->evidence.add(f.get("id").asText()));
        checkCore(model);
        if(v2) new Rules(model,parents,concepts,evidence).check(keys);
        return warnings;
    }

    Rules ruleContext(JsonNode model,JsonNode refs) {
        refs.fieldNames().forEachRemaining(evidence::add);
        checkCore(model);
        return new Rules(model,parents,concepts,evidence);
    }

    private void checkCore(JsonNode model) {
        for (int g=0;g<4;g++) {
            String group=GROUPS.get(g);
            var rows=model.path(group);
            shape(rows.isArray(),"/"+group);
            if (!rows.isArray()) continue;
            for (int i=0;i<rows.size();i++) structure(rows.get(i),g,"/"+group+"/"+i);
        }
        if (model.path("concepts").isArray() && model.get("concepts").isEmpty()) problem("EMPTY_MODEL","/concepts","至少需要一个概念");
        for (int g=0;g<4;g++) {
            String group=GROUPS.get(g);
            int i=0;
            if (!model.path(group).isArray()) continue;
            for (var row:model.get(group)) {
                if (row.isObject()) validate(row,g,"/"+group+"/"+i);
                i++;
            }
        }
        if (errors!=null) return;
        if (concepts.size()>1) {
            int i=0;
            for (var row:model.get("concepts")) {
                if (!connected.contains(row.get("key").asText()))
                    warnings.add(new Finding("WARNING","ISOLATED_CONCEPT","/concepts/"+i,"未连接其他概念"));
                i++;
            }
        }
    }

    private void validate(JsonNode n,int g,String p) {
        String key=n.path("key").asText();
        if (g!=3 && !key.isBlank() && !keys.add(key)) problem("DUPLICATE_KEY",p+"/key","标识已存在");
        if (g==0 && !key.isBlank()) concepts.add(key);
        if (g==1 && n.path("dataType").isTextual() && !TYPES.contains(n.get("dataType").asText()))
            problem("UNSUPPORTED_DATATYPE",p+"/dataType","不支持此数据类型");
        for (String f:REFS.get(g)) {
            if (!n.path(f).isTextual()) continue;
            String ref=n.get(f).asText();
            if (!concepts.contains(ref)) problem("UNKNOWN_CONCEPT",p+"/"+f,"未找到引用的概念");
            if (g>=2) connected.add(ref);
        }
        if (g==3 && n.path("child").isTextual() && n.path("parent").isTextual()) {
            String child=n.get("child").asText(), parent=n.get("parent").asText();
            if (!parents.computeIfAbsent(child,k->new HashSet<>()).add(parent))
                problem("DUPLICATE_INHERITANCE",errors==null?p:p+"/parent","继承重复");
            var queue=new ArrayDeque<String>();
            var visited=new HashSet<String>();
            queue.add(parent);
            while (!queue.isEmpty()) {
                String next=queue.remove();
                if (next.equals(child)) {
                    problem("INHERITANCE_CYCLE",p+"/parent","继承形成环路");
                    break;
                }
                if (visited.add(next)) queue.addAll(parents.getOrDefault(next,Set.of()));
            }
        }
        var ids=n.path("evidenceIds");
        if (!ids.isArray()) return;
        if (ids.isEmpty()) warnings.add(new Finding("WARNING","NO_EVIDENCE",p+"/evidenceIds","缺少依据"));
        for (int i=0;i<ids.size();i++)
            if (ids.get(i).isTextual() && !evidence.contains(ids.get(i).asText()))
                problem("INVALID_EVIDENCE",p+"/evidenceIds/"+i,"未知证据");
    }
}
