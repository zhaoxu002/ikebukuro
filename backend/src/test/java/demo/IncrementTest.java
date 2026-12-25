package demo;

import static demo.Store.parseJson;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IncrementTest {
    private final JsonNode refs=parseJson("""
        {"S1.M1":{"kind":"FILE"},"A1":{"kind":"ANSWER"},"B1":{"kind":"FILE"},"G1":{"kind":"GOAL"}}
        """);
    private final ObjectNode base=(ObjectNode)parseJson("""
        {"concepts":[{"key":"Order","label":"订单","evidenceIds":["B1"]}],
        "dataProperties":[],"relations":[],"inheritances":[]}
        """);
    private final ObjectNode delta=(ObjectNode)parseJson("""
        {"questions":[],"notices":[],"coverage":{},
        "add":{"concepts":[{"key":"Refund","label":"退款申请","evidenceIds":["S1.M1"]}]},
        "update":[{"target":"K/Order","description":"客户订单","evidenceIds":["S1.M1"]}],
        "evidence":[{"target":"K/Order","evidenceIds":["A1"]}]}
        """);

    @Test void omittedExceptionsMatchEmptyListBeforeDeltaComparison() {
        var policy=(ObjectNode)parseJson("""
            {"key":"Pay","scope":"Order","when":[],"modality":"MUST","requirement":"审批","evidenceIds":["A1"]}
            """);
        ((ObjectNode)delta.get("add")).putArray("policies").add(policy);
        var prior=policy.deepCopy();
        prior.putArray("exceptions");
        prior.putArray("evidenceIds").add("B1");
        base.putArray("policies").add(prior);
        var notes=new ArrayList<Finding>();
        var merged=ModelDelta.apply(base,delta,refs,notes);
        assertEquals(1,merged.path("policies").size());
        assertEquals(2,merged.at("/policies/0/evidenceIds").size());
        assertTrue(delta.at("/add/policies/0/exceptions").isArray());
        assertEquals("/add/policies/0/exceptions",notes.getFirst().path());
    }

    @Test void filterOnlyInvalidDeltaRulesBeforeMerging() {
        ((ObjectNode)delta.get("add")).set("policies",parseJson("""
            [{"key":"Bad","scope":"Order","when":[],"modality":"MUST","requirement":"审批","evidenceIds":["A1"],
              "exceptions":[{"effect":"免审","evidenceIds":["S1.M1","B1"]}]},
             {"key":"Good","scope":"Refund","when":[],"modality":"MAY","requirement":"申请","evidenceIds":["A1"]}]
            """));
        var notes=new ArrayList<Finding>();
        var result=ModelDelta.apply(base,delta,refs,notes);
        assertEquals("Good",result.at("/policies/0/key").asText());
        assertEquals(1,delta.at("/add/policies").size());
        assertEquals("/add/policies/0/exceptions/0/when",notes.getFirst().path());
        assertEquals(List.of("A1","S1.M1"),notes.getFirst().review().evidenceIds());
        assertEquals(1,base.path("concepts").size());
    }

    @Test void clarificationHasNoQuotaAndValidatesBeforeDeduplication() {
        var root=(ObjectNode)parseJson("{\"questions\":[]}");
        RunWorker.checkQuestions(root,refs);
        var list=root.withArray("questions");
        for (int i=1;i<=6;i++) {
            var q=list.addObject().put("questionId","Q"+i).put("question","规则"+i+"适用于哪类订单？")
                .put("reason","影响适用范围");
            q.putArray("options");
            q.putArray("evidenceIds").add("S1.M1");
        }
        list.add(((ObjectNode)list.get(0)).deepCopy().put("questionId","Q7").put("question","规则1适用于哪类订单?"));
        RunWorker.checkQuestions(root,refs);
        assertEquals(6,list.size());
        list.add(list.get(0).deepCopy());
        assertThrows(Store.Problem.class,()->RunWorker.checkQuestions(root,refs));
    }

    @Test void mergeIsIdempotentAndDoesNotMutateTheBase() {
        var model=ModelDelta.apply(base,delta,refs,new ArrayList<>());
        assertEquals(model,ModelDelta.apply(model,delta,refs,new ArrayList<>()));
        assertEquals(1,base.get("concepts").size());
        assertFalse(base.at("/concepts/0").has("description"));
        assertEquals(parseJson("[\"B1\",\"S1.M1\",\"A1\"]"),model.at("/concepts/0/evidenceIds"));
        assertEquals("客户订单",model.at("/concepts/0/description").asText());
        assertEquals(2,model.get("schemaVersion").intValue());
    }

    @Test void rejectsDeletionRenamingAmbiguousDuplicatesAndHistoricalEvidence() {
        for (String id:new String[]{"B1","G1","S3.M9"}) {
            var bad=delta.deepCopy();
            ((ObjectNode)bad.at("/add/concepts/0")).putArray("evidenceIds").add(id);
            assertThrows(Store.Problem.class,()->ModelDelta.apply(base,bad,refs,new ArrayList<>()));
        }
        var duplicate=delta.deepCopy();
        ((ObjectNode)duplicate.at("/add/concepts/0")).put("label","订单");
        assertThrows(Store.Problem.class,()->ModelDelta.apply(base,duplicate,refs,new ArrayList<>()));
        var renamed=delta.deepCopy();
        ((ObjectNode)renamed.at("/update/0")).put("label","新订单");
        assertThrows(Store.Problem.class,()->ModelDelta.apply(base,renamed,refs,new ArrayList<>()));
        delta.putArray("delete").add("K/Order");
        assertThrows(Store.Problem.class,()->ModelDelta.apply(base,delta,refs,new ArrayList<>()));
    }

    @Test void inheritedGoalAndAnswersSurviveMultipleVersions() {
        var snapshot=(ObjectNode)parseJson("""
            {"goal":"首次目标","refs":{"G1":{"kind":"GOAL"},"A1":{"kind":"ANSWER","answerIndex":0}},
             "answers":[{"question":"范围","answer":"线上"}]}
            """);
        ((ObjectNode)base.at("/concepts/0")).putArray("evidenceIds").add("G1").add("A1");
        var model=base;
        for (int i=0;i<2;i++) {
            var next=(ObjectNode)parseJson("""
                {"goal":"新目标","refs":{},"answers":[{"question":"时间","answer":"当天"}]}
                """);
            model=Inputs.inherit(new Diffs.Version(model,snapshot,null),next);
            assertEquals("首次目标",next.at("/refs/B1/goal").asText());
            assertEquals(1,next.at("/refs/B2/answerIndex").asInt());
            assertEquals("线上",next.at("/answers/1/answer").asText());
            snapshot=next;
        }
    }
}
