package demo;

import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static demo.Store.parseJson;
import static org.junit.jupiter.api.Assertions.*;

class KnowledgeIndexTest {
    private static ObjectNode obj(String s) { return (ObjectNode)parseJson(s); }
    private static final String RULE="""
        {"type":"RULE","subject":"采购单","action":"审批","actor":"经理","modality":"MUST",
         "effect":"必须审批","condition":"超过100元","threshold":{"property":"金额","op":"GT","value":"100","unit":"元"},
         "statement":"超过100元需审批"}
        """;

    @Test void sharedSubjectsAndFactsKeepDistinctIdsAndFlagConflicts() {
        var input=obj("""
            {"fragments":[{"id":"S1.M1","knowledgeHints":[{"type":"ENTITY","subject":"采购订单","aliases":["采购单"],"statement":"采购订单又称采购单"}]},
                          {"id":"S2.M1","knowledgeHints":[]},{"id":"S3.M1","knowledgeHints":[]}]}
            """);
        ((ArrayNode)input.at("/fragments/1/knowledgeHints")).add(obj(RULE));
        ((ArrayNode)input.at("/fragments/2/knowledgeHints")).add(obj(RULE).put("subject","采购订单"))
            .add(obj(RULE).put("modality","MUST_NOT")).add(obj(RULE.replace("100","200")));
        var snap=obj("{}");
        Knowledge.prepare(input.get("fragments"),snap);
        var index=KnowledgeIndex.build(input);
        assertEquals(5,snap.get("knowledge").size());
        assertEquals(2,input.at("/knowledgeReview/sharedFacts/0").size());
        assertEquals("采购订单",input.at("/knowledgeReview/entities/0/name").asText());
        assertTrue(index.conflict("S3.M1#1").contains("禁止"));
        assertTrue(index.conflict("S3.M1#2").contains("门槛"));
        assertNull(index.conflict("S1.M1#0"));
    }

    private static String review(ObjectNode hint,String target) {
        var input=obj("{\"fragments\":[{\"id\":\"S1\",\"knowledgeHints\":[]}]}");
        ((ArrayNode)input.at("/fragments/0/knowledgeHints")).add(hint);
        var snap=obj("{}");
        Knowledge.prepare(input.get("fragments"),snap);
        var model=obj("""
            {"concepts":[{"key":"Order","label":"采购单","evidenceIds":["S1"]},{"key":"Vendor","label":"供应商","evidenceIds":["S1"]}],
             "relations":[{"key":"Offers","source":"Vendor","target":"Order","evidenceIds":["S1"]}],
             "policies":[{"key":"Approval","scope":"Order","modality":"MUST","when":[{"op":"GT","value":100}],"evidenceIds":["S1"],
             "exceptions":[{"conditionText":"紧急","effect":"免审","evidenceIds":["S1"]}]}]}
            """);
        var notes=new ArrayList<Finding>();
        Coverage.review(snap.get("knowledge"),snap.get("knowledgeAliases"),obj("{}").put("S1#0",target),
            model,notes,KnowledgeIndex.build(input));
        return notes.getFirst().mapping().status();
    }

    @Test void typedCoverageChecksTargetDirectionThresholdAndException() {
        assertEquals("PARTIAL",review(obj(RULE),"Order"));
        assertEquals("LINKED",review(obj(RULE),"Approval"));
        assertEquals("PARTIAL",review(obj(RULE.replace("100","200")),"Approval"));
        assertEquals("PARTIAL",review(obj(RULE).put("modality","MUST_NOT"),"Approval"));
        var ex=obj(RULE).put("type","EXCEPTION").put("exception","紧急");
        ex.remove("threshold");
        assertEquals("LINKED",review(ex,"K/Approval/exceptions/0"));
        assertEquals("LINKED",review(ex,"Approval"));
        assertEquals("PARTIAL",review(ex,"Order"));
        var relation=obj("{\"type\":\"RELATION\",\"subject\":\"采购单\",\"object\":\"供应商\",\"statement\":\"采购单关联供应商\"}");
        assertEquals("PARTIAL",review(relation,"Offers"));
        assertEquals("LINKED",review(relation.put("subject","供应商").put("object","采购单"),"Offers"));
    }

    @Test void replacementReachesSkeletonWithItsQualifiers() {
        var t=new HarnessTest();
        var edit="""
        {"checked":{"S1":"订单需审批"},"changes":[{"section":"S1","replace":"S1#0","category":"RULE",
        "quote":"超过千元需复审","statement":"订单超过千元需复审","fact":{"subject":"订单","condition":"超过千元","effect":"需复审","modality":"MUST"}}]}
        """;
        var rules="""
        {"constraints":[],"policies":[{"key":"Review","scope":"Order","modality":"MUST","conditionText":"超过千元",
        "requirement":"复审","exceptions":[],"evidenceIds":["S1"]}],"coverage":{"S1#0":"K/Review"}}
        """;
        t.runWithInput(input->((ObjectNode)input.at("/fragments/0/knowledgeHints/0")).put("type","RULE").put("subject","订单")
            .put("effect","需审批"),edit,HarnessTest.INSPECT,HarnessTest.CORE,rules,HarnessTest.CLEAN);
        var row=t.inputs.get(2).at("/fragments/0/knowledgeHints/0");
        assertEquals("超过千元",row.path("condition").asText());
        assertEquals("需复审",row.path("effect").asText());
        assertEquals("MUST",row.path("modality").asText());
        assertFalse(row.has("quote"));
    }
}
