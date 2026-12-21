package demo;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

class DeepSeekTest {
    private final JsonNode snapshot=Store.parseJson("""
        {"payload":{"model":"test-model"}}
        """);

    @Test void keyRequiredBeforeDispatch() {
        var client=new DeepSeek("  ","https://api.deepseek.com",10,180);
        var error=assertThrows(Store.Problem.class,()->client.check(snapshot));
        assertEquals(422,error.status);
        assertEquals("MODEL_NOT_CONFIGURED",error.finding.code());
    }

    @Test void refusesRemotePlaintextAndEmbeddedCredentials() {
        for (String base:new String[]{"http://example.org","https://name:secret@example.org","https://example.org/?key=test"}) {
            var client=new DeepSeek("test",base,10,180);
            var error=assertThrows(Store.Problem.class,()->client.check(snapshot));
            assertEquals("MODEL_NOT_CONFIGURED",error.finding.code());
            assertFalse(error.getMessage().contains(base));
        }
    }

    @Test void ignoresReasoningAndRejectsUnknownEvidence() {
        var reply=Store.parseJson("""
            {"choices":[{"finish_reason":"stop","message":{"reasoning_content":"private","content":"{}"}}]}
            """);
        assertTrue(DeepSeek.content(reply).isEmpty());
        var questions=Store.parseJson("""
            {"questions":[{"questionId":"Q1","question":"标题","reason":"范围","options":[],"evidenceIds":["S3"]}]}
            """);
        var error=assertThrows(Store.Problem.class,()->RunWorker.checkQuestions(questions,Store.parseJson("{}")));
        assertEquals("INVALID_EVIDENCE",error.finding.code());
    }
}
