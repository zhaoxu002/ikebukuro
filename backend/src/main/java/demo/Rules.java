package demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;

final class Rules {
    static final List<String> GROUPS=List.of("constraints","policies");
    final Map<String,JsonNode> properties=new HashMap<>();
    final Map<String,Set<String>> parents;
    final Set<String> concepts, evidence;
    final JsonNode model;

    Rules(JsonNode model, Map<String,Set<String>> parents, Set<String> concepts,Set<String> evidence) {
        this.model=model;
        this.parents=parents;
        this.concepts=concepts;
        this.evidence=evidence;
        for(String group:List.of("dataProperties","relations"))
            for(var row:model.path(group)) properties.put(row.get("key").asText(),row);
    }

    static void require(boolean ok,String path) {
        if(!ok) throw new Validation.Invalid("INVALID_SHAPE",path,"检查规则结构、类型、适用范围及依据");
    }

    static void fields(JsonNode row,String path,String names) {
        require(row.isObject(),path);
        var allowed=Arrays.asList(names.split(" "));
        row.fieldNames().forEachRemaining(k->require(allowed.contains(k),path+"/"+k));
    }

    static String text(JsonNode row,String field,String path) {
        var v=row.path(field);
        require(v.isTextual()&&!v.asText().isBlank(),path+"/"+field);
        return v.asText();
    }

    void sources(JsonNode row,String path) {
        var ids=row.path("evidenceIds");
        require(ids.isArray()&&!ids.isEmpty(),path+"/evidenceIds");
        Set<String> seen=new HashSet<>();
        for(var id:ids) require(id.isTextual()&&!id.asText().equals("G1")&&evidence.contains(id.asText())
            &&seen.add(id.asText()),path+"/evidenceIds");
    }

    boolean subtype(String child,String ancestor) {
        var queue=new ArrayDeque<String>();
        queue.add(child);
        var seen=new HashSet<String>();
        while(!queue.isEmpty()) {
            var next=queue.remove();
            if(next.equals(ancestor)) return true;
            if(seen.add(next)) queue.addAll(parents.getOrDefault(next,Set.of()));
        }
        return false;
    }

    JsonNode property(JsonNode row,String scope,String path) {
        var prop=properties.get(text(row,"property",path));
        require(prop!=null&&subtype(scope,prop.path(prop.has("owner")?"owner":"source").asText()),path+"/property");
        return prop;
    }

    static boolean valid(String type,JsonNode v) {
        return switch(type) {
            case "boolean" -> v.isBoolean();
            case "integer" -> v.isIntegralNumber();
            case "decimal" -> v.isTextual()&&v.asText().matches("-?[0-9]+([.][0-9]+)?");
            case "string" -> v.isTextual();
            default -> false;
        };
    }

    void condition(JsonNode row,String scope,String path,boolean policy) {
        if(row.has("conditionText")) {
            require(policy&&!row.has("when"),path);
            text(row,"conditionText",path);
            return;
        }
        require(row.path("when").isArray(),path+"/when");
        int i=0;
        for(var c:row.get("when")) {
            var p=path+"/when/"+i++;
            fields(c,p,"property op value via");
            String owner=scope;
            if(c.has("via")) {
                var relation=properties.get(text(c,"via",p));
                require(relation!=null&&relation.has("target")&&subtype(scope,relation.get("source").asText()),p+"/via");
                owner=relation.get("target").asText();
            }
            var type=property(c,owner,p).path("dataType").asText();
            require(valid(type,c.path("value")),p+"/value");
            var op=text(c,"op",p);
            require(Set.of("EQ","NE").contains(op)||Set.of("integer","decimal").contains(type)
                &&Set.of("GT","GE","LT","LE").contains(op),p+"/op");
        }
    }

    void check(Set<String> keys) {
        require(model.path("schemaVersion").isInt()&&model.get("schemaVersion").intValue()==2,"/schemaVersion");
        for(var group:GROUPS) {
            require(model.path(group).isArray(),"/"+group);
            int i=0;
            for(var row:model.get(group)) {
                String path="/"+group+"/"+i++;
                String key=text(row,"key",path),scope=text(row,"scope",path);
                require(key.matches("[A-Za-z][A-Za-z0-9_]*")&&keys.add(key),path+"/key");
                require(concepts.contains(scope),path+"/scope");
                sources(row,path);
                boolean policy=group.equals("policies");
                condition(row,scope,path,policy);
                if(policy) {
                    fields(row,path,"key scope when conditionText modality requirement actor exceptions evidenceIds");
                    require(Set.of("MUST","MUST_NOT","MAY").contains(text(row,"modality",path)),path);
                    text(row,"requirement",path);
                    if(row.has("actor")) require(concepts.contains(text(row,"actor",path)),path);
                    require(row.path("exceptions").isArray(),path);
                    int j=0;
                    for(var e:row.get("exceptions")) {
                        String p=path+"/exceptions/"+j++;
                        fields(e,p,"when conditionText effect evidenceIds");
                        condition(e,scope,p,true);
                        require(e.has("conditionText")||!e.path("when").isEmpty(),p);
                        text(e,"effect",p);
                        sources(e,p);
                    }
                } else constraint(row,scope,path);
            }
        }
        checkCounts();
    }

    // Intersect all unconditional and identical conditional counts inherited by a class.
    private record CountKey(String property, JsonNode conditions) {}
    void checkCounts() {
        for(var cls:concepts) {
            var ranges=new HashMap<CountKey,int[]>();
            for(var r:model.path("constraints")) {
                if(!r.path("kind").asText().equals("COUNT")||!subtype(cls,r.get("scope").asText())) continue;
                var key=new CountKey(r.get("property").asText(),r.get("when"));
                var bounds=ranges.computeIfAbsent(key,k->new int[]{0,Integer.MAX_VALUE});
                bounds[0]=Math.max(bounds[0],r.path("min").asInt());
                bounds[1]=Math.min(bounds[1],r.path("max").asInt(Integer.MAX_VALUE));
            }
            ranges.forEach((k,b)->{
                var base=ranges.getOrDefault(new CountKey(k.property(),com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.arrayNode()),b);
                if(Math.max(b[0],base[0])>Math.min(b[1],base[1]))
                    throw new Validation.Invalid("INVALID_SHAPE","/constraints",cls+" 的 "+k.property()+" 数量限制冲突");
            });
        }
    }

    void constraint(JsonNode row,String scope,String path) {
        if(row.path("kind").asText().equals("DISJOINT")) {
            fields(row,path,"key scope kind other when evidenceIds");
            String other=text(row,"other",path);
            require(concepts.contains(other)&&row.get("when").isEmpty(),path);
            for(var cls:concepts) require(!subtype(cls,scope)||!subtype(cls,other),path+"/other");
            return;
        }
        if(row.path("kind").asText().equals("BEFORE")) {
            fields(row,path,"key scope kind property other when evidenceIds");
            String other=text(row,"other",path);
            require(!other.equals(row.path("property").asText()),path);
            for(String field:List.of("property","other")) {
                var prop=properties.get(text(row,field,path));
                require(prop!=null&&prop.path("dataType").asText().equals("dateTime")
                    &&subtype(scope,prop.get("owner").asText()),path+"/"+field);
            }
            return;
        }
        String type=property(row,scope,path).path("dataType").asText();
        String common="key scope kind property when evidenceIds ";
        if(row.path("kind").asText().equals("IN")) {
            fields(row,path,common+"values");
            require(row.path("values").isArray()&&!row.get("values").isEmpty(),path);
            var seen=new HashSet<Object>();
            for(var v:row.get("values")) require(valid(type,v)&&seen.add(type.equals("decimal")?
                new java.math.BigDecimal(v.asText()).stripTrailingZeros():v),path+"/values");
            return;
        }
        if(row.path("kind").asText().equals("RANGE")) {
            fields(row,path,common+"lower upper");
            require(Set.of("decimal","integer").contains(type)&&(row.has("lower")||row.has("upper")),path);
            for(var k:List.of("lower","upper")) if(row.has(k)) {
                var b=row.get(k);
                fields(b,path+"/"+k,"value inclusive");
                require(valid(type,b.path("value"))&&b.path("inclusive").isBoolean(),path+"/"+k);
            }
            if(row.has("lower")&&row.has("upper")) {
                int cmp=new java.math.BigDecimal(row.at("/lower/value").asText())
                    .compareTo(new java.math.BigDecimal(row.at("/upper/value").asText()));
                require(cmp<0||cmp==0&&row.at("/lower/inclusive").asBoolean()&&row.at("/upper/inclusive").asBoolean(),path);
            }
            return;
        }
        fields(row,path,"key scope kind property when min max evidenceIds");
        require(text(row,"kind",path).equals("COUNT")&&(row.has("min")||row.has("max")),path);
        for(var k:List.of("min","max")) if(row.has(k))
            require(row.get(k).isInt()&&row.get(k).intValue()>=0,path+"/"+k);
        require(row.path("min").asInt()<=row.path("max").asInt(Integer.MAX_VALUE),path);
    }

    // An exception has its own evidence, including when a revision remaps short IDs.
    static Map<String,ObjectNode> entries(JsonNode model) {
        var result=new LinkedHashMap<String,ObjectNode>();
        for(String group:Validation.GROUPS) for(var row:model.path(group)) {
            String address=Codec.address(row);
            result.put(address,(ObjectNode)row);
            int i=0;
            for(var e:row.path("exceptions")) result.put(address+"/exceptions/"+i++,(ObjectNode)e);
        }
        return result;
    }
}
