package demo;

import demo.sources.parser.MarkdownParser;

import static demo.Store.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.HashSet;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("p1")
@RequestMapping("/api/v1/ontologies/{ontologyId}/markdown-jobs")
class MarkdownJobs {
    private final JdbcTemplate db;
    private final Store store;
    private final TransactionTemplate tx;
    private final Sources sources;
    private final MarkdownKnowledge knowledge;
    private volatile Long active;

    MarkdownJobs(JdbcTemplate db, Store store, TransactionTemplate tx, Sources sources, MarkdownKnowledge knowledge) {
        this.db = db;
        this.store = store;
        this.tx = tx;
        this.sources = sources;
        this.knowledge = knowledge;
    }

    @PostMapping
    @Transactional
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Map<String,Integer> submit(@PathVariable String ontologyId, @RequestBody(required=false) byte[] bytes) {
        long oid = id(ontologyId);
        var ids = body(bytes,"versionIds").path("versionIds");
        if (!ids.isArray() || ids.isEmpty() || ids.size() > 100)
            throw fail(422,"INVALID_SHAPE","/versionIds","每次请选择 1 至 100 份 Markdown 资料");
        store.lock(oid);
        var unique = new HashSet<Long>();
        int accepted = 0;
        for (var item : ids) {
            if (!item.isTextual()) throw invalid("/versionIds");
            long vid = id(item.textValue());
            if (!unique.add(vid)) throw invalid("/versionIds");
            var row = db.queryForList("""
                SELECT s.id,s.kind,s.current_version_id,j.input_id FROM knowledge_source s
                LEFT JOIN markdown_job j ON j.source_id=s.id AND j.status IN ('QUEUED','RUNNING')
                JOIN knowledge_source_version v ON v.source_id=s.id
                WHERE s.ontology_id=? AND s.deleted_at IS NULL AND v.id=?
                """,oid,vid).stream().findFirst().orElseThrow(Store::missing);
            if (!"MARKDOWN".equals(row.get("kind"))) throw invalid("/versionIds");
            if (!Long.valueOf(vid).equals(row.get("current_version_id")))
                throw fail(409,"VERSION_CONFLICT","/versionIds","资料已有新版本，请刷新后重新选择");
            if (row.get("input_id") != null && !Long.valueOf(vid).equals(row.get("input_id")))
                throw fail(409,"PARSE_ACTIVE","/versionIds","旧版本仍在解析，请稍后重试");
            accepted += db.update("""
                INSERT INTO markdown_job(source_id,input_id) VALUES (?,?) ON CONFLICT DO NOTHING
                """,row.get("id"),vid);
        }
        return Map.of("accepted",accepted);
    }

    private record Job(long id,long sid,long input) {}

    @Scheduled(fixedDelay=750)
    void poll() {
        var job = db.query("""
            WITH next AS (SELECT id FROM markdown_job WHERE status='QUEUED'
                ORDER BY id LIMIT 1 FOR UPDATE SKIP LOCKED)
            UPDATE markdown_job j SET status='RUNNING',updated_at=clock_timestamp()
            FROM next WHERE j.id=next.id RETURNING j.id,j.source_id,j.input_id
            """,(rs,i)->new Job(rs.getLong(1),rs.getLong(2),rs.getLong(3)))
            .stream().findFirst().orElse(null);
        if (job == null) return;
        active = job.id();
        try {
            execute(job);
        } catch (Problem ex) {
            failed(job,ex.getMessage());
        } catch (RuntimeException ex) {
            failed(job,"后台解析异常，请检查服务后重试");
        } finally {
            active = null;
        }
    }

    private void execute(Job job) {
        var row = db.queryForList("""
            SELECT s.ontology_id,v.raw_content FROM knowledge_source s
            JOIN ontology o ON o.id=s.ontology_id
            JOIN knowledge_source_version v ON v.id=s.current_version_id
            WHERE s.id=? AND v.id=? AND s.deleted_at IS NULL AND o.deleted_at IS NULL
            """,job.sid(),job.input()).stream().findFirst().orElseThrow(Store::missing);
        String raw = (String)row.get("raw_content");
        ObjectNode parsed = MarkdownParser.parse(raw);
        knowledge.enrich(raw,parsed);

        // Publish the version and complete the job together. A lost worker cannot publish late.
        tx.executeWithoutResult(status -> {
            if (db.queryForList("SELECT id FROM markdown_job WHERE id=? AND status='RUNNING' FOR UPDATE",
                    Long.class,job.id()).isEmpty()) return;
            long vid = sources.publish((Long)row.get("ontology_id"),job.sid(),job.input(),raw,parsed);
            db.update("""
                UPDATE markdown_job SET status='SUCCEEDED',output_id=?,updated_at=clock_timestamp() WHERE id=?
                """,vid,job.id());
        });
    }

    private void failed(Job job,String message) {
        db.update("""
            UPDATE markdown_job SET status='FAILED',error_message=?,updated_at=clock_timestamp()
            WHERE id=? AND status='RUNNING'
            """,message,job.id());
    }

    @Scheduled(fixedDelay=30000)
    void heartbeat() {
        Long id = active;
        if (id != null)
            db.update("UPDATE markdown_job SET updated_at=clock_timestamp() WHERE id=? AND status='RUNNING'",id);
        db.update("""
            UPDATE markdown_job SET status='FAILED',error_message='任务中断，请核对用量后重试',
                updated_at=clock_timestamp()
            WHERE status='RUNNING' AND updated_at < now()-interval '5 minutes'
            """);
    }
}
