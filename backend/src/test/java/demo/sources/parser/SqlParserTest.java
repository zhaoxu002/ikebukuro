package demo.sources.parser;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import java.util.HashSet;
import static org.junit.jupiter.api.Assertions.*;

class SqlParserTest {
    @Test void sourceTables() throws Exception {
        var ddl=java.nio.file.Files.readString(java.nio.file.Path.of("../database/Ontology-Sources.sql"));
        for (String name:java.util.List.of("knowledge_source","knowledge_source_version")) {
            int begin=ddl.indexOf("CREATE TABLE "+name+" (");
            var result=SqlParser.parse(ddl.substring(begin,ddl.indexOf(";",begin)+1));
            assertTrue(result.get("issues").isEmpty(),name);
        }
    }
    @Test void emptyCallsOnlyInDefault() {
        var parsed=SqlParser.parse("CREATE TABLE events (created_at timestamptz DEFAULT now() NOT NULL);");
        assertTrue(parsed.get("issues").isEmpty());
        assertEquals("false",parsed.at("/fragments/1/nullable").asText());
        for (String invalid:java.util.List.of("DEFAULT ()","CHECK ()")) {
            assertTrue(SqlParser.parse("CREATE TABLE t (id int "+invalid+");").get("fragments").isEmpty());
        }
    }

    private String quote(String sql, JsonNode f) {
        return sql.substring(f.at("/span/start").asInt(),f.at("/span/end").asInt());
    }

    @Test void originalCoordinates() {
        String sql="-- 📦\r\nCREATE TABLE orders (\r\n  id bigint, amount numeric(12, 2) NOT NULL\r\n);";
        var result=SqlParser.parse(sql);
        assertTrue(result.get("issues").isEmpty());
        var f=result.get("fragments");
        assertEquals(3,f.size());
        assertEquals("CREATE TABLE orders (\r\n  id bigint, amount numeric(12, 2) NOT NULL\r\n);",quote(sql,f.get(0)));
        assertEquals("id bigint",quote(sql,f.get(1)));
        assertEquals("C1",f.at("/1/localId").asText());
        assertEquals(3,f.at("/1/span/startLine").asInt());
        assertEquals(4,f.at("/0/span/endLine").asInt());
        assertFalse(f.get(1).has("nullable"));
        assertEquals("numeric(12, 2)",f.at("/2/sqlType").asText());
        assertEquals("false",f.at("/2/nullable").asText());
    }

    @Test void compositeKeysCommentsAndData() {
        String sql="""
            CREATE TABLE Sales."Lines" (a int,b int,PRIMARY KEY(a,b),
                CONSTRAINT link FOREIGN KEY (b,a) REFERENCES ref(id,tenant) ON DELETE CASCADE);
            COMMENT ON COLUMN Sales."Lines".a IS '采购;单''据';
            INSERT INTO Sales."Lines" VALUES (1,2);
            ALTER TABLE Sales."Lines" ADD CONSTRAINT amount CHECK ((a+b) > 0);
            """;
        var result=SqlParser.parse(sql);
        assertEquals(1,result.get("issues").size());
        var f=result.get("fragments");
        assertEquals(7,f.size());
        assertEquals("sales.\"Lines\"",f.at("/0/table").asText());
        assertEquals("PK",f.at("/3/constraintType").asText());
        assertEquals("FK",f.at("/4/constraintType").asText());
        assertEquals("[\"b\",\"a\"]",f.at("/4/columns").toString());
        assertEquals("[\"id\",\"tenant\"]",f.at("/4/refColumns").toString());
        assertEquals("RAW_DDL",f.at("/5/kind").asText());
        assertTrue(quote(sql,f.get(5)).endsWith("'采购;单''据';"));
        assertEquals("(a+b) > 0",f.at("/6/expression").asText());
        var ids=new HashSet<String>();
        for (var row:f) {
            assertTrue(ids.add(row.get("localId").asText()));
            assertFalse(quote(sql,row).contains("INSERT"));
        }
    }

    @Test void rejectUnsafeAndMalformedStatementsWithoutPartialParents() {
        for (String sql:new String[]{
            "CREATE TABLE a(id int, /* password: text */ b text);",
            "COMMENT ON TABLE t IS 'API_KEY=123';",
            "CREATE TABLE a(id int, FOREIGN KEY(id) REFERENCES b(x,y));",
            "CREATE TABLE broken(id text,",
            "DO $body$ BEGIN; CREATE TABLE bad(id int); END; $body$;",
            "CREATE TABLE t AS SELECT * FROM other;",
            "INSERT INTO x VALUES ('a; CREATE TABLE bad(id int);');",
            "/* nested /* ; */ CREATE TABLE bad(id int); */"}) {
            var result=SqlParser.parse(sql);
            assertTrue(result.get("fragments").isEmpty(),sql);
            assertFalse(result.get("issues").isEmpty(),sql);
        }
    }

    @Test void inlineConstraints() {
        var f=SqlParser.parse("CREATE TABLE t(id bigint PRIMARY KEY,k int UNIQUE REFERENCES r(id),n int CHECK(n>0));").get("fragments");
        assertEquals("PK",f.at("/2/constraintType").asText());
        assertEquals("UNIQUE",f.at("/4/constraintType").asText());
        assertEquals("FK",f.at("/5/constraintType").asText());
        assertEquals("CHECK",f.at("/7/constraintType").asText());
    }
}
