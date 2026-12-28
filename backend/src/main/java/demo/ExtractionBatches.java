package demo;

import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import java.util.regex.Pattern;
import static java.nio.charset.StandardCharsets.UTF_8;

/** An oversized chapter keeps its local ID. Never send two slices of the same chapter together. */
final class ExtractionBatches {
    static final int MAX=32;
    static final Pattern TABLE_HEADER=Pattern.compile("(?m)^[^|\r\n]*+[|][^\r\n]*+\\R(?=[| :\t-]*[|])(?=[| :\t-]*-)[| :\t-]+$");
    record Piece(ObjectNode section,ObjectNode request) {
        String id() { return request.path("id").asText(); }
        String text() { return request.path("text").asText(); }
    }
    private final List<List<Piece>> batches=new ArrayList<>();
    private List<Piece> batch=new ArrayList<>();
    private final int limit;
    private int used;

    ExtractionBatches(int limit) { this.limit=limit; }

    void add(ObjectNode section,String text) {
        var meta=JsonNodeFactory.instance.objectNode().put("id",section.required("localId").asText());
        meta.set("titlePath",section.required("titlePath"));
        var headers=TABLE_HEADER.matcher(text);
        boolean next=headers.find();
        int start=0;
        String header=null;
        while (start<text.length()) {
            var req=meta.deepCopy();
            if (start>0) {
                while (next && headers.start()<start) {
                    header=headers.group();
                    next=headers.find();
                }
                int prev=Math.max(0,start-Math.min(240,limit/24));
                if (Character.isLowSurrogate(text.charAt(prev))) prev++;
                String context=text.substring(prev,start);
                req.put("previousContext",context);
                if (header!=null && header.length()<limit/16 && context.contains("|") && !context.contains(header)
                    && text.substring(start,Math.min(start+200,text.length())).lines().findFirst().orElse("").contains("|"))
                    req.put("tableHeader",header);
            }
            // Bound the search even for multi-MiB, single-line input. Account for double JSON escaping.
            int low=start, high=Math.min(text.length(),start+limit);
            while (low<high) {
                int mid=low+(high-low+1)/2;
                if (size(req.put("text",text.substring(start,mid)))<=limit) low=mid;
                else high=mid-1;
            }
            int end=low;
            if (end<text.length()) {
                int floor=start+(end-start)/2;
                for (int i=end-1;i>=floor;i--) if ("\n。！？；".indexOf(text.charAt(i))>=0) { end=i+1; break; }
                if (end>start && (Character.isLowSurrogate(text.charAt(end)) ||
                        text.charAt(end)=='\n' && text.charAt(end-1)=='\r')) end--;
            }
            if (end<=start) throw Store.fail(422,"CONTEXT_LIMIT","/content","标题路径或单个片段超出解析预算");
            req.put("text",text.substring(start,end));
            int bytes=size(req)+1;
            if (!batch.isEmpty() && (start>0 || used+bytes>limit || batch.size()>=100)) flush();
            batch.add(new Piece(section,req));
            used+=bytes;
            start=end;
        }
    }

    private int size(ObjectNode node) {
        return JsonNodeFactory.instance.textNode(node.toString()).toString().getBytes(UTF_8).length;
    }

    private void flush() {
        if (batches.size()>=MAX) throw Store.fail(422,"CONTEXT_LIMIT","/content","超过 32 个提取批次，请拆分文档");
        batches.add(batch);
        batch=new ArrayList<>();
        used=0;
    }

    List<List<Piece>> finish() {
        if (!batch.isEmpty()) flush();
        return batches;
    }
}
