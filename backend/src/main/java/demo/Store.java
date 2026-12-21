package demo;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.*;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;

@Component
@Profile("p1")
class Store {
    private final JdbcTemplate db;
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    Store(JdbcTemplate db) { this.db = db; }

    void visible(long oid) {
        if (!db.queryForObject("select exists(select from ontology where id=? and deleted_at is null)",Boolean.class,oid))
            throw missing();
    }

    // Serialize mutations per ontology before reading any dependent rows.
    ObjectNode lock(long oid) {
        var workspaces = db.queryForList(
            "select workspace::text from ontology where id=? and deleted_at is null for update",String.class,oid);
        if (workspaces.isEmpty()) throw missing();
        if (db.queryForObject("select exists(select from generation_run where ontology_id=? and status in ('QUEUED','RUNNING'))",Boolean.class,oid))
            throw fail(409,"RUN_ACTIVE","","任务运行期间不能修改本体或资料");
        return (ObjectNode)parseJson(workspaces.getFirst());
    }

    static JsonNode parseJson(String s) {
        try { return JSON.readTree(s); }
        catch (Exception e) { throw new IllegalStateException("Invalid stored JSON"); }
    }

    static ObjectNode body(byte[] bytes,String... allowed) {
        JsonNode n;
        try {
            var text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            n = JSON.readTree(text);
            if (n.isMissingNode()) throw new IllegalArgumentException();
        } catch (Exception e) {
            throw fail(400,"INVALID_SHAPE","","请提交单个 UTF-8 JSON 对象，字段名不能重复");
        }
        fields(n,"",allowed);
        return (ObjectNode)n;
    }

    static void fields(JsonNode n,String path,String... allowed) {
        if (!n.isObject()) throw invalid(path);
        Set<String> names = Set.of(allowed);
        n.fields().forEachRemaining(entry -> {
            if (!names.contains(entry.getKey()) || entry.getValue().isNull())
                throw invalid(path+"/"+entry.getKey().replace("~","~0").replace("/","~1"));
        });
    }

    static String required(JsonNode node,String field,int maxCodePoints) {
        var value = node.path(field);
        if (!value.isTextual()) throw invalid("/"+field);
        String s = value.textValue();
        if (s.isBlank() || s.indexOf(0)>=0 || !StandardCharsets.UTF_8.newEncoder().canEncode(s)
            || maxCodePoints>0 && s.codePointCount(0,s.length())>maxCodePoints)
            throw invalid("/"+field);
        return s;
    }

    static long id(String s) {
        if (s==null || !s.matches("[1-9][0-9]{0,18}")) throw fail(400,"INVALID_SHAPE","","资源标识无效");
        try { return Long.parseLong(s); }
        catch (NumberFormatException e) { throw fail(400,"INVALID_SHAPE","","资源标识无效"); }
    }

    static Problem invalid(String path) { return fail(422,"INVALID_SHAPE",path,"请检查字段、类型或取值"); }
    static Problem missing() { return fail(404,"NOT_FOUND","","资源不存在或已归档"); }
    static Problem fail(int status,String code,String path,String message) {
        return new Problem(status,new Finding("ERROR",code,path,message));
    }
    static class Problem extends RuntimeException {
        final int status;
        final Finding finding;
        Problem(int status,Finding finding) {
            super(finding.message());
            this.status=status;
            this.finding=finding;
        }
    }
}

@RestControllerAdvice
@Profile("p1")
class Errors {
    @ExceptionHandler(Store.Problem.class)
    ResponseEntity<?> problem(Store.Problem e) {
        return ResponseEntity.status(e.status).body(Map.of("findings",List.of(e.finding)));
    }
    @ExceptionHandler(org.springframework.web.bind.ServletRequestBindingException.class)
    ResponseEntity<?> badRequest() { return problem(Store.fail(400,"INVALID_SHAPE","","请求参数缺失或无效")); }

    @ExceptionHandler(Exception.class)
    ResponseEntity<?> internal(Exception e) {
        if (e instanceof org.springframework.web.ErrorResponse error)
            return problem(Store.fail(error.getStatusCode().value(),"REQUEST_ERROR","","请求无法处理"));
        return problem(Store.fail(500,"INTERNAL_ERROR","","服务暂时不可用，请稍后重试"));
    }
}
