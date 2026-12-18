package demo;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.io.*;
import org.apache.jena.rdf.model.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("demo")
class DemoTest {
    @Autowired MockMvc http;
    @Autowired ObjectMapper json;
    ObjectNode draft;

    @BeforeEach void reset() throws Exception {
        draft=(ObjectNode)json.readTree(getClass().getResourceAsStream("/fixtures/draft.json"));
    }

    JsonNode send(String body,int status) throws Exception {
        var r=http.perform(post("/api/demo/"+(body==null?"generate":"preview"))
            .contentType("application/json").content(body==null?"":body)).andReturn().getResponse();
        assertEquals(status,r.getStatus());
        return json.readTree(r.getContentAsByteArray());
    }

    void reject(String code) throws Exception {
        assertEquals(code,send(draft.toString(),422).at("/findings/0/code").asText());
        reset();
    }

    @Test void sample() throws Exception {
        var context=http.perform(get("/api/demo/context")).andReturn().getResponse();
        assertEquals(3,json.readTree(context.getContentAsByteArray()).get("fragments").size());
        var p=send(null,200);
        assertEquals(draft,p.get("model"));
        assertTrue(p.get("findings").isEmpty());
        var expected=ModelFactory.createDefaultModel().read(getClass().getResourceAsStream("/fixtures/expected.ttl"),null,"TTL");
        assertTrue(expected.isIsomorphicWith(ModelFactory.createDefaultModel().read(new StringReader(p.get("turtle").asText()),null,"TTL")));
    }

    @Test void strict() throws Exception {
        for (String key:new String[]{"tables","metrics"}) {
            draft.putArray(key);
            reject("INVALID_SHAPE");
        }
        ((ObjectNode)draft.at("/concepts/0")).put("reviewStatus","OK");
        reject("INVALID_SHAPE");
        ((ObjectNode)draft.at("/concepts/0")).put("label",42);
        reject("INVALID_SHAPE");
        send("{",400);
        send("{\"x\":1,\"x\":2}",400);
    }

    @Test void references() throws Exception {
        ((ObjectNode)draft.at("/relations/0")).put("target","Missing");
        reject("UNKNOWN_CONCEPT");
        ((ObjectNode)draft.at("/relations/0")).put("key","Supplier");
        reject("DUPLICATE_KEY");
        ((ObjectNode)draft.at("/dataProperties/0")).put("dataType","float");
        reject("UNSUPPORTED_DATATYPE");
        draft.putArray("concepts");
        reject("EMPTY_MODEL");
    }

    @Test void cycles() throws Exception {
        ((ArrayNode)draft.get("inheritances")).addObject().put("child","PurchaseOrder")
            .put("parent","UrgentPurchaseOrder").putArray("evidenceIds");
        reject("INHERITANCE_CYCLE");
        ((ArrayNode)draft.get("relations")).addObject().put("source","Supplier").put("target","PurchaseOrder")
            .put("key","reverse").put("label","反向").putArray("evidenceIds").add("S2");
        send(draft.toString(),200);
    }

    @Test void evidence() throws Exception {
        ((ObjectNode)draft.at("/relations/0")).putArray("evidenceIds").add("S9");
        reject("INVALID_EVIDENCE");
        ((ObjectNode)draft.at("/relations/0")).putArray("evidenceIds");
        assertEquals("NO_EVIDENCE",send(draft.toString(),200).at("/findings/0/code").asText());
    }

    @Test void escaping() throws Exception {
        ((ObjectNode)draft.at("/concepts/0")).put("label","新采购单").put("description","引号\"\n下一行");
        var p=send(draft.toString(),200);
        assertEquals(draft,p.get("model"));
        String ttl=p.get("turtle").asText();
        assertTrue(ttl.contains("PurchaseOrder"));
        assertFalse(ttl.matches("(?s).*(S[123]|SELECT |CREATE TABLE).*"));
    }
}
