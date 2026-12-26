package demo;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
record Finding(String severity,String code,String path,String message,Review review,Mapping mapping) {
    record Mapping(String status,JsonNode raw,List<String> verified,String canonicalId) {}
    Finding(String severity,String code,String path,String message,Review review) {
        this(severity,code,path,message,review,null);
    }
    Finding(String severity,String code,String path,String message) {
        this(severity,code,path,message,null);
    }
    record Review(JsonNode original,List<String> evidenceIds,boolean retainedBase) {}
}
