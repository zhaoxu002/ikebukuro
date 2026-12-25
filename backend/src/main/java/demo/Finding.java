package demo;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
record Finding(String severity,String code,String path,String message,Review review) {
    Finding(String severity,String code,String path,String message) {
        this(severity,code,path,message,null);
    }
    record Review(JsonNode original,List<String> evidenceIds,boolean retainedBase) {}
}
