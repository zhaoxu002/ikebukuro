package demo;

import demo.sources.parser.MarkdownParser;
import demo.sources.parser.SqlParser;

import static demo.Store.*;
import static java.nio.charset.StandardCharsets.UTF_8;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("p1")
@RequestMapping("/api/v1/ontologies/{ontologyId}/sources")
@Transactional(readOnly = true)
class Sources {
    private static final int MAX_BYTES = 5 * 1024 * 1024;
    private static final String SUMMARY = """
        SELECT s.id AS source_id, s.name, s.kind, v.id AS version_id, v.version_no,
               v.parse_status, v.created_at, v.parser_version, v.content_hash,
               jsonb_array_length(v.parsed_content->'fragments') AS fragment_count,
               jsonb_array_length(v.parsed_content->'issues') AS issue_count
        """;
    private static final String ACTIVE = """
        FROM knowledge_source s
        JOIN knowledge_source_version v ON v.source_id = s.id
        JOIN ontology o ON o.id = s.ontology_id
        WHERE o.id = ? AND o.deleted_at IS NULL AND s.deleted_at IS NULL
        """;
    private static final String CURRENT = SUMMARY + """
        , (SELECT jsonb_strip_nulls(jsonb_build_object('jobId',j.id::text,'status',j.status,
                 'inputVersionId',j.input_id::text,'outputVersionId',j.output_id::text,'message',j.error_message))
           FROM markdown_job j WHERE j.source_id=s.id AND (j.input_id=v.id OR j.output_id=v.id
                OR j.status IN ('QUEUED','RUNNING'))
           ORDER BY j.id DESC LIMIT 1) AS job
        """ + ACTIVE + " AND v.id = s.current_version_id";
    private final Store store;
    private final JdbcTemplate db;

    private final TransactionTemplate tx;
    private final MarkdownKnowledge knowledge;

    Sources(Store store, JdbcTemplate db, TransactionTemplate tx, MarkdownKnowledge knowledge) {
        this.tx = tx;
        this.knowledge = knowledge;
        this.store = store;
        this.db = db;
    }

    private static ObjectNode summary(ResultSet rs, int index) throws SQLException {
        return JsonNodeFactory.instance.objectNode()
            .put("versionId", rs.getString("version_id"))
            .put("versionNo", rs.getInt("version_no"))
            .put("parseStatus", rs.getString("parse_status"))
            .put("createdAt", rs.getTimestamp("created_at").toInstant().toString())
            .put("parserVersion", rs.getString("parser_version"))
            .put("contentHash", rs.getString("content_hash"))
            .put("fragmentCount", rs.getInt("fragment_count"))
            .put("issueCount", rs.getInt("issue_count"));
    }

    private static ObjectNode source(ResultSet rs, int index) throws SQLException {
        ObjectNode result = JsonNodeFactory.instance.objectNode()
            .put("sourceId", rs.getString("source_id"))
            .put("name", rs.getString("name"))
            .put("type", rs.getString("kind"))
            .set("current", summary(rs, index));
        if (rs.getString("job") != null) result.set("parseJob", parseJson(rs.getString("job")));
        return result;
    }

    @GetMapping
    public List<ObjectNode> list(@PathVariable String ontologyId) {
        long oid = id(ontologyId);
        store.visible(oid);
        return db.query(CURRENT + " ORDER BY s.updated_at DESC, s.id DESC", Sources::source, oid);
    }

    private ObjectNode current(long oid, long sid, boolean lock) {
        String query = CURRENT + " AND s.id = ?" + (lock ? " FOR UPDATE OF s" : "");
        return db.query(query, Sources::source, oid, sid).stream().findFirst().orElseThrow(Store::missing);
    }

    @GetMapping("/{sourceId}")
    public ObjectNode get(@PathVariable String ontologyId, @PathVariable String sourceId) {
        return current(id(ontologyId), id(sourceId), false);
    }

    @GetMapping("/{sourceId}/versions")
    public List<ObjectNode> history(@PathVariable String ontologyId, @PathVariable String sourceId) {
        var versions = db.query(SUMMARY + ACTIVE + " AND s.id = ? ORDER BY v.version_no DESC",
            Sources::summary, id(ontologyId), id(sourceId));
        if (versions.isEmpty()) throw missing();
        return versions;
    }

    @GetMapping("/{sourceId}/versions/{versionId}")
    public ObjectNode version(@PathVariable String ontologyId, @PathVariable String sourceId,
                              @PathVariable String versionId) {
        String query = SUMMARY + ", v.raw_content, v.parsed_content " + ACTIVE + " AND s.id = ? AND v.id = ?";
        return db.query(query, (rs, i) -> {
            var result = summary(rs, i).put("sourceId", rs.getString("source_id"))
                .put("rawContent", rs.getString("raw_content"));
            result.set("parsedContent", parseJson(rs.getString("parsed_content")));
            return result;
        }, id(ontologyId), id(sourceId), id(versionId)).stream().findFirst().orElseThrow(Store::missing);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ObjectNode create(@PathVariable String ontologyId, @RequestBody(required=false) byte[] bytes) {
        long oid = id(ontologyId);
        var input = body(bytes, "name", "type", "content", "parseMode");
        String name = required(input, "name", 255);
        String type = required(input, "type", 0);
        if (!type.equals("SQL") && !type.equals("MARKDOWN"))
            throw fail(422, "INVALID_SHAPE", "/type", "请选择 SQL 或 MARKDOWN");
        store.visible(oid);
        var document = parse(type, input, oid, null, null);
        return tx.execute(status -> {
            store.lock(oid);
            long sid = db.queryForObject("""
                INSERT INTO knowledge_source(ontology_id, name, kind) VALUES (?, ?, ?) RETURNING id
                """, Long.class, oid, name, type);
            return append(oid, sid, 1, document);
        });
    }

    private static boolean validVersion(String base) {
        if (base == null || !base.matches("[1-9][0-9]{0,18}")) return false;
        try { return Long.parseLong(base) > 0; }
        catch (NumberFormatException ex) { return false; }
    }

    private ObjectNode checkBase(long oid, long sid, String base) {
        ObjectNode source = current(oid, sid, true);
        if (!source.at("/current/versionId").asText().equals(base))
            throw fail(409, "VERSION_CONFLICT", "/baseVersionId", "资料已有新版本，请刷新后重试");
        return source;
    }

    @PostMapping("/{sourceId}/versions")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ObjectNode replace(@PathVariable String ontologyId, @PathVariable String sourceId,
                              @RequestBody(required=false) byte[] bytes) {
        long oid = id(ontologyId), sid = id(sourceId);
        var input = body(bytes, "baseVersionId", "content", "parseMode");
        String base = required(input, "baseVersionId", 19);
        if (!validVersion(base))
            throw fail(422, "INVALID_SHAPE", "/baseVersionId", "版本标识不合法");
        var type = current(oid, sid, false).required("type").asText();
        var document = parse(type, input, oid, sid, base);
        return tx.execute(status -> {
            store.lock(oid);
            var source = checkBase(oid, sid, base);
            return append(oid, sid, source.at("/current/versionNo").asInt()+1, document);
        });
    }

    private static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private record Document(String text, String hash, ObjectNode parsed, String parser) {}

    private Document parse(String type, ObjectNode input, long oid, Long sid, String base) {
        boolean sql = type.equals("SQL");
        String mode = input.has("parseMode") ? required(input,"parseMode",6) : "STATIC";
        if (!mode.equals("STATIC") && !(mode.equals("LLM") && !sql)) throw invalid("/parseMode");
        if (!input.path("content").isTextual()) throw invalid("/content");
        String text = input.get("content").textValue();
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        byte[] encoded = text.getBytes(UTF_8);
        if (encoded.length > MAX_BYTES)
            throw fail(413, "FILE_TOO_LARGE", "/content", "单份资料不能超过 5 MiB");
        if (text.codePoints().allMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c))
                || text.indexOf(0) >= 0 || !UTF_8.newEncoder().canEncode(text))
            throw fail(422, "INVALID_CONTENT", "/content", "请提供非空 UTF-8 文本，不能含 NUL");

        ObjectNode parsed = sql ? SqlParser.parse(text) : MarkdownParser.parse(text);
        String parser = sql ? "pg-ddl-2" : "markdown-1";
        if (mode.equals("LLM")) {
            // Check before spending tokens, release locks during I/O, then recheck at commit.
            tx.executeWithoutResult(status -> {
                store.lock(oid);
                if (sid != null) checkBase(oid, sid, base);
            });
            enrich(oid,sid,text,parsed);
            parser = MarkdownKnowledge.VERSION;
        }
        return new Document(text,hash(encoded),parsed,parser);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void enrich(long oid,Long sid,String text,ObjectNode parsed) {
        JsonNode previous=null;
        if (sid!=null) {
            var ids=db.queryForList(SUMMARY+ACTIVE+" AND s.id=? AND v.parser_version=? AND v.parse_status='SUCCESS' ORDER BY v.version_no DESC LIMIT 1",
                oid,sid,MarkdownKnowledge.VERSION);
            if (!ids.isEmpty()) previous=version(Long.toString(oid),Long.toString(sid),ids.getFirst().get("version_id").toString());
        }
        knowledge.enrich(text,parsed,previous);
    }

    @Transactional
    public long publish(long oid, long sid, long input, String text, ObjectNode parsed) {
        store.lock(oid);
        var source = checkBase(oid, sid, Long.toString(input));
        var document = new Document(text, hash(text.getBytes(UTF_8)), parsed, MarkdownKnowledge.VERSION);
        return id(append(oid, sid, source.at("/current/versionNo").asInt()+1, document)
            .at("/current/versionId").asText());
    }

    private ObjectNode append(long oid, long sid, int number, Document document) {
        var parsed = document.parsed();
        String status = parsed.get("fragments").isEmpty() ? "FAILED"
            : parsed.get("issues").isEmpty() ? "SUCCESS" : "PARTIAL";
        long vid = db.queryForObject("""
            INSERT INTO knowledge_source_version
                (source_id, version_no, raw_content, content_hash, parsed_content, parse_status, parser_version)
            VALUES (?, ?, ?, ?, ?::jsonb, ?, ?) RETURNING id
            """, Long.class, sid, number, document.text(), document.hash(), parsed.toString(), status,
            document.parser());
        db.update("UPDATE knowledge_source SET current_version_id=?, updated_at=clock_timestamp() WHERE id=?", vid, sid);
        touch(oid);
        return current(oid, sid, false);
    }

    private void touch(long oid) {
        db.update("UPDATE ontology SET updated_at=clock_timestamp() WHERE id=?", oid);
    }

    @DeleteMapping("/{sourceId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void archive(@PathVariable String ontologyId, @PathVariable String sourceId,
                        @RequestParam String baseVersionId) {
        long oid = id(ontologyId), sid = id(sourceId);
        if (!validVersion(baseVersionId))
            throw fail(400, "INVALID_SHAPE", "/baseVersionId", "版本标识不合法");
        var workspace = store.lock(oid);
        checkBase(oid, sid, baseVersionId);
        db.update("UPDATE knowledge_source SET deleted_at=clock_timestamp(), updated_at=clock_timestamp() WHERE id=?", sid);

        // The workspace can pin an older version of this source.
        var selected = (ArrayNode) workspace.get("sourceVersionIds");
        String pinned = db.query("""
            SELECT v.id::text FROM knowledge_source_version v
            WHERE v.source_id = ? AND jsonb_exists(?::jsonb, v.id::text)
            """, rs -> rs.next() ? rs.getString(1) : null, sid, selected.toString());
        if (pinned == null) {
            touch(oid);
            return;
        }
        for (int i = selected.size()-1; i >= 0; i--)
            if (selected.get(i).asText().equals(pinned)) selected.remove(i);
        workspace.remove("clarificationRunId");
        workspace.putArray("decisions");
        db.update("""
            UPDATE ontology SET workspace=?::jsonb, revision=revision+1, updated_at=clock_timestamp() WHERE id=?
            """, workspace.toString(), oid);
    }
}
