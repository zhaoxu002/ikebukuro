package demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import java.io.StringWriter;
import org.apache.jena.graph.Node;
import org.apache.jena.graph.NodeFactory;
import org.apache.jena.graph.Triple;
import org.apache.jena.rdf.model.*;
import org.apache.jena.riot.*;
import org.apache.jena.riot.system.ErrorHandlerFactory;
import org.apache.jena.vocabulary.*;

import static demo.Store.*;

/** Read untrusted Turtle as data, independently of the trusted internal Codec projection. */
final class TurtleProjection {
    private static final Set<String> XSD_TYPES=Set.of("string","integer","decimal","boolean","date","dateTime");
    private static final JsonNodeFactory JSON=JsonNodeFactory.instance;
    private final ObjectNode draft=JSON.objectNode().put("schemaVersion",2);
    private final ObjectNode iris=JSON.objectNode();
    private final Map<String,String> keys=new HashMap<>();
    private final List<Finding> notes=new ArrayList<>();
    private int opaque;
    record Result(Preview preview,ObjectNode iris,long triples) {}

    static Model read(String text,String base) {
        var graph=ModelFactory.createDefaultModel();
        try {
            // Never pass the upload as a location or follow owl:imports.
            RDFParser.fromString(text).lang(Lang.TURTLE).base(base)
                .errorHandler(ErrorHandlerFactory.errorHandlerNoLogging).parse(graph);
        } catch (RiotParseException e) {
            throw fail(422,"INVALID_TURTLE","/content","Turtle 语法错误，第 "+e.getLine()+" 行，第 "+e.getCol()+" 列");
        } catch (RuntimeException | StackOverflowError e) {
            throw fail(422,"INVALID_TURTLE","/content","无法解析 Turtle，请检查语法和嵌套深度");
        }
        if (graph.isEmpty()) throw fail(422,"EMPTY_GRAPH","/content","未找到 RDF 三元组");
        return graph;
    }

    private String key(Resource r) {
        return keys.computeIfAbsent(r.getURI(),uri->{
            String local=r.getLocalName();
            boolean simple=local!=null && local.matches("[A-Za-z][A-Za-z0-9_]{0,119}");
            String stem=simple ? local : "Resource";
            String id=stem;
            if (iris.has(id) || !simple)
                id=stem+"_"+UUID.nameUUIDFromBytes(uri.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                    .toString().replace("-","");
            while (iris.has(id)) id+="_";
            iris.put(id,uri);
            return id;
        });
    }

    private static int priority(Literal value) {
        String tag=value.getLanguage().toLowerCase(Locale.ROOT);
        return tag.equals("zh") || tag.startsWith("zh-") ? 0 : tag.isEmpty() ? 1 : 2;
    }

    private static Optional<String> annotation(Resource r,Property p) {
        return r.listProperties(p).toList().stream().map(Statement::getObject)
            .filter(RDFNode::isLiteral).map(RDFNode::asLiteral)
            .filter(v->!v.getLexicalForm().isBlank() && !v.getLexicalForm().contains("\0"))
            .min(Comparator.comparingInt(TurtleProjection::priority).thenComparing(Literal::getLexicalForm))
            .map(Literal::getLexicalForm);
    }

    private ObjectNode row(String group) {
        var item=draft.withArray(group).addObject();
        item.putArray("evidenceIds").add("T1");
        return item;
    }

    private ObjectNode named(String group,Resource r) {
        var name=r.getLocalName();
        var label=annotation(r,RDFS.label).or(()->annotation(r,ResourceFactory.createProperty(
            "http://www.w3.org/2004/02/skos/core#prefLabel"))).orElse(name==null||name.isBlank()?r.getURI():name);
        var item=row(group).put("key",key(r)).put("label",label);
        annotation(r,RDFS.comment).ifPresent(v->item.put("description",v));
        return item;
    }

    private static Resource single(Resource property,Property field) {
        var values=property.listProperties(field).toList();
        if (values.size()!=1 || !values.getFirst().getObject().isURIResource()) return null;
        return values.getFirst().getResource();
    }

    private static boolean vocabulary(String uri) {
        return uri.startsWith(OWL.NS)||uri.startsWith(RDF.getURI())||uri.startsWith(RDFS.getURI())
            ||uri.startsWith(XSD.getURI())||uri.startsWith("urn:ikebukuro:modeldraft:2:");
    }

    private void project(Model graph) {
        for (String group:Validation.GROUPS) draft.putArray(group);
        var classes=new TreeSet<String>();
        var properties=new TreeSet<String>();
        var edges=new TreeMap<String,Set<String>>();
        for (var s:graph.listStatements().toList()) {
            var r=s.getSubject();
            var o=s.getObject();
            if (s.getPredicate().equals(RDF.type) && o.isURIResource()) {
                if (!vocabulary(o.asResource().getURI())) classes.add(o.asResource().getURI());
                if (!r.isURIResource()) continue;
                if (o.equals(OWL.Class)||o.equals(RDFS.Class)) classes.add(r.getURI());
                if (o.equals(OWL.ObjectProperty)||o.equals(OWL.DatatypeProperty)||o.equals(RDF.Property))
                    properties.add(r.getURI());
            }
            if (s.getPredicate().equals(RDFS.subClassOf)) {
                if (r.isURIResource()) classes.add(r.getURI());
                if (o.isURIResource()) classes.add(o.asResource().getURI());
                if (r.isURIResource() && o.isURIResource())
                    edges.computeIfAbsent(r.getURI(),k->new TreeSet<>()).add(o.asResource().getURI());
                else opaque++;
            }
            if (r.isURIResource() && s.getPredicate().equals(RDFS.domain)) properties.add(r.getURI());
        }
        // Collect implicit domain/range classes before assigning keys to properties.
        // A resource may legally act as both a class and a property in RDF.
        for (String uri:properties) {
            var r=graph.getResource(uri);
            for (var st:r.listProperties(RDFS.domain).toList())
                if (st.getObject().isURIResource()) classes.add(st.getResource().getURI());
            if (r.hasProperty(RDF.type,OWL.ObjectProperty)) {
                for (var st:r.listProperties(RDFS.range).toList())
                    if (st.getObject().isURIResource() && !st.getResource().getURI().startsWith(XSD.getURI()))
                        classes.add(st.getResource().getURI());
            }
        }
        for (String uri:properties) {
            var r=graph.getResource(uri);
            var from=single(r,RDFS.domain);
            var to=single(r,RDFS.range);
            if (from==null || to==null || classes.contains(uri) || r.hasProperty(RDF.type,OWL.AnnotationProperty)) { opaque++; continue; }
            boolean data=to.getURI().startsWith(XSD.getURI());
            if ((data && (!XSD_TYPES.contains(to.getLocalName()) || r.hasProperty(RDF.type,OWL.ObjectProperty)))
                || (!data && (r.hasProperty(RDF.type,OWL.DatatypeProperty)||to.equals(RDFS.Literal)
                    ||to.hasProperty(RDF.type,RDFS.Datatype)))) { opaque++; continue; }
            classes.add(from.getURI());
            if (data) named("dataProperties",r).put("owner",key(from)).put("dataType",to.getLocalName());
            else {
                classes.add(to.getURI());
                named("relations",r).put("source",key(from)).put("target",key(to));
            }
        }
        if (classes.size()>10000) throw fail(413,"GRAPH_LIMIT","/content","可编辑概念过多，请拆分本体");
        for (String group:List.of("dataProperties","relations")) {
            var iter=draft.path(group).elements();
            while (iter.hasNext()) {
                var item=iter.next();
                if (classes.contains(iris.get(item.get("key").asText()).asText())) { iter.remove(); opaque++; }
            }
        }
        for (String uri:classes) named("concepts",graph.getResource(uri));
        var accepted=new HashMap<String,Set<String>>();
        for (var e:edges.entrySet()) for (var parent:e.getValue()) {
            // Cycles are valid RDF but the editable inheritance graph must remain acyclic.
            var pending=new ArrayDeque<String>();
            var visited=new HashSet<String>();
            pending.add(parent);
            while (!pending.isEmpty()) {
                var next=pending.remove();
                if (visited.add(next)) pending.addAll(accepted.getOrDefault(next,Set.of()));
            }
            if (visited.contains(e.getKey())) { opaque++; continue; }
            accepted.computeIfAbsent(e.getKey(),k->new HashSet<>()).add(parent);
            row("inheritances").put("child",keys.get(e.getKey())).put("parent",keys.get(parent));
        }
    }

    // ModelDraft metadata is untrusted too. Recognize a complete, validated rule set
    // or retain it as ordinary RDF. Never accept embedded evidence identifiers.
    private void rules(Model graph,ObjectNode context) {
        var candidate=draft.deepCopy();
        var ruleIris=JSON.objectNode();
        try {
            for (var group:Rules.GROUPS) {
                var nodes=graph.listResourcesWithProperty(RDF.type,graph.createResource(Codec.MD+group)).toList();
                nodes.sort(Comparator.comparingInt(n->n.getRequiredProperty(graph.createProperty(Codec.MD+"index")).getInt()));
                for (var r:nodes) {
                    if (!r.isURIResource()) throw invalid("");
                    var def=r.getRequiredProperty(graph.createProperty(Codec.MD+"definition")).getString();
                    var rule=(ObjectNode)parseJson(def);
                    String name=required(rule,"key",120);
                    if (!name.equals(r.getLocalName()) || rule.toString().contains("\\u0000")) throw invalid("");
                    rule.putArray("evidenceIds").add("T1");
                    for (var ex:rule.path("exceptions")) ((ObjectNode)ex).putArray("evidenceIds").add("T1");
                    candidate.withArray(group).add(rule);
                    ruleIris.put(name,r.getURI());
                }
            }
            if (ruleIris.isEmpty()) return;
            new Validation().check(candidate,context);
            draft.setAll(candidate);
            iris.setAll(ruleIris);
        } catch (RuntimeException e) {
            notes.add(new Finding("WARNING","RULES_RDF_ONLY","","未通过校验的规则集仅保留在原始 RDF 中"));
        }
    }

    Result convert(Model graph,String namespace) {
        project(graph);
        var context=JSON.objectNode();
        context.putArray("fragments").addObject().put("id","T1");
        if (!draft.path("concepts").isEmpty()) {
            try { new Validation().check(draft,context); }
            catch (Validation.Invalid e) { throw fail(422,e.code,e.path,e.getMessage()); }
            rules(graph,context);
        }
        notes.add(0,new Finding("INFO","TURTLE_IMPORTED","","导入 "+graph.size()+" 条三元组，可编辑概念 "+
            draft.path("concepts").size()+"，属性 "+draft.path("dataProperties").size()+"，关系 "+
            draft.path("relations").size()+"，继承 "+draft.path("inheritances").size()+"。其他 RDF 保留在 TTL 中"));
        if (opaque>0) notes.add(new Finding("WARNING","RDF_ONLY","",
            opaque+" 项复杂继承或属性不能直接编辑，已保留原始三元组"));
        return new Result(Codec.roundTrip(draft,notes,namespace),iris,graph.size());
    }

    private static Node external(Node node,String ns,JsonNode iris) {
        if (!node.isURI() || !node.getURI().startsWith(ns)) return node;
        var mapped=iris.get(node.getURI().substring(ns.length()));
        return mapped==null ? node : NodeFactory.createURI(mapped.asText());
    }

    // Apply only internal changes to the source graph. In particular, inferred labels,
    // surrogate keys and the workspace namespace must not replace original identifiers.
    static String export(JsonNode source,String current) {
        String base=source.required("baseIri").asText();
        String ns=source.required("namespace").asText();
        var iris=source.required("iris");
        var graph=read(source.required("turtleSource").asText(),base);
        var before=read(source.required("internal").asText(),base);
        var after=read(current,base);
        for (boolean adding:List.of(false,true)) {
            var diff=adding ? after.difference(before) : before.difference(after);
            diff.getGraph().find().forEachRemaining(t->{
                var mapped=Triple.create(external(t.getSubject(),ns,iris),t.getPredicate(),
                    external(t.getObject(),ns,iris));
                if (adding) graph.getGraph().add(mapped);
                else graph.getGraph().delete(mapped);
            });
        }
        if (after.contains(null,after.createProperty(Codec.MD+"definition")) &&
            !graph.contains(null,graph.createProperty(Codec.MD+"version")))
            graph.createResource(ns).addLiteral(graph.createProperty(Codec.MD+"version"),2);
        var out=new StringWriter();
        RDFDataMgr.write(out,graph,RDFFormat.TURTLE_FLAT);
        return out.toString();
    }
}
