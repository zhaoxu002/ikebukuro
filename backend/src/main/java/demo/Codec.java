package demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.jena.rdf.model.*;
import org.apache.jena.vocabulary.*;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.*;

class Codec {
    static final String MD="urn:ikebukuro:modeldraft:2:";
    static final String NS="https://example.org/ontology/procurement#";
    private static final List<Resource> TYPES=List.of(OWL.Class,OWL.DatatypeProperty,OWL.ObjectProperty);

    static Preview roundTrip(JsonNode draft, List<Finding> findings) {
        return encode(draft, findings, NS, true);
    }

    static Preview roundTrip(JsonNode draft, List<Finding> findings, String namespace) {
        return encode(draft, findings, namespace, false);
    }

    private static Preview encode(JsonNode draft,List<Finding> findings,String namespace,boolean demo) {
        Model graph=ModelFactory.createDefaultModel();
        graph.setNsPrefix("p",namespace);
        graph.setNsPrefix("owl",OWL.NS);
        graph.setNsPrefix("rdfs",RDFS.getURI());
        graph.setNsPrefix("xsd",XSD.getURI());
        for (int g=0;g<3;g++) {
            for (var n:draft.get(Validation.GROUPS.get(g))) {
                var r=graph.createResource(namespace+n.get("key").asText(),TYPES.get(g));
                r.addProperty(RDFS.label,n.get("label").asText(),"zh");
                if (n.has("description")) r.addProperty(RDFS.comment,n.get("description").asText(),"zh");
                if (g!=0) {
                    r.addProperty(RDFS.domain,graph.createResource(namespace+n.get(g==1?"owner":"source").asText()));
                    r.addProperty(RDFS.range,graph.createResource(g==1?XSD.getURI()+n.get("dataType").asText():namespace+n.get("target").asText()));
                }
            }
        }
        for (var n:draft.get("inheritances"))
            graph.createResource(namespace+n.get("child").asText()).addProperty(RDFS.subClassOf,graph.createResource(namespace+n.get("parent").asText()));
        if(draft.has("schemaVersion")) {
            graph.setNsPrefix("md",MD);
            graph.createResource(namespace).addLiteral(graph.createProperty(MD+"version"),2);
            var clean=(ObjectNode)draft.deepCopy();
            Rules.entries(clean).values().forEach(row->row.remove("evidenceIds"));
            for(var group:Rules.GROUPS) {
                int index=0;
                for(var row:clean.get(group)) {
                    if(row.path("kind").asText().equals("DISJOINT"))
                        graph.createResource(namespace+row.get("scope").asText()).addProperty(OWL.disjointWith,
                            graph.createResource(namespace+row.get("other").asText()));
                    var resource=graph.createResource(namespace+row.get("key").asText());
                    resource.addProperty(RDF.type,graph.createResource(MD+group))
                        .addProperty(graph.createProperty(MD+"scope"),graph.createResource(namespace+row.get("scope").asText()))
                        .addLiteral(graph.createProperty(MD+"index"),index++)
                        .addProperty(graph.createProperty(MD+"definition"),graph.createTypedLiteral(row.toString(),RDF.getURI()+"JSON"));
                }
            }
        }
        var out=new StringWriter();
        graph.write(out,"TURTLE");
        var parsed=ModelFactory.createDefaultModel().read(new StringReader(out.toString()),null,"TURTLE");
        if (!parsed.isIsomorphicWith(graph)) throw new IllegalStateException();
        var projection=project(parsed, evidenceMap(draft), demo ? draft : null);
        if(draft.has("schemaVersion")&&!project(parsed,evidenceMap(draft),draft).equals(draft))
            throw new IllegalStateException("ModelDraft projection mismatch");
        return new Preview(projection,out.toString(),demo ? findings : remap(findings,draft,projection));
    }

    static String address(JsonNode row) {
        return row.has("key") ? "K/"+row.get("key").asText()
            : "I/"+row.get("child").asText()+"/"+row.get("parent").asText();
    }

    static ObjectNode evidenceMap(JsonNode draft) {
        var map=JsonNodeFactory.instance.objectNode();
        Rules.entries(draft).forEach((id,row)->map.set(id,row.get("evidenceIds")));
        return map;
    }

    // Only persisted, server-generated Turtle is accepted by this internal projection.
    static ObjectNode restore(String turtle,JsonNode evidence) {
        var graph=ModelFactory.createDefaultModel().read(new StringReader(turtle),null,"TURTLE");
        return project(graph,evidence,null);
    }

    private static ObjectNode project(Model model,JsonNode evidence,JsonNode demoOrder) {
        var result=JsonNodeFactory.instance.objectNode();
        for (int g=0;g<4;g++) {
            String group=Validation.GROUPS.get(g);
            var rows=result.putArray(group);
            // Neither RDF nor jsonb preserves insertion order. Sort persisted rows by address.
            var indexed=new TreeMap<String,ObjectNode>();
            if (g==3) {
                for (var edge : model.listStatements(null,RDFS.subClassOf,(RDFNode)null).toList()) {
                    var row=rows.objectNode().put("child",edge.getSubject().getLocalName())
                        .put("parent",edge.getResource().getLocalName());
                    indexed.put(address(row),row);
                }
            } else {
                for (var r : model.listResourcesWithProperty(RDF.type,TYPES.get(g)).toList()) {
                    var row=rows.objectNode().put("key",r.getLocalName())
                        .put("label",r.getRequiredProperty(RDFS.label).getString());
                    if (r.hasProperty(RDFS.comment)) row.put("description",r.getProperty(RDFS.comment).getString());
                    if (g!=0) {
                        row.put(g==1?"owner":"source",r.getRequiredProperty(RDFS.domain).getResource().getLocalName());
                        row.put(g==1?"dataType":"target",r.getRequiredProperty(RDFS.range).getResource().getLocalName());
                    }
                    indexed.put(address(row),row);
                }
            }
            indexed.forEach((key,row)->row.set("evidenceIds",evidence.path(key).isArray()
                ? evidence.get(key) : JsonNodeFactory.instance.arrayNode()));
            if (demoOrder==null) rows.addAll(indexed.values());
            else for (var original : demoOrder.get(group)) rows.add(indexed.get(address(original)));
        }
        if(model.contains(null,model.createProperty(MD+"version"))) {
            result.put("schemaVersion",2);
            for(var group:Rules.GROUPS) {
                var rows=result.putArray(group);
                var nodes=model.listResourcesWithProperty(RDF.type,model.createResource(MD+group)).toList();
                nodes.sort(Comparator.comparingInt(n->n.getRequiredProperty(model.createProperty(MD+"index")).getInt()));
                for(var node:nodes) rows.add(Store.parseJson(node.getRequiredProperty(model.createProperty(MD+"definition")).getString()));
            }
            Rules.entries(result).forEach((id,row)->row.set("evidenceIds",evidence.required(id)));
        }
        return result;
    }

    private static List<Finding> remap(List<Finding> findings,JsonNode draft,JsonNode projection) {
        Map<String,String> paths=new HashMap<>();
        for (String group : Validation.GROUPS) {
            var index=new HashMap<String,Integer>();
            int i=0;
            for (var row : projection.path(group)) index.put(address(row),i++);
            i=0;
            for (var row : draft.path(group))
                paths.put("/"+group+"/"+i++, "/"+group+"/"+index.get(address(row)));
        }
        return findings.stream().map(f->{
            // Intake findings point into the original response, before filtering or sorting.
            if (f.review()!=null || f.code().equals("DEFAULTED_EXCEPTIONS") || f.code().equals("NORMALIZED_NUMBER")) return f;
            String[] parts=f.path().split("/",4);
            if (parts.length<3) return f;
            String mapped=paths.get("/"+parts[1]+"/"+parts[2]);
            if (mapped==null) return f;
            return new Finding(f.severity(),f.code(),mapped+(parts.length==4?"/"+parts[3]:""),f.message());
        }).toList();
    }
}
