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
}
