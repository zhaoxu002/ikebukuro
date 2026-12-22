package demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import java.math.BigDecimal;
import java.io.StringWriter;
import org.apache.jena.rdf.model.*;
import org.apache.jena.shacl.ShaclValidator;
import org.apache.jena.vocabulary.*;
import static demo.Store.*;

/** Closed sample batch. No instance data, SHACL programs or queries are loaded from external URLs. */
final class InstanceCheck {
    static final String SH="http://www.w3.org/ns/shacl#";
    final JsonNode model;
    final String ns;
    final Model data=ModelFactory.createDefaultModel();
    final Map<String,Set<String>> types=new LinkedHashMap<>();
    final Map<String,JsonNode> props=new HashMap<>(), samples=new LinkedHashMap<>();
    final ObjectNode result=JsonNodeFactory.instance.objectNode();
    final ArrayNode checks=result.putArray("checks");

    InstanceCheck(JsonNode model,String ns) {
        this.model=model;
        this.ns=ns;
        for(var group:List.of("dataProperties","relations"))
            for(var r:model.path(group)) props.put(r.get("key").asText(),r);
    }

    static Property sh(String key) { return ResourceFactory.createProperty(SH+key); }
    Resource entity(String id) { return data.createResource("urn:sample:"+id); }

    Literal literal(JsonNode v,String type) {
        String raw=v.asText();
        if(type.equals("date")||type.equals("dateTime")) {
            if(!v.isTextual()||!data.createTypedLiteral(raw,XSD.getURI()+type).getDatatype().isValid(raw))
                throw invalid("/instances/values");
        } else if(!Rules.valid(type,v)) throw invalid("/instances/values");
        if(type.equals("decimal")) raw=new BigDecimal(raw).stripTrailingZeros().toPlainString();
        return data.createTypedLiteral(raw,XSD.getURI()+type);
    }

    void load(JsonNode rows) {
        if(!rows.isArray()||rows.size()>200) throw invalid("/instances");
        var declared=new HashSet<String>();
        for(var c:model.get("concepts")) declared.add(c.get("key").asText());
        for(var r:rows) {
            fields(r,"/instances","id","types","values");
            String id=required(r,"id",80);
            if(!id.matches("[A-Za-z0-9_-]+")||samples.put(id,r)!=null||!r.path("values").isObject()
                ||!r.path("types").isArray()||r.get("types").isEmpty()) throw invalid("/instances");
            var set=new TreeSet<String>();
            for(var t:r.get("types")) {
                if(!t.isTextual()||!declared.contains(t.asText())) throw invalid("/instances/types");
                set.add(t.asText());
            }
            boolean changed;
            do {
                changed=false;
                for(var e:model.get("inheritances"))
                    if(set.contains(e.get("child").asText())) changed|=set.add(e.get("parent").asText());
            } while(changed);
            types.put(id,set);
            set.forEach(t->entity(id).addProperty(RDF.type,data.createResource(ns+t)));
        }
        samples.forEach((id,r)->r.get("values").fields().forEachRemaining(e->{
            var p=props.get(e.getKey());
            if(p==null||!e.getValue().isArray()||!types.get(id).contains(p.path(p.has("owner")?"owner":"source").asText()))
                throw invalid("/instances/values");
            for(var v:e.getValue()) {
                RDFNode node;
                if(p.has("target")) {
                    if(!v.isTextual()||!types.getOrDefault(v.asText(),Set.of()).contains(p.get("target").asText()))
                        throw invalid("/instances/values");
                    node=entity(v.asText());
                } else node=literal(v,p.get("dataType").asText());
                entity(id).addProperty(data.createProperty(ns+e.getKey()),node);
            }
        }));
    }

    // null represents insufficient or ambiguous data, never a successful check.
    Boolean matches(String id,JsonNode r) {
        if(r.has("conditionText")) return null;
        boolean missing=false;
        for(var c:r.path("when")) {
            String field=c.get("property").asText();
            String subject=id;
            if(c.has("via")) {
                var links=samples.get(id).path("values").path(c.get("via").asText());
                if(links.size()!=1) { missing=true; continue; }
                subject=links.get(0).asText();
            }
            var values=samples.get(subject).path("values").path(field);
            if(values.size()!=1) { missing=true; continue; }
            var type=props.get(field).get("dataType").asText();
            String a=values.get(0).asText(),b=c.get("value").asText();
            int cmp=Set.of("decimal","integer").contains(type)?new BigDecimal(a).compareTo(new BigDecimal(b)):a.compareTo(b);
            boolean ok=switch(c.get("op").asText()) {
                case "EQ"->cmp==0; case "NE"->cmp!=0; case "GT"->cmp>0;
                case "GE"->cmp>=0; case "LT"->cmp<0; case "LE"->cmp<=0;
                default->throw new IllegalStateException();
            };
            if(!ok) return false;
        }
        if(missing) return null;
        return true;
    }

    Resource shape(Model g,JsonNode r) {
        String key=r.get("property").asText(),type=props.get(key).path("dataType").asText();
        var s=g.createResource(ns+r.get("key").asText(),g.createResource(SH+"PropertyShape"))
            .addProperty(sh("path"),g.createProperty(ns+key));
        for(String k:List.of("min","max")) if(r.has(k))
            s.addProperty(sh(k+"Count"),g.createTypedLiteral(r.get(k).asText(),XSD.integer.getURI()));
        for(String k:List.of("lower","upper")) if(r.has(k)) {
            var bound=r.get(k);
            s.addProperty(sh((k.equals("lower")?"min":"max")+(bound.get("inclusive").asBoolean()?"Inclusive":"Exclusive")),
                literal(bound.get("value"),type));
        }
        if(r.has("values")) {
            List<RDFNode> values=new ArrayList<>();
            for(var v:r.get("values")) values.add(literal(v,type));
            s.addProperty(sh("in"),g.createList(values.iterator()));
        }
        return s;
    }

    ObjectNode report(String id,JsonNode rule,String state) {
        return checks.addObject().put("id",id).put("key",rule.get("key").asText()).put("status",state);
    }

    String temporal(String id,JsonNode r) {
        var values=samples.get(id).path("values");
        var a=values.path(r.get("property").asText());
        var b=values.path(r.get("other").asText());
        if(a.size()!=1||b.size()!=1) return "UNKNOWN";
        try {
            var first=java.time.OffsetDateTime.parse(a.get(0).asText());
            var second=java.time.OffsetDateTime.parse(b.get(0).asText());
            return first.isBefore(second)?"PASS":"FAIL";
        } catch(java.time.DateTimeException e) {
            return "UNKNOWN";
        }
    }

    void review(String id,JsonNode policy) {
        var applies=matches(id,policy);
        if(Boolean.FALSE.equals(applies)) {
            report(id,policy,"SKIPPED");
            return;
        }
        var notes=new ArrayList<String>();
        notes.add(policy.path("modality").asText()+" "+policy.path("requirement").asText());
        boolean unknown=applies==null;
        if(unknown) notes.add("条件待核对 "+policy.path("conditionText").asText());
        for(var exception:policy.path("exceptions")) {
            var triggered=matches(id,exception);
            if(triggered==null) unknown=true;
            if(!Boolean.FALSE.equals(triggered))
                notes.add((triggered==null?"待核对例外 ":"例外 ")+exception.path("effect").asText());
        }
        report(id,policy,unknown?"UNKNOWN":"REVIEW").put("detail",String.join("；",notes));
    }

    ObjectNode run(JsonNode rows) {
        load(rows);
        var export=ModelFactory.createDefaultModel();
        export.setNsPrefix("sh",SH);
        var omitted=result.putArray("omitted");
        var inferred=result.putObject("inferred");
        types.forEach((id,all)->{
            var extra=new TreeSet<>(all);
            samples.get(id).get("types").forEach(t->extra.remove(t.asText()));
            if(!extra.isEmpty()) extra.forEach(inferred.putArray(id)::add);
        });
        for(var policy:model.path("policies")) {
            omitted.add(policy.get("key").asText());
            for(String id:types.keySet()) if(types.get(id).contains(policy.get("scope").asText())) review(id,policy);
        }
        for(var r:model.path("constraints")) {
            String scope=r.get("scope").asText();
            String kind=r.get("kind").asText();
            if(kind.equals("DISJOINT")||kind.equals("BEFORE")) {
                omitted.add(r.get("key").asText());
                for(String id:types.keySet()) if(types.get(id).contains(scope)) {
                    Boolean active=matches(id,r);
                    if(active==null||!active) report(id,r,active==null?"UNKNOWN":"SKIPPED");
                    else if(kind.equals("BEFORE")) report(id,r,temporal(id,r));
                    else report(id,r,types.get(id).contains(r.get("other").asText())?"FAIL":"PASS");
                }
                continue;
            }
            if(r.get("when").isEmpty()) shape(export,r).addProperty(sh("targetClass"),export.createResource(ns+scope));
            else omitted.add(r.get("key").asText());
            var g=ModelFactory.createDefaultModel();
            var s=shape(g,r);
            var targets=new ArrayList<String>();
            for(String id:types.keySet()) if(types.get(id).contains(scope)) {
                var match=matches(id,r);
                if(Boolean.TRUE.equals(match)) {
                    targets.add(id);
                    s.addProperty(sh("targetNode"),entity(id));
                } else report(id,r,match==null?"UNKNOWN":"SKIPPED");
            }
            if(targets.isEmpty()) continue;
            var report=ShaclValidator.get().validate(g.getGraph(),data.getGraph());
            var failed=new HashSet<org.apache.jena.graph.Node>();
            report.getEntries().forEach(e->failed.add(e.focusNode()));
            for(var id:targets) report(id,r,failed.contains(entity(id).asNode())?"FAIL":"PASS");
        }
        var out=new StringWriter();
        export.write(out,"TURTLE");
        return result.put("shapes",out.toString());
    }
}
