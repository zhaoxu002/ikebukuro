package demo;

import static demo.Store.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("p1")
class Diffs {
    private static final JsonNodeFactory JSON=JsonNodeFactory.instance;
    private final JdbcTemplate db;

    Diffs(JdbcTemplate db) { this.db=db; }

    private record Version(ObjectNode model,JsonNode snapshot,Long parent) {}

    private Version load(long oid,long vid) {
        return db.query("""
            select m.turtle, m.evidence_map, r.base_version_id, r.snapshot - 'payload' as snapshot
            from model_version m
            join generation_run r on r.id=m.run_id and r.ontology_id=m.ontology_id
            join ontology o on o.id=m.ontology_id
            where o.id=? and m.id=? and o.deleted_at is null and r.status='SUCCEEDED'
            """,(rs,i)->new Version(
                Codec.restore(rs.getString("turtle"),parseJson(rs.getString("evidence_map"))),
                parseJson(rs.getString("snapshot")),rs.getObject("base_version_id",Long.class)),
            oid,vid).stream().findFirst().orElseThrow(Store::missing);
    }

    @GetMapping("/api/v1/ontologies/{ontologyId}/model-versions/{modelVersionId}/diff")
    @Transactional(readOnly=true)
    public ObjectNode diff(@PathVariable String ontologyId,@PathVariable String modelVersionId,
                           @RequestParam String fromVersionId) {
        long oid=id(ontologyId), from=id(fromVersionId), to=id(modelVersionId);
        var before=load(oid,from);
        var after=load(oid,to);
        var result=JSON.objectNode().put("fromVersionId",fromVersionId).put("toVersionId",modelVersionId);
        var feedback=result.putArray("feedback");
        if (Objects.equals(after.parent(),from)) after.snapshot().path("feedback").forEach(feedback::add);
        result.set("changes",compare(before.model(),before.snapshot(),after.model(),after.snapshot(),feedback));
        return result;
    }

    public boolean unchanged(long oid,long baseId,JsonNode newSnapshot,JsonNode newModel) {
        var before=load(oid,baseId);
        return compare(before.model(),before.snapshot(),newModel,newSnapshot,JSON.arrayNode()).isEmpty();
    }

    public ObjectNode remap(long oid,long baseId,ObjectNode newSnapshot,ArrayNode findings) {
        var before=load(oid,baseId);
        return rebind(before.model(),before.snapshot(),newSnapshot,findings);
    }

    // Short IDs are scoped to a single run. Typed identities avoid text concatenation
    // collisions even when questions or answers themselves contain newlines.
    private record Evidence(String kind,String first,String second) {}

    private static Map<String,Evidence> identities(JsonNode snapshot) {
        var result=new HashMap<String,Evidence>();
        snapshot.path("refs").fields().forEachRemaining(entry->{
            var ref=entry.getValue();
            String kind=ref.required("kind").asText();
            Evidence value=switch (kind) {
                case "FILE" -> new Evidence(kind,ref.required("versionId").asText(),ref.required("localId").asText());
                case "GOAL" -> new Evidence(kind,snapshot.required("goal").asText(),null);
                case "ANSWER" -> {
                    var answer=snapshot.required("answers").required(ref.required("answerIndex").intValue());
                    yield new Evidence(kind,answer.required("question").asText(),answer.required("answer").asText());
                }
                default -> throw new IllegalStateException("Unknown evidence kind");
            };
            result.put(entry.getKey(),value);
        });
        return result;
    }

    static ObjectNode rebind(ObjectNode model,JsonNode oldSnapshot,JsonNode current,ArrayNode findings) {
        var old=identities(oldSnapshot);
        var reverse=new HashMap<Evidence,String>();
        identities(current).forEach((key,value)->reverse.merge(value,key,(a,b)->a.compareTo(b)<=0?a:b));
        var copy=model.deepCopy();
        for (String group:Validation.GROUPS) {
            int index=0;
            for (var row:copy.path(group)) {
                var parts=new ArrayList<JsonNode>();
                parts.add(row);
                row.path("exceptions").forEach(parts::add);
                for(int j=0;j<parts.size();j++) {
                    var part=parts.get(j);
                    String suffix=j==0?"":"/exceptions/"+(j-1);
                    var rebound=new LinkedHashSet<String>();
                    int dropped=0;
                    for (var id:part.required("evidenceIds")) {
                        String next=reverse.get(old.get(id.asText()));
                        if (next==null) dropped++;
                        else rebound.add(next);
                    }
                    rebound.forEach(((ObjectNode)part).putArray("evidenceIds")::add);
                    if (dropped>0) findings.addObject().put("severity","WARNING").put("code","EVIDENCE_DROPPED")
                        .put("path","/baseModel/"+group+"/"+index+suffix+"/evidenceIds")
                        .put("message","修订起点中有 "+dropped+" 条依据已不在本轮输入中，已移除引用");
                }
                index++;
            }
        }
        return copy;
    }

    private static Map<String,Map<String,Object>> index(JsonNode model,JsonNode snapshot) {
        var refs=identities(snapshot);
        var result=new HashMap<String,Map<String,Object>>();
        for (String group:Validation.GROUPS) {
            for (var row:model.path(group)) {
                String address=row.has("key") ? "K/"+row.get("key").asText()
                    : "I/"+row.required("child").asText()+"/"+row.required("parent").asText();
                var fields=new HashMap<String,Object>();
                fields.put("type",group);
                row.fields().forEachRemaining(e->fields.put(e.getKey(),e.getValue()));
                var evidence=new HashSet<Evidence>();
                for (var id:row.required("evidenceIds")) evidence.add(Objects.requireNonNull(refs.get(id.asText())));
                fields.put("evidenceIds",evidence);
                if(row.has("exceptions")) {
                    var exceptions=new ArrayList<Map<String,Object>>();
                    for(var ex:row.get("exceptions")) {
                        var body=(ObjectNode)ex.deepCopy();
                        var ids=new HashSet<Evidence>();
                        for(var id:body.remove("evidenceIds")) ids.add(Objects.requireNonNull(refs.get(id.asText())));
                        exceptions.add(Map.of("body",body,"sources",ids));
                    }
                    fields.put("exceptions",exceptions);
                }
                result.put(address,fields);
            }
        }
        return result;
    }

    static ArrayNode compare(JsonNode before,JsonNode oldSnapshot,JsonNode after,JsonNode newSnapshot,ArrayNode feedback) {
        var left=index(before,oldSnapshot);
        var right=index(after,newSnapshot);
        var targets=new TreeSet<>(left.keySet());
        targets.addAll(right.keySet());
        var matches=new HashMap<String,ArrayNode>();
        for (var f:feedback) {
            matches.computeIfAbsent(f.required("target").asText(),k->JSON.arrayNode()).add(f.required("feedbackId"));
        }
        var changes=JSON.arrayNode();
        for (String target:targets) {
            var a=left.getOrDefault(target,Map.of());
            var b=right.getOrDefault(target,Map.of());
            var fields=new TreeSet<>(a.keySet());
            fields.addAll(b.keySet());
            fields.removeIf(field->Objects.equals(a.get(field),b.get(field)));
            if (fields.isEmpty() && !matches.containsKey(target)) continue;
            String change=a.isEmpty()?"ADDED":b.isEmpty()?"REMOVED":fields.isEmpty()?"UNCHANGED":"MODIFIED";
            var row=changes.addObject().put("target",target).put("change",change);
            fields.forEach(row.putArray("fields")::add);
            row.set("feedbackIds",matches.getOrDefault(target,JSON.arrayNode()));
        }
        return changes;
    }
}
