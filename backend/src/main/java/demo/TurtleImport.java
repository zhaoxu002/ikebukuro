package demo;

import static demo.Store.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("p1")
@RequestMapping("/api/v1/ontologies/{ontologyId}/model-versions")
class TurtleImport {
    private final Store store;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final ObjectMapper json;
    private final Versions versions;

    TurtleImport(Store store,JdbcTemplate db,TransactionTemplate tx,ObjectMapper json,Versions versions) {
        this.store=store;
        this.db=db;
        this.tx=tx;
        this.json=json;
        this.versions=versions;
    }

    @PostMapping("/import-turtle")
    public ObjectNode upload(@PathVariable String ontologyId,@RequestBody(required=false) byte[] data) {
        long oid=id(ontologyId);
        if (data!=null && data.length>32*1024*1024) throw tooLarge();
        var req=body(data,"content","baseIri","revision","previewOnly");
        var rev=req.path("revision");
        if (!rev.isIntegralNumber() || !rev.canConvertToInt() || rev.asInt()<1) throw invalid("/revision");
        if (!req.path("previewOnly").isBoolean()) throw invalid("/previewOnly");
        String raw=required(req,"content",0);
        if (raw.startsWith("\uFEFF")) raw=raw.substring(1);
        if (raw.getBytes(StandardCharsets.UTF_8).length>5*1024*1024) throw tooLarge();
        var rows=db.queryForList("select namespace,goal,revision from ontology where id=? and deleted_at is null",oid);
        if (rows.isEmpty()) throw missing();
        var record=rows.getFirst();
        if (rev.asInt()!=(int)record.get("revision")) throw stale();
        String ns=(String)record.get("namespace");
        String base=req.has("baseIri") ? required(req,"baseIri",2048) : ns.substring(0,ns.length()-1);
        try {
            var uri=URI.create(base);
            if (!uri.isAbsolute() || uri.isOpaque() || uri.getFragment()!=null) throw invalid("/baseIri");
        } catch (IllegalArgumentException e) { throw invalid("/baseIri"); }

        var graph=TurtleProjection.read(raw,base);
        var projection=new TurtleProjection().convert(graph,ns);
        var preview=projection.preview();
        var result=json.createObjectNode().put("triples",projection.triples()).put("baseIri",base);
        for (String group:Validation.GROUPS) result.put(group,preview.model().path(group).size());
        result.set("findings",json.valueToTree(preview.findings()));
        if (req.get("previewOnly").asBoolean()) return result;

        String key="ttl_"+UUID.randomUUID();
        var snap=json.createObjectNode().put("goal",(String)record.get("goal")).put("namespace",ns)
            .put("turtleKey",key).put("turtleSource",raw).put("baseIri",base);
        snap.set("iris",projection.iris());
        snap.putArray("answers");
        snap.putArray("feedback");
        snap.putArray("processedVersions");
        snap.putObject("refs").putObject("T1").put("kind","TURTLE").put("turtleKey",key);
        return tx.execute(status->{
            snap.set("workspace",store.lock(oid));
            if (rev.asInt()!=db.queryForObject("select revision from ontology where id=?",Integer.class,oid)) throw stale();
            Long rid=db.queryForObject("""
                insert into generation_run(ontology_id,task,request_key,request_hash,snapshot,findings,status)
                values (?,'IMPORT',?,?,?::jsonb,?::jsonb,'SUCCEEDED') returning id
                """,Long.class,oid,key,Runs.hash(req),snap.toString(),result.get("findings").toString());
            long vid=versions.save(oid,rid,preview);
            db.update("update ontology set updated_at=clock_timestamp() where id=?",oid);
            return result.put("modelVersionId",Long.toString(vid));
        });
    }

    private static Problem tooLarge() {
        return fail(413,"FILE_TOO_LARGE","/content","Turtle 文件不能超过 5 MiB");
    }

    private static Problem stale() {
        return fail(409,"STALE_REVISION","/revision","工作区已更新，请刷新后重新导入");
    }
}
