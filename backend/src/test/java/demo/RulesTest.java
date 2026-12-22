package demo;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class RulesTest {
    final ObjectNode draft=(ObjectNode)Store.parseJson("""
        {"schemaVersion":2,"concepts":[{"key":"Order","label":"订单","evidenceIds":["S1"]}],
        "relations":[],"inheritances":[],"dataProperties":[
        {"key":"amount","label":"金额","dataType":"decimal","owner":"Order","evidenceIds":["S1"]}],
        "constraints":[{"key":"Count","kind":"COUNT","scope":"Order","property":"amount","when":[],"min":1,"max":1,"evidenceIds":["S1"]}],
        "policies":[{"key":"Pay","scope":"Order","modality":"MUST","requirement":"审批",
        "when":[{"property":"amount","op":"GT","value":"10000"}],"evidenceIds":["S1"],
        "exceptions":[{"conditionText":"紧急","effect":"补办","evidenceIds":["S2"]}]}]}
        """);
    void check() {
        new Validation().check(draft,Store.parseJson("{\"fragments\":[{\"id\":\"S1\"},{\"id\":\"S2\"}]}"));
    }
    @Test void roundtrip() {
        check();
        var p=Codec.roundTrip(draft,List.of());
        assertFalse(p.turtle().contains("S2"));
        assertEquals(draft,Codec.restore(p.turtle(),Codec.evidenceMap(draft)));
        var notes=new ArrayList<Finding>();
        RunWorker.reviewCoverage(Store.parseJson("{\"S1#0\":\"审批\",\"S2#0\":\"例外\"}"),
            Store.parseJson("{\"S1#0\":\"K/Pay\"}"),draft,notes);
        assertEquals(List.of("KNOWLEDGE_LINKED","KNOWLEDGE_GAP"),notes.stream().map(Finding::code).toList());
    }
    @Test void rejectBadCount() {
        ((ObjectNode)draft.at("/constraints/0")).put("min",2);
        assertThrows(Validation.Invalid.class,this::check);
    }
    @Test void rejectUnknownSource() {
        ((ArrayNode)draft.at("/policies/0/exceptions/0/evidenceIds")).add("fake");
        assertThrows(Validation.Invalid.class,this::check);
    }
    @Test void validateShapes() {
        draft.withArray("constraints").addAll((ArrayNode)Store.parseJson("""
          [{"key":"Positive","scope":"Order","kind":"RANGE","property":"amount","when":[],
            "lower":{"inclusive":false,"value":"0"},"evidenceIds":["S1"]},
           {"key":"Allowed","scope":"Order","kind":"IN","property":"amount","when":[],
            "values":["1","2"],"evidenceIds":["S1"]}]
          """));
        check();
        var result=new InstanceCheck(draft,Codec.NS).run(Store.parseJson("""
          [{"id":"a","types":["Order"],"values":{"amount":["1.00"]}},
           {"id":"b","types":["Order"],"values":{"amount":["0"]}},
           {"id":"c","types":["Order"],"values":{}}]
          """));
        var failures=new ArrayList<String>();
        for(var r:result.get("checks")) if(r.get("status").asText().equals("FAIL"))
            failures.add(r.get("id").asText()+r.get("key").asText());
        assertEquals(List.of("cCount","bPositive","bAllowed"),failures);
        assertTrue(result.get("shapes").asText().contains("minExclusive"));
    }
    @Test void missingConditionDoesNotPass() {
        ((ObjectNode)draft.at("/constraints/0")).set("when",draft.at("/policies/0/when"));
        check();
        var report=new InstanceCheck(draft,Codec.NS).run(Store.parseJson("""
          [{"id":"a","types":["Order"],"values":{}}]
          """));
        assertEquals("UNKNOWN",report.at("/checks/0/status").asText());
        assertEquals("Count",report.at("/omitted/0").asText());
    }
}
