package demo;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import org.junit.jupiter.api.Test;

class VersionCodecTest {
    @Test void stableHistoryProjectionWithSeparateEvidenceAndRemappedFindings() throws Exception {
        var mapper=new ObjectMapper();
        var draft=mapper.readTree(getClass().getResourceAsStream("/fixtures/draft.json"));
        var concepts=(ArrayNode)draft.get("concepts");
        concepts.insert(0,concepts.remove(2));
        var urgent=(ObjectNode)concepts.get(0);
        urgent.putArray("evidenceIds");
        var findings=List.of(
            new Finding("WARNING","NO_EVIDENCE","/concepts/0/evidenceIds","缺少依据"),
            new Finding("WARNING","ESTIMATE_APPROXIMATE","","估算"));
        var ns="https://example.org/ontology/abc-123#";
        var preview=Codec.roundTrip(draft,findings,ns);
        assertTrue(preview.turtle().contains(ns));
        assertFalse(preview.turtle().contains(Codec.NS));
        assertFalse(preview.turtle().contains("S3"));
        assertEquals("/concepts/2/evidenceIds",preview.findings().getFirst().path());
        assertEquals(findings.getLast(),preview.findings().getLast());
        var evidence=Codec.evidenceMap(preview.model());
        assertEquals("S3",evidence.get("I/UrgentPurchaseOrder/PurchaseOrder").get(0).asText());
        assertEquals("S2",evidence.get("K/hasSupplier").get(0).asText());
        var restored=Codec.restore(preview.turtle(),mapper.readTree(evidence.toString()));
        assertEquals(preview.model(),restored);
        assertEquals(urgent,restored.at("/concepts/2"));
    }
}
