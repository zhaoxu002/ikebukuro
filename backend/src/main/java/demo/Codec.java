package demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.apache.jena.rdf.model.*;
import org.apache.jena.vocabulary.*;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.*;

class Codec {
    static final String NS="https://example.org/ontology/procurement#";
    private static final List<Resource> TYPES=List.of(OWL.Class,OWL.DatatypeProperty,OWL.ObjectProperty);

    static Preview roundTrip(JsonNode draft,List<Finding> findings) {
        Model graph=ModelFactory.createDefaultModel();
        graph.setNsPrefix("p",NS);
        graph.setNsPrefix("owl",OWL.NS);
        graph.setNsPrefix("rdfs",RDFS.getURI());
        graph.setNsPrefix("xsd",XSD.getURI());
        for (int g=0;g<3;g++) {
            for (var n:draft.get(Validation.GROUPS.get(g))) {
                var r=graph.createResource(NS+n.get("key").asText(),TYPES.get(g));
                r.addProperty(RDFS.label,n.get("label").asText(),"zh");
                if (n.has("description")) r.addProperty(RDFS.comment,n.get("description").asText(),"zh");
                if (g!=0) {
                    r.addProperty(RDFS.domain,graph.createResource(NS+n.get(g==1?"owner":"source").asText()));
                    r.addProperty(RDFS.range,graph.createResource(g==1?XSD.getURI()+n.get("dataType").asText():NS+n.get("target").asText()));
                }
            }
        }
        for (var n:draft.get("inheritances"))
            graph.createResource(NS+n.get("child").asText()).addProperty(RDFS.subClassOf,graph.createResource(NS+n.get("parent").asText()));
        var out=new StringWriter();
        graph.write(out,"TURTLE");
        var parsed=ModelFactory.createDefaultModel().read(new StringReader(out.toString()),null,"TURTLE");
        if (!parsed.isIsomorphicWith(graph)) throw new IllegalStateException();
        return new Preview(project(parsed,draft),out.toString(),findings);
    }

    // Keep input order and evidence outside RDF. All semantic fields come from the parsed graph.
    private static JsonNode project(Model model,JsonNode draft) {
        var result=JsonNodeFactory.instance.objectNode();
        for (int g=0;g<4;g++) {
            String group=Validation.GROUPS.get(g);
            var rows=result.putArray(group);
            for (var original:draft.get(group)) {
                var row=rows.addObject();
                row.set("evidenceIds",original.get("evidenceIds"));
                if (g==3) {
                    var edge=model.listStatements(model.getResource(NS+original.get("child").asText()),
                        RDFS.subClassOf,model.getResource(NS+original.get("parent").asText())).nextStatement();
                    row.put("child",edge.getSubject().getLocalName()).put("parent",edge.getResource().getLocalName());
                    continue;
                }
                var r=model.getResource(NS+original.get("key").asText());
                if (!r.hasProperty(RDF.type,TYPES.get(g))) throw new IllegalStateException();
                row.put("key",r.getLocalName()).put("label",r.getRequiredProperty(RDFS.label).getString());
                if (r.hasProperty(RDFS.comment)) row.put("description",r.getProperty(RDFS.comment).getString());
                if (g!=0) {
                    row.put(g==1?"owner":"source",r.getRequiredProperty(RDFS.domain).getResource().getLocalName());
                    row.put(g==1?"dataType":"target",r.getRequiredProperty(RDFS.range).getResource().getLocalName());
                }
            }
        }
        return result;
    }
}
