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
    static final String INSPECT="{\"checked\":{\"S1\":\"订单需审批\"},\"changes\":[]}";
    static final String FIX="""
        {"upsert":{"policies":[{"key":"Approve","scope":"Order","modality":"MUST","requirement":"审批",
          "when":[],"exceptions":[],"evidenceIds":["S1"]}]},"remove":[],
         "coverage":{"S1#0":{"status":"LINKED","targets":["K/Approve"]}}}
        """;
    final List<ObjectNode> trace=new ArrayList<>();
    final List<JsonNode> inputs=new ArrayList<>();
    final ObjectNode usage=JsonNodeFactory.instance.objectNode();

    Preview run(String... replies) {
        return runWithInput(input->{},replies);
    }

    Preview runWithInput(java.util.function.Consumer<ObjectNode> customize,String... replies) {
        var snapshot=(ObjectNode)parseJson("""
            {"namespace":"https://example.org/test#","refs":{"S1":{"kind":"FILE"}},
             "knowledge":{"S1#0":"订单需审批"},"knowledgeAliases":{},"budget":{"contextLimit":131072},
             "rulePrompt":"RULES","harnessPrompts":{"CORE_FIX":"CORE_FIX","INSPECT":"INSPECT","AUDIT":"AUDIT","REPAIR":"REPAIR"}}
            """);
        snapshot.set("payload",InputsPrompt.chat("test","CORE",4096,(ObjectNode)parseJson("""
            {"fragments":[{"id":"S1","text":"订单需审批，超过千元需复审。",
            "knowledgeHints":[{"hintId":"S1#0","statement":"订单需审批"}]}]}
            """)));
        var message=(ObjectNode)snapshot.at("/payload/messages/1");
        var input=(ObjectNode)parseJson(message.get("content").asText());
        customize.accept(input);
        message.put("content",input.toString());
        var fixture=new ArrayDeque<>(List.of(replies));
        var result=new Harness(42L,snapshot,usage,request->{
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
        assertEquals(parseJson("[\"S1#0\"]"),inputs.get(4).path("allowedCoverageIds"));
        assertEquals(parseJson("[]"),inputs.get(4).path("removableAddresses"));
        assertEquals(parseJson("[]"),inputs.get(4).path("editableAddresses"));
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
            {"checked":{"S1":"订单需审批"},"changes":[{"section":"S1","quote":"超过千元需复审","statement":"超过千元需复审","category":"RULE"},
            {"section":"S1","quote":"虚构","statement":"免审","category":"EXCEPTION"}]}
            """;
        var rules="""
            {"constraints":[],"policies":[{"key":"Review","scope":"Order","conditionText":"超过千元",
              "modality":"MUST","requirement":"复审","exceptions":[],"evidenceIds":["S1"]}],
              "coverage":{"S1#0":"K/Order","S1#R1_0":"K/Review"}}
            """;
        var audit="""
            {"issues":[{"source":"S1","target":"S1#0","problem":"复审人是谁？","human":true}]}
            """;
        var result=run(inspect,INSPECT,CORE,rules,audit);
        assertEquals(2,inputs.get(2).at("/fragments/0/knowledgeHints").size());
        assertTrue(result.findings().stream().anyMatch(f->f.code().equals("NEEDS_CLARIFICATION")));
        assertTrue(result.findings().stream().anyMatch(f->f.code().equals("HINT_REJECTED")));
    }

    @Test void malformedAuditRetriesAtomicallyThenRepairsRejectedPolicy() {
        var rules="""
            {"constraints":[],"policies":[{"key":"Approve","scope":"Order","modality":"MUST",
            "requirement":"审批","exceptions":[],"evidenceIds":["S1"]}],"coverage":{"S1#0":"?遗漏审批"}}
            """;
        var malformed="""
            {"issues":[{"source":"S1","target":"K/Order","problem":"未确认","human":true},
                       {"source":"S1#0","target":"K/Order","problem":"审批","human":false}]}
            """;
        var result=run(INSPECT,CORE,rules,RULES,malformed,CLEAN,FIX,CLEAN);
        assertEquals("S1",inputs.get(4).at("/sourceIds/0").asText());
        assertTrue(inputs.get(5).path("correction").asText().contains("/issues/1/source"));
        assertTrue(inputs.get(6).path("problems").toString().contains("rejectedRule"));
        assertTrue(result.model().at("/policies/0/when").isArray());
        assertFalse(result.findings().stream().anyMatch(f->f.code().equals("NEEDS_CLARIFICATION")));
    }

    @Test void correctsMalformedKeysBeforeAuditAndAcceptsExactBareTarget() {
        var rules="""
            {"constraints":[],"policies":[{"key":"Approve","scope":"Order","modality":"MUST",
            "requirement":"审批","when":[],"exceptions":[],"evidenceIds":["S1"]}],"coverage":{"S1#0":"K/Approve"}}
            """;
        var audit="""
            {"issues":[{"source":"S1","target":"Approve","problem":"审批人是谁？","human":true}]}
            """;
        var result=run(INSPECT,CORE,rules.replace("Approve","P/Approve"),rules,audit);
        assertEquals("/policies/0/key",inputs.get(3).at("/errors/0/path").asText());
        assertEquals("Approve",result.model().at("/policies/0/key").asText());
        assertTrue(result.findings().stream().anyMatch(f->f.path().equals("/audit/K/Approve")));
    }

    @Test void correctsDynamicConditionWithoutRewritingOtherPolicies() {
        var rules="""
            {"constraints":[],"coverage":{"S1#0":"K/Approve"},"policies":[
             {"key":"Approve","scope":"Order","modality":"MUST","requirement":"审批",
              "when":[],"exceptions":[],"evidenceIds":["S1"]},
             {"key":"Repeat","scope":"Order","modality":"MUST","requirement":"保留记录",
              "when":[{"property":"unknown","op":"EQ","value":"上一次记录"}],"exceptions":[],"evidenceIds":["S1"]}]}
            """;
        var retry=(ObjectNode)parseJson(rules);
        ((ObjectNode)retry.at("/policies/0")).put("requirement","意外修改");
        var policy=(ObjectNode)retry.at("/policies/1");
        policy.remove("when");
        policy.put("conditionText","再次提交时");
        var result=run(INSPECT,CORE,rules,retry.toString(),CLEAN);
        assertEquals("审批",result.model().at("/policies/0/requirement").asText());
        assertEquals("再次提交时",result.model().at("/policies/1/conditionText").asText());
    }

    @Test void exposesOnlyOutgoingDirectionForCounting() {
        var core=(ObjectNode)parseJson(CORE);
        core.withArray("concepts").add(parseJson("""
            {"key":"Line","label":"明细","evidenceIds":["S1"]}
            """));
        core.withArray("relations").add(parseJson("""
            {"key":"belongs","source":"Line","target":"Order","label":"属于","evidenceIds":["S1"]}
            """));
        run(INSPECT,core.toString(),RULES,CLEAN,FIX,CLEAN);
        assertEquals(1,inputs.get(2).path("outgoingCounts").size());
        assertEquals("Line",inputs.get(2).at("/outgoingCounts/0/scope").asText());
        assertEquals("belongs",inputs.get(2).at("/outgoingCounts/0/property").asText());
        assertEquals("S1#0",inputs.get(2).at("/allowedCoverageIds/0").asText());
    }

    @Test void keepsUnrelatedRowAndRechecksTheAllowedPartOfMixedRepair() {
        var mixed=(ObjectNode)parseJson(FIX);
        ((ObjectNode)mixed.get("upsert")).putArray("concepts").add(parseJson("""
            {"key":"Order","label":"越界修改","evidenceIds":["S1"]}
            """));
        var result=run(INSPECT,CORE,RULES,CLEAN,mixed.toString(),CLEAN);
        assertEquals("订单",inputs.get(5).at("/candidate/concepts/0/label").asText());
        assertEquals("订单",result.model().at("/concepts/0/label").asText());
        assertEquals("Approve",result.model().at("/policies/0/key").asText());
        assertTrue(trace.stream().anyMatch(e->e.path("message").asText().contains("范围外")));
    }

    @Test void repairsReversedCountWithoutAcceptingUnrelatedChanges() {
        var core=(ObjectNode)parseJson(CORE);
        core.withArray("concepts").add(parseJson("""
            {"key":"Line","label":"明细","evidenceIds":["S1"]}
            """));
        core.withArray("relations").add(parseJson("""
            {"key":"belongs","source":"Line","target":"Order","label":"属于","evidenceIds":["S1"]}
            """)).add(parseJson("""
            {"key":"contains","source":"Order","target":"Line","label":"包含","evidenceIds":["S1"]}
            """));
        var rules="""
            {"constraints":[{"key":"OneOrder","kind":"COUNT","scope":"Line","property":"contains",
              "min":1,"max":1,"when":[],"evidenceIds":["S1"]}],"coverage":{"S1#0":"K/Approve"},
             "policies":[{"key":"Approve","scope":"Order","modality":"MUST","requirement":"审批",
              "when":[],"exceptions":[],"evidenceIds":["S1"]}]}
            """;
        var result=run(INSPECT,core.toString(),rules,rules.replace("contains","belongs").replace("审批","修改"),CLEAN);
        assertEquals("belongs",result.model().at("/constraints/0/property").asText());
        assertEquals("审批",result.model().at("/policies/0/requirement").asText());
    }

    @Test void rejectsUnreviewedTrialAndRetainsValidCandidate() {
        var result=run(INSPECT,CORE,RULES,CLEAN,FIX,"{}","{}");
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
        assertEquals(parseJson("[\"K/Order\"]"),inputs.get(4).path("editableAddresses"));
        assertEquals(parseJson("[\"K/Order\"]"),inputs.get(4).path("removableAddresses"));
        assertFalse(inputs.get(3).has("previousIssues"));
        assertEquals(6,inputs.get(5).path("previousIssues").size());
        assertEquals(5,inputs.get(7).path("previousIssues").size());
        assertEquals("补充 4",result.model().at("/concepts/0/description").asText());
        assertEquals(1,result.findings().stream().filter(f->f.code().equals("SEMANTIC_GAP")).count());
    }

    @Test void convertsUnicodeIdsTogetherWithoutChangingLabelsOrCapturingUnknownReferences() {
        var core=(ObjectNode)parseJson("""
            {"concepts":[{"key":"单","label":"单"},{"key":"客户"},{"key":"U_5ba2_6237"}],
             "relations":[{"key":"属于","source":"单","target":"客户"}],
             "dataProperties":[{"owner":"单","key":"编号"}],
             "inheritances":[{"child":"单","parent":"客户"}]}
            """);
        assertEquals(3,CoreRepair.encodeUnicodeKeys(core));
        assertEquals("单",core.at("/concepts/0/label").asText());
        assertEquals("客户",core.at("/concepts/1/key").asText());
        for (var path:List.of("/concepts/0/key","/relations/0/source","/dataProperties/0/owner","/inheritances/0/child"))
            assertEquals("U_5355",core.at(path).asText());
        assertEquals(0,CoreRepair.encodeUnicodeKeys(core));
    }

    @Test void repairsInvalidSkeletonBeforeSendingItToRuleStage() {
        var result=run(INSPECT,CORE.replace("S1","Unknown"),"""
            {"fixes":[{"path":"/concepts/0/evidenceIds/0","value":"S1"}]}
            """,RULES,CLEAN,FIX,CLEAN);
        assertEquals("Unknown",inputs.get(2).at("/errors/0/value").asText());
        assertFalse(inputs.get(2).has("previous"));
        assertEquals("S1",inputs.get(3).at("/skeleton/concepts/0/evidenceIds/0").asText());
        assertEquals(1,result.model().path("policies").size());
    }
    @Test void normalizesOnlyKnownHintsIncludingRuleEvidenceWithoutExtraCalls() {
        var result=run(INSPECT,CORE.replace("[\"S1\"]","[\"S1#0\",\"S1\"]"),RULES,CLEAN,
            FIX.replace("[\"S1\"]","[\"S1#0\"]"),CLEAN);
        assertEquals(6,inputs.size());
        assertEquals(parseJson("[\"S1\"]"),result.model().at("/policies/0/evidenceIds"));
        assertEquals(parseJson("[\"S1\"]"),result.model().at("/concepts/0/evidenceIds"));
        assertTrue(trace.stream().anyMatch(f->f.path("message").asText().startsWith("自动校正")));
    }

    @Test void reportsEveryFailureAndRejectsAnEditToAValidField() {
        var core=(ObjectNode)parseJson("""
            {"concepts":[{"key":"Order","label":"订单","evidenceIds":["S1#99","Missing"]}],
            "relations":[{"key":"r","label":"关系","source":"X","target":"Y","evidenceIds":["S1"]}],
            "dataProperties":[{"key":"Order","label":"重复","owner":"Order","dataType":"abc","evidenceIds":[]}],
            "inheritances":[]}
            """);
        var refs=parseJson("{\"S1\":{}}");
        EvidenceIds.normalize(core,parseJson("{\"S1#0\":\"订单\"}"),refs);
        var errors=Validation.coreErrors(core,refs);
        assertEquals(6,errors.size());
        var issues=CoreRepair.describe(core,errors);
        assertEquals("S1#99",issues.at("/0/value").asText());
        assertThrows(Store.Problem.class,()->CoreRepair.apply(core,issues,parseJson("""
            {"fixes":[{"path":"/concepts/0/evidenceIds/0","value":"S1"},{"path":"/concepts/0/label","value":"篡改"}]}
            """)));
        assertEquals("S1#99",core.at("/concepts/0/evidenceIds/0").asText());
    }

    @Test void missingReceiptsAreRetriedAndFlagged() {
        String empty="{\"changes\":[]}";
        var result=run(empty,empty,CORE,RULES,CLEAN,FIX,CLEAN);
        assertTrue(result.findings().stream().anyMatch(f->f.code().equals("INSPECTION_INCOMPLETE")));
    }

    @Test void largeInputsSplitAndOnlyMissingSectionsAreRepeated() {
        runWithInput(input->{
            ((ObjectNode)input.at("/fragments/0")).put("text","订单需审批"+"字".repeat(8500));
            input.withArray("fragments").addObject().put("id","S2").put("text","第二章");
        },INSPECT,"{\"changes\":[]}","{\"checked\":{\"S2\":\"第二章\"},\"changes\":[]}",CORE,RULES,CLEAN,FIX,CLEAN);
        assertEquals(1,inputs.get(0).get("fragments").size());
        assertEquals("S2",inputs.get(2).at("/fragments/0/id").asText());
        assertEquals(2,inputs.get(3).get("fragments").size());
    }
}
