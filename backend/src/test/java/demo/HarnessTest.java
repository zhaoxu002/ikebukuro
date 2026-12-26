package demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static demo.Store.parseJson;

class HarnessTest {
    static final String CORE="""
        {"concepts":[{"key":"Order","label":"订单","evidenceIds":["S1"]}],
         "relations":[],"inheritances":[],"dataProperties":[]}
        """;
    static final String RULES="""
        {"policies":[],"constraints":[],"coverage":{"S1#0":"?遗漏审批"}}
        """;
    static final String CLEAN="{\"issues\":[]}";
    static final String INSPECT="{\"changes\":[]}";
    static final String FIX="""
        {"upsert":{"policies":[{"key":"Approve","scope":"Order","modality":"MUST","requirement":"审批",
          "when":[],"exceptions":[],"evidenceIds":["S1"]}]},"remove":[],
         "coverage":{"S1#0":{"status":"LINKED","targets":["K/Approve"]}}}
        """;
    final List<ObjectNode> trace=new ArrayList<>();
    final List<JsonNode> inputs=new ArrayList<>();
    final ObjectNode usage=JsonNodeFactory.instance.objectNode();

    Preview run(String... replies) {
        var snapshot=(ObjectNode)parseJson("""
            {"namespace":"https://example.org/test#","refs":{"S1":{"kind":"FILE"}},
             "knowledge":{"S1#0":"订单需审批"},"knowledgeAliases":{},"budget":{"contextLimit":131072},
             "rulePrompt":"RULES","harnessPrompts":{"INSPECT":"INSPECT","AUDIT":"AUDIT","REPAIR":"REPAIR"}}
            """);
        snapshot.set("payload",InputsPrompt.chat("test","CORE",4096,(ObjectNode)parseJson("""
            {"fragments":[{"id":"S1","text":"订单需审批，超过千元需复审。",
            "knowledgeHints":[{"hintId":"S1#0","statement":"订单需审批"}]}]}
            """)));
        var fixture=new ArrayDeque<>(List.of(replies));
        var result=new Harness(snapshot,usage,request->{
            inputs.add(parseJson(request.at("/payload/messages/1/content").asText()));
            var response=JsonNodeFactory.instance.objectNode();
            response.putObject("usage").put("total_tokens",12);
            response.putArray("choices").addObject().put("finish_reason","stop").putObject("message").put("content",fixture.remove());
            return response;
        },trace::add).generate();
        assertTrue(fixture.isEmpty());
        return result;
    }

    @Test void acceptsOnlyVerifiedImprovements() {
        var result=run(INSPECT,CORE,RULES,CLEAN,FIX,CLEAN);
        assertEquals("Approve",result.model().at("/policies/0/key").asText());
        assertEquals(72,usage.path("total_tokens").asInt());
        assertEquals("S1#0",inputs.get(4).at("/problems/0/target").asText());
        assertTrue(trace.getLast().path("message").asText().contains("校验通过"));
    }

    @Test void cannotHideGapOrChangeUnrelatedConcept() {
        var rejected="""
            {"upsert":{},"remove":[],"coverage":{"S1#0":{"status":"OUT_OF_SCOPE","reason":"跳过","targets":[]}}}
            """;
        var unrelated="""
            {"upsert":{"concepts":[{"key":"Order","label":"错误","evidenceIds":["S1"]}]},"remove":[],"coverage":{}}
            """;
        var result=run(INSPECT,CORE,RULES,CLEAN,rejected,CLEAN,unrelated);
        assertTrue(result.findings().stream().anyMatch(f->f.code().equals("KNOWLEDGE_GAP")));
        assertEquals("订单",result.model().at("/concepts/0/label").asText());
        assertTrue(trace.getLast().path("message").asText().contains("连续两轮"));
    }

    @Test void validatesQuotesThenStopsForHuman() {
        var inspect="""
            {"changes":[{"section":"S1","quote":"超过千元需复审","statement":"超过千元需复审","category":"RULE"},
            {"section":"S1","quote":"虚构","statement":"免审","category":"EXCEPTION"}]}
            """;
        var rules="""
            {"constraints":[],"policies":[],"coverage":{"S1#0":"K/Order","S1#R1_0":"K/Order"}}
            """;
        var audit="""
            {"issues":[{"source":"S1","target":"S1#0","problem":"复审人是谁？","human":true}]}
            """;
        var result=run(inspect,INSPECT,CORE,rules,audit);
        assertEquals(2,inputs.get(2).at("/fragments/0/knowledgeHints").size());
        assertTrue(result.findings().stream().anyMatch(f->f.code().equals("NEEDS_CLARIFICATION")));
        assertTrue(result.findings().stream().anyMatch(f->f.code().equals("HINT_REJECTED")));
    }

    @Test void rejectsUnreviewedTrialAndRetainsValidCandidate() {
        var result=run(INSPECT,CORE,RULES,CLEAN,FIX,"{}");
        assertTrue(result.model().get("policies").isEmpty());
        assertTrue(result.findings().stream().anyMatch(f->f.code().equals("REVIEW_INCOMPLETE")));
    }

    @Test void stopsAfterFiveSuccessfulRepairsEvenWithMoreWork() {
        var replies=new ArrayList<>(List.of(INSPECT,CORE,RULES.replace("?遗漏审批","K/Order")));
        for (int i=0;i<=5;i++) {
            var issues=JsonNodeFactory.instance.objectNode();
            var list=issues.putArray("issues");
            for (int n=i;n<6;n++) list.addObject().put("source","S1").put("target","K/Order")
                .put("problem","缺少限定 "+n).put("human",false);
            replies.add(issues.toString());
            if (i<5) replies.add("""
                {"upsert":{"concepts":[{"key":"Order","label":"订单","description":"补充 %d","evidenceIds":["S1"]}]},
                 "coverage":{},"remove":[]}
                """.formatted(i));
        }
        var result=run(replies.toArray(String[]::new));
        assertTrue(trace.getLast().path("message").asText().contains("五轮"));
        assertEquals("补充 4",result.model().at("/concepts/0/description").asText());
        assertEquals(1,result.findings().stream().filter(f->f.code().equals("SEMANTIC_GAP")).count());
    }

    @Test void repairsInvalidSkeletonBeforeSendingItToRuleStage() {
        var result=run(INSPECT,CORE.replace("S1","Unknown"),CORE,RULES,CLEAN,FIX,CLEAN);
        assertTrue(inputs.get(2).path("correction").asText().contains("evidenceIds"));
        assertEquals("S1",inputs.get(3).at("/skeleton/concepts/0/evidenceIds/0").asText());
        assertEquals(1,result.model().path("policies").size());
    }
}
