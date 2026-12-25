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
    void invalid(String path,String reason) {
        var error=assertThrows(Validation.Invalid.class,this::check);
        assertEquals("INVALID_SHAPE",error.code);
        assertEquals(path,error.path);
        assertTrue(error.getMessage().contains(reason),error::getMessage);
    }

    @Test void pinpointSecondPolicyFailure() {
        var policy=(ObjectNode)draft.at("/policies/0").deepCopy();
        draft.withArray("policies").add(policy.put("key","Review"));
        policy.put("conditionText","需复核");
        invalid("/policies/1/conditionText","只能填写一个");
        policy.remove("when");
        policy.put("modality","SHOULD");
        invalid("/policies/1/modality","MUST_NOT");
        policy.put("modality","MAY").put("actor","Unknown");
        invalid("/policies/1/actor","概念 key");
        policy.remove("actor");
        policy.remove("exceptions");
        invalid("/policies/1/exceptions","MISSING");
        policy.putArray("exceptions");
        check();
    }

    @Test void distinguishPropertyFailures() {
        var rule=(ObjectNode)draft.at("/constraints/0");
        String path="/constraints/0/property";
        rule.putArray("property");
        invalid(path,"ARRAY");
        rule.put("property","missing");
        invalid(path,"未找到");
        draft.withArray("concepts").addObject().put("key","Vendor").put("label","供应商")
            .putArray("evidenceIds").add("S1");
        rule.put("property","amount").put("scope","Vendor");
        invalid(path,"Order");
        rule.put("scope","Order").put("kind","BEFORE").put("other","end");
        rule.remove(List.of("min","max"));
        invalid(path,"dateTime");
    }

    List<Finding> prepare(com.fasterxml.jackson.databind.JsonNode base) {
        var notes=new ArrayList<Finding>();
        RuleIntake.prepare(draft,draft,base,Store.parseJson("{\"S1\":{},\"S2\":{}}"),false,notes);
        return notes;
    }

    @Test void defaultOnlyOmittedExceptionsOnModelOutput() {
        ((ObjectNode)draft.at("/policies/0")).remove("exceptions");
        var notes=prepare(MissingNode.getInstance());
        assertTrue(prepare(MissingNode.getInstance()).isEmpty());
        check();
        assertEquals(Store.parseJson("[]"),draft.at("/policies/0/exceptions"));
        assertEquals("DEFAULTED_EXCEPTIONS",notes.getFirst().code());
        assertEquals(draft,Codec.restore(Codec.roundTrip(draft,notes).turtle(),Codec.evidenceMap(draft)));
        for (var value:Store.parseJson("[null,{},false]")) {
            ((ObjectNode)draft.at("/policies/0")).set("exceptions",value);
            invalid("/policies/0/exceptions","必须是数组");
        }
    }

    @Test void quarantineWholePolicyAndBrokenConstraintPreservingOriginalPaths() {
        var bad=draft.withArray("policies").addObject();
        bad.setAll((ObjectNode)draft.at("/policies/0").deepCopy());
        bad.put("key","BadPolicy");
        ((ObjectNode)bad.at("/exceptions/0")).remove("conditionText");
        draft.withArray("policies").add(((ObjectNode)bad.deepCopy()).put("key","AnotherBad"));
        ((ObjectNode)draft.at("/constraints/0")).put("property","unknown");
        var notes=prepare(MissingNode.getInstance());
        check();
        var preview=Codec.roundTrip(draft,notes,Codec.NS);
        assertEquals(1,preview.model().path("policies").size());
        assertTrue(preview.model().path("constraints").isEmpty());
        assertFalse(preview.turtle().contains("BadPolicy"));
        assertEquals(3,preview.findings().size());
        var issue=preview.findings().get(1);
        assertEquals("/policies/1/exceptions/0/when",issue.path());
        assertEquals(bad,issue.review().original());
        assertEquals(List.of("S1","S2"),issue.review().evidenceIds());
        assertEquals("/policies/2/exceptions/0/when",notes.getLast().path());
        assertTrue(new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(issue).at("/review/original/exceptions/0/effect").isTextual());
    }

    @Test void invalidRevisionRetainsSameKeyBasePolicy() {
        var prior=draft.deepCopy();
        ((ObjectNode)draft.at("/policies/0")).put("requirement","变更").remove("exceptions");
        var notes=prepare(prior);
        assertEquals(prior,draft);
        assertTrue(notes.getFirst().review().retainedBase());
        assertFalse(notes.getFirst().review().original().has("exceptions"));
        check();
    }

    @Test void normalizeExactNumbersOnlyAndRejectBrokenCore() {
        ((ObjectNode)draft.at("/constraints/0")).put("min","1");
        ((ObjectNode)draft.at("/policies/0/when/0")).put("value",10000);
        assertEquals(2,prepare(MissingNode.getInstance()).size());
        check();
        assertTrue(draft.at("/constraints/0/min").isInt());
        assertTrue(draft.at("/policies/0/when/0/value").isTextual());
        ((ObjectNode)draft.at("/constraints/0")).put("min","1.5");
        assertEquals("RULE_REVIEW",prepare(MissingNode.getInstance()).getFirst().code());
        draft.putArray("concepts");
        assertThrows(Validation.Invalid.class,()->prepare(MissingNode.getInstance()));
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
    @Test void conflictingCounts() {
        var duplicate=(ObjectNode)draft.at("/constraints/0").deepCopy();
        draft.withArray("constraints").add(duplicate.put("key","Forbidden").put("min",0).put("max",0));
        assertThrows(Validation.Invalid.class,this::check);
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
        draft.putArray("policies");
        check();
        var report=new InstanceCheck(draft,Codec.NS).run(Store.parseJson("""
          [{"id":"a","types":["Order"],"values":{}}]
          """));
        assertEquals("UNKNOWN",report.at("/checks/0/status").asText());
        assertEquals("Count",report.at("/omitted/0").asText());
    }
    @Test void inheritedDisjointnessAndCrossObjectTime() {
        for(String name:List.of("Urgent","Vendor"))
            draft.withArray("concepts").addObject().put("key",name).put("label",name).putArray("evidenceIds").add("S1");
        draft.withArray("inheritances").addObject().put("child","Urgent").put("parent","Order").putArray("evidenceIds").add("S1");
        draft.withArray("relations").addObject().put("key","vendor").put("source","Order").put("target","Vendor")
            .put("label","供应商").putArray("evidenceIds").add("S1");
        for(String name:List.of("start","end","active"))
            draft.withArray("dataProperties").addObject().put("key",name).put("label",name)
                .put("dataType",name.equals("active")?"boolean":"dateTime").put("owner",name.equals("active")?"Vendor":"Order")
                .putArray("evidenceIds").add("S1");
        draft.set("constraints",Store.parseJson("""
          [{"key":"Exclusive","kind":"DISJOINT","scope":"Order","other":"Vendor","when":[],"evidenceIds":["S1"]},
           {"key":"Sequence","kind":"BEFORE","scope":"Order","property":"start","other":"end",
            "when":[{"via":"vendor","property":"active","op":"EQ","value":true}],"evidenceIds":["S1"]}]
          """));
        check();
        var p=Codec.roundTrip(draft,List.of());
        assertTrue(p.turtle().contains("disjointWith"));
        var report=new InstanceCheck(draft,Codec.NS).run(Store.parseJson("""
          [{"id":"x","types":["Urgent","Vendor"],"values":{"vendor":["v"],"amount":["10001"],
           "start":["2026-01-01T10:00:00+08:00"],"end":["2026-01-01T03:00:00Z"]}},
           {"id":"v","types":["Vendor"],"values":{"active":[true]}}]
          """));
        assertEquals("Order",report.at("/inferred/x/0").asText());
        assertEquals("UNKNOWN",report.at("/checks/0/status").asText());
        assertEquals("FAIL",report.at("/checks/1/status").asText());
        assertEquals("PASS",report.at("/checks/2/status").asText());
    }
}
