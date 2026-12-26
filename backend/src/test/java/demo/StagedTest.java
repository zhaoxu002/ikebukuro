package demo;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.Test;
import static demo.Store.parseJson;
import static org.junit.jupiter.api.Assertions.*;

class StagedTest {
    private static ObjectNode obj(String json) { return (ObjectNode)parseJson(json); }

    @Test void normalizeAndExpandWithoutRenumbering() {
        var input=obj("""
            {"fragments":[{"id":"S1.M1","knowledgeHints":["订单",{"origin":"TABLE","statement":"订单"},
                {"origin":"TABLE","statement":"订单（出处）：手册"},"支付","冲突","后续"]}]}
            """);
        var snap=obj("{}");
        Knowledge.prepare(input.path("fragments"),snap);
        assertEquals("S1.M1#2",input.at("/fragments/0/knowledgeHints/1/hintId").asText());
        assertEquals("REFERENCE",input.at("/fragments/0/knowledgeHints/1/category").asText());
        var findings=new ArrayList<Finding>();
        var raw=obj("""
            {"S1.M1#0":{"status":"LINKED","targets":["Order","K/Pay"]},
             "S1.M1#2":{"status":"EVIDENCE_ONLY","targets":[],"reason":"出处"},
             "S1.M1#3":{"status":"PARTIAL","targets":["K/Pay"],"reason":"缺少限制"},
             "S1.M1#4":{"status":"CONFLICT","targets":[],"reason":"金额冲突"},
             "S1.M1#5":{"status":"LINKED","targets":["K/Pay","K/Bad","K/Other"]}}
            """);
        var coverage=Coverage.normalize(snap.get("knowledge"),raw,findings);
        Coverage.review(snap.get("knowledge"),snap.get("knowledgeAliases"),coverage,obj("""
            {"concepts":[{"key":"Order","evidenceIds":["S1.M1"]},{"key":"Pay","evidenceIds":["S1.M1"]},
            {"key":"Other","evidenceIds":["S2.M1"]}]}
            """),findings);
        assertEquals(List.of("LINKED","MERGED","EVIDENCE_ONLY","PARTIAL","CONFLICT","INVALID"),
            findings.stream().map(f->f.mapping().status()).toList());
        assertEquals(List.of("INFO","INFO","INFO","WARNING","WARNING","ERROR"),
            findings.stream().map(Finding::severity).toList());
        assertEquals(List.of("K/Order","K/Pay"),findings.get(1).mapping().verified());
        assertEquals(List.of("K/Pay"),findings.getLast().mapping().verified());
        assertEquals(raw.get("S1.M1#5"),findings.getLast().mapping().raw());
    }

    @Test void fixedSkeletonAndBudget() throws Exception {
        var prompt=new InputsPrompt();
        var snap=obj("{}");
        snap.set("payload",prompt.payload("test","CORE",1024,obj("{}")));
        snap.set("rulePrompt",prompt.payload("test","RULES",1024,obj("{}")).at("/messages/0/content"));
        snap.putObject("budget").put("contextLimit",131072);
        var core=obj("""
            {"concepts":[{"key":"Order","label":"订单","evidenceIds":["S1"]}],
             "dataProperties":[],"relations":[],"inheritances":[]}
            """);
        var context=obj("{\"fragments\":[{\"id\":\"S1\"}]}");
        var next=RunWorker.ruleRequest(snap,core,context);
        assertEquals(core,parseJson(next.at("/payload/messages/1/content").asText()).get("skeleton"));
        assertEquals("{}",snap.at("/payload/messages/1/content").asText());
        var rules=obj("{\"constraints\":[],\"policies\":[],\"coverage\":{}}");
        assertEquals(2,RunWorker.combine(core,rules).path("schemaVersion").asInt());
        rules.putArray("concepts");
        assertThrows(Store.Problem.class,()->RunWorker.combine(core,rules));
        snap.withObject("/budget").put("contextLimit",100);
        assertThrows(Store.Problem.class,()->RunWorker.ruleRequest(snap,core,context));
        var usage=obj("{}");
        for(int i=0;i<2;i++) RunWorker.addUsage(usage,obj("{\"usage\":{\"total_tokens\":42}}"));
        assertEquals(84,usage.path("total_tokens").asInt());
    }
}
