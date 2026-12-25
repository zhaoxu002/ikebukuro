package demo;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class TurtleProjectionTest {
    private static final String PREFIX="""
        @prefix owl: <http://www.w3.org/2002/07/owl#> .
        @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
        @prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
        @prefix a: <https://a.example/> .
        @prefix b: <https://b.example/> .
        """;

    private static TurtleProjection.Result project(String body) {
        return new TurtleProjection().convert(TurtleProjection.read(PREFIX+body,Codec.NS),Codec.NS);
    }

    @Test void distinguishesNamespacesAndPreservesNonEditableEdges() {
        var result=project("""
            a:Order a owl:Class ; rdfs:label "Order"@en, "订单"@zh-CN ; rdfs:subClassOf b:Order .
            b:Order a rdfs:Class ; rdfs:subClassOf a:Order .
            a:金额 a owl:DatatypeProperty ; rdfs:domain a:Order ; rdfs:range xsd:decimal .
            a:multi a owl:ObjectProperty ; rdfs:domain a:Order, b:Order ; rdfs:range b:Order .
            """);
        var model=result.preview().model();
        assertEquals(2,model.get("concepts").size());
        assertEquals(3,result.iris().size());
        assertEquals("订单",model.at("/concepts/0/label").asText());
        assertEquals(1,model.get("inheritances").size());
        assertTrue(model.get("relations").isEmpty());
        assertEquals("decimal",model.at("/dataProperties/0/dataType").asText());
        assertTrue(result.preview().findings().stream().anyMatch(f->f.code().equals("RDF_ONLY")));
    }

    @Test void roundTripsSystemRulesWithNewProvenance() {
        var draft=new RulesTest().draft;
        var original=Codec.roundTrip(draft,List.of(),Codec.NS);
        var result=new TurtleProjection().convert(TurtleProjection.read(original.turtle(),Codec.NS),Codec.NS);
        Rules.entries(draft).values().forEach(row -> row.putArray("evidenceIds").add("T1"));
        assertEquals(draft,result.preview().model());
    }

    @Test void neverTreatsArbitraryRdfAsInternalModelMetadata() {
        var model=project("""
            a:Order a owl:Class .
            a:Bad a <urn:ikebukuro:modeldraft:2:policies> ;
                <urn:ikebukuro:modeldraft:2:definition> "invalid json" .
            """).preview().model();
        assertEquals(1,model.path("concepts").size());
        assertTrue(model.get("policies").isEmpty());
        assertThrows(Store.Problem.class,()->project("a:Order a ."));
    }

    @Test void neighborhoodIncludesAncestorsScopedRulesAndTheirDependencies() {
        var input=(ObjectNode)Store.parseJson("""
            {"fragments":[{"id":"S1.M1","text":"加急订单的售后流程"}],"baseModel":{
                "concepts":[{"key":"Urgent","label":"加急订单"},{"key":"Order","label":"订单基类"},
                  {"key":"Buyer","label":"购买者"},{"key":"Other","label":"其他"}],
                "inheritances":[{"child":"Urgent","parent":"Order"}],
                "relations":[{"key":"buyer","source":"Order","target":"Buyer"}],
                "dataProperties":[{"key":"level","owner":"Buyer"},{"key":"id","owner":"Other"}],
                "policies":[{"key":"Review","scope":"Order","exceptions":[{"when":[{"via":"buyer","property":"level"}]}]}]
            }}
            """);
        var result=LocalContext.narrow(input);
        assertEquals(3,result.at("/baseModel/concepts").size());
        assertEquals("Review",result.at("/baseModel/policies/0/key").asText());
        assertEquals("buyer",result.at("/baseModel/relations/0/key").asText());
        assertEquals("level",result.at("/baseModel/dataProperties/0/key").asText());
        assertEquals("Other",result.at("/conceptIndex/0/0").asText());
        assertEquals("id",result.at("/reservedKeys/0").asText());
        assertEquals(4,input.at("/baseModel/concepts").size());
    }
}
