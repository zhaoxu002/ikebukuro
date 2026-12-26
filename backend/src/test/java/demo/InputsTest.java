package demo;

import demo.sources.parser.MarkdownParser;
import demo.sources.parser.SqlParser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import static demo.Store.parseJson;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class InputsTest {
    private static final String WS="""
        {"sourceVersionIds":["492","821"],"allowPartial":true,"clarificationRunId":"35","decisions":[
            {"questionId":"Q1","state":"UNSURE"},{"questionId":"Q2","state":"ANSWERED","text":"需要"}
        ]}
        """;

    private static final class Database extends JdbcTemplate {
        private final String sqlText="CREATE TABLE orders (id int PRIMARY KEY); INSERT INTO orders VALUES (123456);";
        private final String md="# 订单📎\r\n紧急采购\r\n# 私密\r\npassword: private-value";
        @Override public List<Map<String,Object>> queryForList(String sql,Object... args) {
            if (sql.contains("FROM ontology"))
                return List.of(Map.of("goal","建立采购本体","namespace","https://private.example/secret#",
                    "revision",2,"workspace",WS));
            if (sql.contains("FROM generation_run"))
                return List.of(Map.of("goal","建立采购本体","workspace",WS,"questions","""
                    {"questions":[{"questionId":"Q1","question":"省略的问题"},{"questionId":"Q2","question":"是否需要订单？"}]}
                    """));
            boolean ddl=args[1].equals(492L);
            var parsed=ddl?SqlParser.parse(sqlText):MarkdownParser.parse(md);
            if (!ddl) {
                var points=((ObjectNode)parsed.at("/fragments/0")).putArray("knowledge");
                points.addObject().put("statement","订单").put("quote","订单");
                points.addObject().put("type","ENTITY").put("subject","紧急采购")
                    .put("statement","紧急采购是采购活动").put("quote","紧急采购");
                points.addObject().put("origin","TABLE").put("statement","表格补录").put("quote","采购");
            }
            return List.of(Map.of("source_id",ddl?73L:86L,"parse_status","PARTIAL",
                "raw_content",ddl?sqlText:md,
                "parsed_content",parsed));
        }
    }

    private ObjectNode snapshot(String task,int limit,int out) throws Exception {
        var req=(ObjectNode)parseJson("{\"task\":\""+task+"\",\"revision\":2}");
        return new Inputs(new Database(),null,null,"test",limit,out).snapshot(1,req,false);
    }

    private JsonNode user(ObjectNode snap) {
        return parseJson(snap.at("/payload/messages/1/content").asText());
    }

    @Test void ruleGuidanceAppliesToAllModelingTasks() throws Exception {
        var prompt=new InputsPrompt();
        for(String task:List.of("GENERATE","REVISE","INCREMENT","CLARIFY")) {
            String system=prompt.payload("test",task,100,(ObjectNode)parseJson("{}"))
                .at("/messages/0/content").asText();
            assertEquals(!task.equals("CLARIFY"),system.contains("禁止 conditionText"));
        }
    }

    @Test void sealedContextAndMatchingEstimate() throws Exception {
        var snap=snapshot("GENERATE",200000,30000);
        assertEquals("492",snap.at("/refs/S1.C1/versionId").asText());
        assertEquals("ANSWER",snap.at("/refs/A1/kind").asText());
        assertEquals(0,snap.at("/refs/A1/answerIndex").intValue());
        assertEquals("是否需要订单？",snap.at("/answers/0/question").asText());
        assertEquals("需要",user(snap).at("/answers/0/answer").asText());
        assertEquals("S1.C1",user(snap).at("/fragments/0/items/1/id").asText());
        assertEquals("订单📎",user(snap).at("/fragments/1/titlePath/0").asText());
        assertTrue(user(snap).at("/fragments/1/text").asText().contains("紧急采购"));
        for (String hidden:List.of("123456","INSERT","CREATE TABLE","省略的问题","private-value",
            "private.example","sourceVersionIds","localId","span","versionId","revision","clarificationRunId"))
            assertFalse(user(snap).toString().contains(hidden),hidden);
        assertEquals("disabled",snap.at("/payload/thinking/type").asText());
        assertEquals(131072,snap.at("/budget/contextLimit").intValue());
        assertEquals(24576,snap.at("/payload/max_tokens").intValue());
        assertEquals(1024+snap.get("payload").toString().getBytes(UTF_8).length,snap.at("/budget/inputTokens").intValue());
        assertTrue(snap.at("/budget/fits").asBoolean());
        String system=snap.at("/payload/messages/0/content").asText();
        assertTrue(system.contains("#/$defs/ModelDraft"));
        assertFalse(system.contains("#/components/"));
        assertFalse(system.contains("Questions"));
    }

    @Test void clarifyExcludesAnswersAndDoesNotTruncateOversizeRequests() throws Exception {
        var snap=snapshot("CLARIFY",200,100);
        assertFalse(snap.at("/budget/fits").asBoolean());
        assertEquals(100,snap.at("/budget/reservedOutput").intValue());
        assertEquals(100,snap.at("/payload/max_tokens").intValue());
        assertEquals("ESTIMATE_APPROXIMATE",snap.at("/budget/findings/0/code").asText());
        assertFalse(snap.get("refs").has("A1"));
        assertTrue(user(snap).get("answers").isEmpty());
        assertTrue(user(snap).at("/fragments/1/text").asText().contains("紧急采购"));
        assertTrue(snap.at("/payload/messages/0/content").asText().contains("#/$defs/Question"));
    }

    @Test void structuredHintsRetainCoverageIndicesAndReadableStatements() throws Exception {
        var snap=snapshot("GENERATE",131072,8192);
        var hints=user(snap).at("/fragments/1/knowledgeHints");
        assertEquals("订单",hints.at("/0/statement").asText());
        assertEquals("ENTITY",hints.at("/1/type").asText());
        assertEquals("TABLE",hints.at("/2/origin").asText());
        assertEquals("订单",snap.at("/knowledge/S2.M1#0").asText());
        assertEquals("紧急采购是采购活动",snap.at("/knowledge/S2.M1#1").asText());
        assertEquals("表格补录",snap.at("/knowledge/S2.M1#2").asText());
    }

    @Test void recursiveSchemaIsClosedAndMinimal() {
        var original=parseJson("""
            {"A":{"$ref":"#/components/schemas/B"},"B":{"items":{"$ref":"#/components/schemas/A"}},"Unused":{}}
            """);
        var out=InputsPrompt.schema(original,"A");
        assertEquals(2,out.get("$defs").size());
        assertEquals("#/$defs/A",out.at("/$defs/B/items/$ref").asText());
        assertEquals("#/components/schemas/B",original.at("/A/$ref").asText());
    }
}
