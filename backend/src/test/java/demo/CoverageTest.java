package demo;

import static demo.Store.parseJson;
import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class CoverageTest {
    private final JsonNode hints=parseJson("""
        {"S1.M1#0":"订单","S1.M1#1":"审批","S2.M1#0":"其他章节","S2.M1#1":"缺少元素"}
        """);
    private final JsonNode model=parseJson("""
        {"concepts":[{"key":"Order","evidenceIds":["S1.M1"]}]}
        """);

    @Test void mixedCoveragePreservesOnlyVerifiedLinks() {
        var notes=new ArrayList<Finding>();
        var coverage=RunWorker.normalizeCoverage(hints,parseJson("""
            {"S1.M1#0":" K/Order ","S1.M1#1":["K/Order"],"unknown":"K/Order",
             "S2.M1#0":"K/Order","S2.M1#1":"K/Deleted"}
            """),notes);
        assertEquals(3,coverage.size());
        assertFalse(coverage.has("unknown"));
        assertEquals("K/Order",coverage.path("S1.M1#0").asText());
        RunWorker.reviewCoverage(hints,coverage,model,notes);
        assertEquals(List.of("COVERAGE_IGNORED","KNOWLEDGE_LINKED","KNOWLEDGE_GAP","KNOWLEDGE_GAP","KNOWLEDGE_GAP"),
            notes.stream().map(Finding::code).toList());
        assertTrue(notes.get(3).message().contains("未引用"));
        assertTrue(notes.get(4).message().contains("找不到"));
    }

    @Test void malformedOrMissingCoverageCannotFailModelOrClaimCoverage() {
        for (JsonNode raw:List.of(MissingNode.getInstance(),parseJson("null"),parseJson("[]"),
                parseJson("true"),parseJson("42"),TextNode.valueOf("K/Order"),
                parseJson("{\"S1.M1#0\":null,\"S1.M1#1\":{},\"S2.M1#0\":\" \"}"))) {
            var notes=new ArrayList<Finding>();
            var coverage=RunWorker.normalizeCoverage(hints,raw,notes);
            assertTrue(coverage.isEmpty());
            RunWorker.reviewCoverage(hints,coverage,model,notes);
            assertEquals("COVERAGE_IGNORED",notes.getFirst().code());
            assertEquals(4,notes.stream().filter(n->n.code().equals("KNOWLEDGE_GAP")).count());
        }
    }

    @Test void debugExcerptsEscapeNewlinesAndLimitLength() {
        var value=TextNode.valueOf("one\r\ntwo");
        assertFalse(RunWorker.excerpt(value,100).contains("\n"));
        assertEquals(6,RunWorker.excerpt(value,5).length());
    }
}
