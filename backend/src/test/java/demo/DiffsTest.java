package demo;

import static demo.Store.parseJson;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

class DiffsTest {
    private final ObjectNode model=(ObjectNode)parseJson("""
        {"concepts":[{"key":"A","label":"甲","evidenceIds":["G1","A1","S1.C1"]},
                     {"key":"B","label":"乙","evidenceIds":[]}],
         "dataProperties":[],"relations":[],
         "inheritances":[{"child":"B","parent":"A","evidenceIds":["S1.C1"]}]}
        """);
    private final ObjectNode original=(ObjectNode)parseJson("""
        {"goal":"旧目标","answers":[{"question":"Q","answer":"A"}],"refs":{
            "G1":{"kind":"GOAL"},"A1":{"kind":"ANSWER","answerIndex":0},
            "S1.C1":{"kind":"FILE","versionId":"9","localId":"C1"}}}
        """);
    private final ArrayNode empty=JsonNodeFactory.instance.arrayNode();

    @Test void shortIdsReorderWithoutSemanticChange() {
        var now=parseJson("""
            {"goal":"旧目标","answers":[{"question":"其他","answer":"新答案"},{"question":"Q","answer":"A"}],
             "refs":{"G1":{"kind":"GOAL"},"A1":{"kind":"ANSWER","answerIndex":0},
             "A2":{"kind":"ANSWER","answerIndex":1},
             "S1.C1":{"kind":"FILE","versionId":"10","localId":"C1"},
             "S2.C1":{"kind":"FILE","versionId":"9","localId":"C1"}}}
            """);
        var result=Diffs.rebind(model,original,now,empty);
        assertTrue(empty.isEmpty());
        assertEquals(parseJson("[\"G1\",\"A2\",\"S2.C1\"]"),result.at("/concepts/0/evidenceIds"));
        assertEquals("S2.C1",result.at("/inheritances/0/evidenceIds/0").asText());
        assertEquals("S1.C1",model.at("/inheritances/0/evidenceIds/0").asText());
        var ids=(ArrayNode)result.at("/concepts/0/evidenceIds");
        ids.add(ids.remove(0));
        var concepts=(ArrayNode)result.get("concepts");
        concepts.add(concepts.remove(0));
        assertTrue(Diffs.compare(model,original,result,now,empty).isEmpty());
    }

    @Test void changedTextOrVersionNeverReusesAnOldId() {
        var now=original.deepCopy().put("goal","新目标");
        ((ObjectNode)now.at("/answers/0")).put("answer","不同回答");
        ((ObjectNode)now.at("/refs/S1.C1")).put("versionId","10");
        var warnings=JsonNodeFactory.instance.arrayNode();
        var result=Diffs.rebind(model,original,now,warnings);
        assertTrue(result.at("/concepts/0/evidenceIds").isEmpty());
        assertTrue(result.at("/inheritances/0/evidenceIds").isEmpty());
        assertEquals(2,warnings.size());
        assertEquals("EVIDENCE_DROPPED",warnings.at("/0/code").asText());
        var changes=Diffs.compare(model,original,model,now,empty);
        assertEquals(2,changes.size());
        assertEquals("I/B/A",changes.at("/0/target").asText());
        assertEquals("K/A",changes.at("/1/target").asText());
        for (var row:changes) assertEquals(parseJson("[\"evidenceIds\"]"),row.get("fields"));
    }

    @Test void feedbackMatchesOnlyItsExactAddress() {
        var after=model.deepCopy();
        ((ObjectNode)after.at("/concepts/0")).put("label","新名称");
        var feedback=(ArrayNode)parseJson("""
            [{"target":"MODEL","feedbackId":"1"},{"target":"I/B/A","feedbackId":"2"},
             {"target":"K/A","feedbackId":"3"},{"target":"K/A","feedbackId":"4"}]
            """);
        var changes=Diffs.compare(model,original,after,original,feedback);
        assertEquals(2,changes.size());
        assertEquals("UNCHANGED",changes.at("/0/change").asText());
        assertTrue(changes.at("/0/fields").isEmpty());
        assertEquals(parseJson("[\"2\"]"),changes.at("/0/feedbackIds"));
        assertEquals("MODIFIED",changes.at("/1/change").asText());
        assertEquals(parseJson("[\"label\"]"),changes.at("/1/fields"));
        assertEquals(parseJson("[\"3\",\"4\"]"),changes.at("/1/feedbackIds"));
        var unrelated=Diffs.compare(model,original,after,original,empty);
        assertEquals(1,unrelated.size());
        assertTrue(unrelated.at("/0/feedbackIds").isEmpty());
    }

    @Test void differentKeyRemovesAndAddsIncludingTheInheritanceEdge() {
        var after=model.deepCopy();
        ((ObjectNode)after.at("/concepts/1")).put("key","C");
        ((ObjectNode)after.at("/inheritances/0")).put("child","C");
        var changes=Diffs.compare(model,original,after,original,empty);
        assertEquals(4,changes.size());
        assertEquals("REMOVED",changes.at("/0/change").asText());
        assertEquals("ADDED",changes.at("/1/change").asText());
        assertEquals("K/B",changes.at("/2/target").asText());
        assertEquals("K/C",changes.at("/3/target").asText());
        assertEquals(parseJson("[\"evidenceIds\",\"key\",\"label\",\"type\"]"),changes.at("/3/fields"));
    }
}
