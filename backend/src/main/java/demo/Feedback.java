package demo;

import static demo.Store.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("p1")
@RequestMapping("/api/v1/ontologies/{ontologyId}/model-versions/{modelVersionId}/feedback")
class Feedback {
    private final JdbcTemplate db;
    private final Store store;
    private final Versions versions;

    Feedback(JdbcTemplate db, Store store, Versions versions) {
        this.db=db;
        this.store=store;
        this.versions=versions;
    }

    private static ObjectNode row(ResultSet rs,int index) throws SQLException {
        var item=JsonNodeFactory.instance.objectNode()
            .put("feedbackId",rs.getString("id"))
            .put("baseVersionId",rs.getString("base_version_id"))
            .put("target",rs.getString("target"))
            .put("text",rs.getString("body"))
            .put("revision",rs.getInt("revision"))
            .put("status",rs.getString("status"))
            .put("createdAt",rs.getTimestamp("created_at").toInstant().toString())
            .put("updatedAt",rs.getTimestamp("updated_at").toInstant().toString());
        if (rs.getString("run_id")!=null) item.put("runId",rs.getString("run_id"));
        return item;
    }

    private static String text(JsonNode input) {
        if (input.path("text").isTextual() && input.get("text").asText().codePoints()
                .allMatch(c->Character.isWhitespace(c) || Character.isSpaceChar(c)))
            throw fail(422,"INVALID_INPUT","/text","请填写意见内容");
        return required(input,"text",0);
    }

    private static int revision(JsonNode input,String path) {
        JsonNode value=input.path("revision");
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue()<1)
            throw invalid(path+"/revision");
        return value.intValue();
    }

    private static Problem conflict(String path) {
        return fail(409,"FEEDBACK_CONFLICT",path,"请检查意见所属版本、选择及最新草稿状态");
    }

    private void requireVersion(long oid,long mid) {
        if (!db.queryForObject("""
            select exists(select from model_version m join ontology o on m.ontology_id=o.id
            join generation_run r on m.run_id=r.id
            where o.id=? and m.id=? and o.deleted_at is null and r.status='SUCCEEDED')
            """,Boolean.class,oid,mid)) throw missing();
    }

    private void touch(long oid) {
        db.update("update ontology set updated_at=clock_timestamp() where id=?",oid);
    }

    @GetMapping
    @Transactional(readOnly=true)
    public List<ObjectNode> list(@PathVariable String ontologyId,@PathVariable String modelVersionId) {
        long oid=id(ontologyId), mid=id(modelVersionId);
        requireVersion(oid,mid);
        return db.query("""
            select * from feedback where ontology_id=? and base_version_id=? order by created_at,id
            """,Feedback::row,oid,mid);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public ObjectNode create(@PathVariable String ontologyId,@PathVariable String modelVersionId,
                             @RequestBody(required=false) byte[] bytes) {
        long oid=id(ontologyId), mid=id(modelVersionId);
        store.lock(oid);
        var model=versions.get(ontologyId,modelVersionId).required("model");
        var input=body(bytes,"target","text");
        if (input.has("target") && !input.get("target").isTextual()) throw invalid("/target");
        String target=input.path("target").asText();
        if (!target.equals("MODEL") && !Codec.evidenceMap(model).has(target))
            throw fail(422,"INVALID_TARGET","/target","意见对象在起点版本中不存在");
        var created=db.queryForObject("""
            insert into feedback(ontology_id,base_version_id,target,body) values (?,?,?,?) returning *
            """,Feedback::row,oid,mid,target,text(input));
        touch(oid);
        return created;
    }

    @PatchMapping("/{feedbackId}")
    @Transactional
    public ObjectNode edit(@PathVariable String ontologyId,@PathVariable String modelVersionId,
                           @PathVariable String feedbackId,@RequestBody(required=false) byte[] bytes) {
        var input=body(bytes,"revision","text");
        return change(id(ontologyId),id(modelVersionId),id(feedbackId),revision(input,""),text(input));
    }

    @DeleteMapping("/{feedbackId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void withdraw(@PathVariable String ontologyId,@PathVariable String modelVersionId,
                         @PathVariable String feedbackId,@RequestParam String revision) {
        if (!revision.matches("[1-9][0-9]{0,9}") || Long.parseLong(revision)>Integer.MAX_VALUE)
            throw fail(400,"INVALID_SHAPE","/revision","意见修订号无效");
        change(id(ontologyId),id(modelVersionId),id(feedbackId),Integer.parseInt(revision),null);
    }

    private ObjectNode change(long oid,long mid,long fid,int revision,String replacement) {
        store.lock(oid);
        var current=db.query("""
            select * from feedback where ontology_id=? and base_version_id=? and id=? for update
            """,Feedback::row,oid,mid,fid).stream().findFirst().orElseThrow(Store::missing);
        if (!current.get("status").asText().equals("DRAFT") || current.get("revision").asInt()!=revision)
            throw conflict("/revision");
        var changed=db.queryForObject("""
            update feedback set body=coalesce(?,body), status=?, revision=revision+1, updated_at=clock_timestamp()
            where id=? returning *
            """,Feedback::row,replacement,replacement==null?"WITHDRAWN":"DRAFT",fid);
        touch(oid);
        return changed;
    }

    // The caller owns the ontology lock. Lock rows by numeric ID, then reconstruct
    // the immutable snapshot in request order so prompt order stays deterministic.
    @Transactional(propagation=Propagation.MANDATORY)
    public ArrayNode select(long oid,long baseId,JsonNode refs,boolean lock) {
        requireVersion(oid,baseId);
        if (!refs.isArray()) throw invalid("/feedback");
        var expected=new LinkedHashMap<Long,Integer>();
        int index=0;
        for (var ref:refs) {
            String path="/feedback/"+index++;
            fields(ref,path,"feedbackId","revision");
            long fid;
            try { fid=id(ref.path("feedbackId").textValue()); }
            catch (Problem e) { throw invalid(path+"/feedbackId"); }
            if (expected.put(fid,revision(ref,path))!=null) throw conflict(path+"/feedbackId");
        }
        var result=JsonNodeFactory.instance.arrayNode();
        if (expected.isEmpty()) return result;
        var rows=db.query("""
            select f.* from feedback f
            where f.ontology_id=? and f.id in
            (select (value->>'feedbackId')::bigint from jsonb_array_elements(?::jsonb))
            order by f.id
            """+(lock?" for update of f":""),Feedback::row,oid,refs.toString());
        if (rows.size()!=expected.size()) throw missing();
        var byId=new HashMap<Long,ObjectNode>();
        for (var item:rows) byId.put(Long.parseLong(item.get("feedbackId").textValue()),item);
        for (var entry:expected.entrySet()) {
            var item=byId.get(entry.getKey());
            if (!item.get("baseVersionId").asText().equals(Long.toString(baseId)) ||
                !item.get("status").asText().equals("DRAFT") ||
                item.get("revision").intValue()!=entry.getValue())
                throw conflict("/feedback/"+result.size());
            result.add(item);
        }
        return result;
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public void bind(long oid,long rid,JsonNode selected) {
        if (selected.isEmpty()) return;
        int count=db.update("""
            update feedback f set run_id=?,status='LOCKED',revision=f.revision+1,updated_at=clock_timestamp()
            from jsonb_array_elements(?::jsonb) item
            where f.ontology_id=? and f.id=(item->>'feedbackId')::bigint and f.status='DRAFT'
              and f.revision=(item->>'revision')::int
            """,rid,selected.toString(),oid);
        if (count!=selected.size()) throw conflict("/feedback");
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public void finish(long oid,long rid,boolean success) {
        db.update("""
            with locked as (
                select id from feedback where ontology_id=? and run_id=? and status='LOCKED'
                order by id for update
            )
            update feedback set status=?,run_id=?,revision=revision+1,updated_at=clock_timestamp()
            where id in (select id from locked)
            """,oid,rid,success?"SUBMITTED":"DRAFT",success?rid:null);
    }
}
