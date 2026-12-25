package demo;

import static demo.Store.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.vocabulary.OWL;
import org.apache.jena.vocabulary.RDF;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.io.StringReader;
import java.net.URI;
import java.sql.*;
import java.util.*;

@RestController
@RequestMapping("/api/v1/ontologies")
@Profile("p1")
@Transactional(readOnly=true)
class Ontologies {
    private final JdbcTemplate db;
    private final Store store;
    private final String prefix;

    Ontologies(JdbcTemplate db, Store store,
               @Value("${P1_NAMESPACE_PREFIX:https://example.org/ontology/}") String prefix) {
        this.db=db;
        this.store=store;
        URI uri=URI.create(prefix);
        if (!uri.isAbsolute() || uri.getRawFragment()!=null) throw new IllegalArgumentException("Invalid namespace prefix");
        this.prefix=prefix;
    }

    private static final String SELECT = """
        select o.*, (select count(*) from knowledge_source where ontology_id=o.id and deleted_at is null) sources,
          (select max(id) from generation_run where ontology_id=o.id) last_run,
          (select id from generation_run where ontology_id=o.id and status in ('QUEUED','RUNNING')) active_run,
          latest.id latest_version, m.turtle
        from ontology o
        left join lateral (select id from model_version where ontology_id=o.id order by id desc limit 1) latest on true
        left join model_version m on m.ontology_id=o.id and m.id=coalesce(o.adopted_version_id,latest.id)
        where o.deleted_at is null
        """;

    private static ObjectNode row(ResultSet r,int index) throws SQLException {
        var result=JsonNodeFactory.instance.objectNode()
            .put("ontologyId",r.getString("id")).put("name",r.getString("name"))
            .put("goal",r.getString("goal")).put("namespace",r.getString("namespace"))
            .put("revision",r.getInt("revision")).put("sourceCount",r.getInt("sources"))
            .put("createdAt",r.getTimestamp("created_at").toInstant().toString())
            .put("updatedAt",r.getTimestamp("updated_at").toInstant().toString());
        result.set("workspace",parseJson(r.getString("workspace")));
        result.put("adoptedVersionId",r.getString("adopted_version_id"))
            .put("latestVersionId",r.getString("latest_version"))
            .put("activeRunId",r.getString("active_run")).put("lastRunId",r.getString("last_run"));
        for (String key : List.of("adoptedVersionId","latestVersionId","activeRunId","lastRunId"))
            if (result.get(key).isNull()) result.remove(key);
        int concepts=0, relations=0;
        if (r.getString("turtle")!=null) {
            var graph=ModelFactory.createDefaultModel().read(new StringReader(r.getString("turtle")),null,"TTL");
            concepts=graph.listResourcesWithProperty(RDF.type,OWL.Class).toList().size();
            relations=graph.listResourcesWithProperty(RDF.type,OWL.ObjectProperty).toList().size();
        }
        return result.put("conceptCount",concepts).put("relationCount",relations);
    }

    @GetMapping
    public List<ObjectNode> list() {
        return db.query(SELECT+" order by o.updated_at desc, o.id desc",Ontologies::row);
    }

    @GetMapping("/{ontologyId}")
    public ObjectNode get(@PathVariable String ontologyId) {
        return db.query(SELECT+" and o.id=?",Ontologies::row,id(ontologyId))
            .stream().findFirst().orElseThrow(Store::missing);
    }

    @PostMapping
    @Transactional
    @ResponseStatus(HttpStatus.CREATED)
    public ObjectNode create(@RequestBody(required=false) byte[] bytes) {
        var input=body(bytes,"name","goal");
        var oid=db.queryForObject("insert into ontology(name,goal,namespace) values (?,?,?) returning id",
            Long.class,required(input,"name",120),required(input,"goal",0),prefix+UUID.randomUUID()+"#");
        return get(oid.toString());
    }

    private ObjectNode locked(long oid,int revision) {
        var workspace=store.lock(oid);
        if (db.queryForObject("select revision from ontology where id=?",Integer.class,oid)!=revision)
            throw fail(409,"STALE_REVISION","/revision","本体已更新，请刷新后重试");
        return workspace;
    }

    @DeleteMapping("/{ontologyId}")
    @Transactional
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void archive(@PathVariable String ontologyId,@RequestParam String revision) {
        long oid=id(ontologyId);
        if (!revision.matches("[1-9][0-9]{0,9}") || Long.parseLong(revision)>Integer.MAX_VALUE)
            throw fail(400,"INVALID_SHAPE","/revision","修订号无效");
        locked(oid,Integer.parseInt(revision));
        db.update("update ontology set revision=revision+1,deleted_at=now(),updated_at=clock_timestamp() where id=?",oid);
    }

    @PutMapping("/{ontologyId}")
    @Transactional
    public ObjectNode update(@PathVariable String ontologyId,@RequestBody(required=false) byte[] bytes) {
        long oid=id(ontologyId);
        var input=body(bytes,"name","goal","workspace","revision");
        var rev=input.path("revision");
        if (!rev.isIntegralNumber() || !rev.canConvertToInt() || rev.intValue()<1) throw invalid("/revision");
        var old=locked(oid,rev.intValue());
        String name=required(input,"name",120), goal=required(input,"goal",0);
        var ws=input.path("workspace");
        fields(ws,"/workspace","sourceVersionIds","allowPartial","decisions","clarificationRunId");
        for (String key:List.of("sourceVersionIds","decisions"))
            if (!ws.path(key).isArray()) throw invalid("/workspace/"+key);
        if (!ws.path("allowPartial").isBoolean()) throw invalid("/workspace/allowPartial");
        validateSelection(oid,ws);
        validateAnswers(oid,goal,ws,old);
        db.update("""
            update ontology set name=?,goal=?,workspace=?::jsonb,revision=revision+1,updated_at=clock_timestamp()
            where id=?
            """,name,goal,ws.toString(),oid);
        return get(ontologyId);
    }

    private static long reference(JsonNode n,String path) {
        if (!n.isTextual()) throw invalid(path);
        try { return id(n.textValue()); }
        catch (Problem e) { throw invalid(path); }
    }

    private void validateSelection(long oid,JsonNode ws) {
        var selected=ws.get("sourceVersionIds");
        if (selected.isEmpty()) return;
        Map<Long,String> paths=new LinkedHashMap<>();
        for (int i=0;i<selected.size();i++) {
            String path="/workspace/sourceVersionIds/"+i;
            if (paths.put(reference(selected.get(i),path),path)!=null) throw invalid(path);
        }
        var rows=db.queryForList("""
            select v.id,s.id sid,v.parse_status from knowledge_source s
            join knowledge_source_version v on v.source_id=s.id
            where s.ontology_id=? and s.deleted_at is null and v.id in
              (select value::bigint from jsonb_array_elements_text(?::jsonb))
            order by s.id for update of s
            """,oid,selected.toString());
        if (rows.size()!=paths.size()) throw missing();
        var seen=new HashSet<>();
        for (var row:rows) {
            String path=paths.get(row.get("id"));
            if (!seen.add(row.get("sid"))) throw fail(422,"DUPLICATE_SOURCE",path,"同一资料只能选一个版本");
            if ("FAILED".equals(row.get("parse_status"))) throw fail(422,"PARSE_FAILED",path,"解析失败的资料不能入选");
            if ("PARTIAL".equals(row.get("parse_status")) && !ws.get("allowPartial").booleanValue())
                throw fail(422,"PARTIAL_NOT_ALLOWED",path,"请先确认使用部分解析的资料");
        }
    }

    private boolean sameSelection(JsonNode a,JsonNode b) {
        return a.path("sourceVersionIds").equals(b.path("sourceVersionIds"))
            && a.path("allowPartial").equals(b.path("allowPartial"));
    }

    private void validateAnswers(long oid,String goal,JsonNode ws,JsonNode old) {
        var decisions=ws.get("decisions");
        var stale=fail(422,"STALE_QUESTIONS","/workspace/clarificationRunId","请清除与当前目标或资料不符的问答");
        if (!ws.has("clarificationRunId")) {
            if (!decisions.isEmpty()) throw stale;
            return;
        }
        long rid=reference(ws.get("clarificationRunId"),"/workspace/clarificationRunId");
        if (!sameSelection(ws,old) || !goal.equals(db.queryForObject("select goal from ontology where id=?",String.class,oid)))
            throw stale;
        var runs=db.queryForList("""
            select snapshot,questions from generation_run
            where id=? and ontology_id=? and questions is not null and status='SUCCEEDED'
            """,rid,oid);
        if (runs.isEmpty()) throw stale;
        var snapshot=parseJson(runs.getFirst().get("snapshot").toString());
        if (!goal.equals(snapshot.path("goal").asText()) || !sameSelection(ws,snapshot.path("workspace"))) throw stale;
        Set<String> available=new HashSet<>();
        parseJson(runs.getFirst().get("questions").toString()).path("questions")
            .forEach(q->available.add(q.path("questionId").asText()));
        int i=0;
        for (var d:decisions) {
            String path="/workspace/decisions/"+i++;
            fields(d,path,"questionId","state","text");
            if (!available.remove(d.path("questionId").textValue())) throw invalid(path+"/questionId");
            switch (d.path("state").asText()) {
                case "ANSWERED" -> {
                    try { required(d,"text",0); } catch (Problem e) { throw invalid(path+"/text"); }
                }
                case "UNSURE","SKIPPED" -> { if (d.has("text")) throw invalid(path+"/text"); }
                default -> throw invalid(path+"/state");
            }
        }
    }
}
