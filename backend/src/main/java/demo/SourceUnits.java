package demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import java.util.regex.Pattern;

/** Evidence coverage is measured against the original, filtered text, independent of model mappings. */
final class SourceUnits {
    private static final Pattern LINE=Pattern.compile("[^\\r\\n]+|\\r\\n?|\\n");
    private static final Pattern SENTENCE=Pattern.compile("[^。！？；]+[。！？；]*");
    private static final Pattern MARKUP=Pattern.compile("(?:#{1,6}(?:\\s+.*)?|[|:=\\s-]+)");
    private static final Pattern SIGNAL=Pattern.compile("除外|例外|除非|但|免审|豁免|不得|禁止|必须|仅限|至少|至多|[0-9]+(?:\\.[0-9]+)?(?:%|元|万|天|小时)?");
    private static final Pattern PERMISSION=Pattern.compile("可以|允许|可(?:免|先|后|由|在|自|选|直|不|用|申|审|提|退|撤|享|开|支)");
    private static final int MAX_UNITS=30000;

    static String text(String raw,JsonNode fragment) {
        var span=fragment.required("span");
        return raw.substring(span.get("start").asInt(),span.get("end").asInt());
    }

    static void issue(ObjectNode parsed,JsonNode section,String code,String message) {
        parsed.withArray("issues").addObject().put("code",code)
            .put("message",section.path("localId").asText()+" · "+message).set("span",section.required("span"));
    }

    // Split rows as a whole. For prose, split within lines while preserving CRLF and UTF-16 offsets.
    static void prepare(String raw,ObjectNode parsed) {
        int count=0;
        for (var section:parsed.required("fragments")) {
            var units=((ObjectNode)section).putArray("units");
            int base=section.at("/span/start").asInt(), line=section.at("/span/startLine").asInt();
            String content=text(raw,section);
            var lines=LINE.matcher(content);
            var headers=ExtractionBatches.TABLE_HEADER.matcher(content);
            while (lines.find()) {
                var s=lines.group();
                if (s.startsWith("\n")||s.startsWith("\r")) { line++; continue; }
                if (s.isBlank()||MARKUP.matcher(s.strip()).matches()) continue;
                boolean row=s.contains("|");
                if (row && headers.region(lines.start(),content.length()).lookingAt()) continue;
                var sentences=SENTENCE.matcher(s);
                while (row || sentences.find()) {
                    int from=row?0:sentences.start(), to=row?s.length():sentences.end();
                    if (!s.substring(from,to).isBlank()) {
                        if (++count>MAX_UNITS) throw Store.fail(422,"SECTION_LIMIT","/content","原文超过 30000 个单元，请拆分资料");
                        units.addObject().put("state","UNPROCESSED").putObject("span")
                            .put("start",base+lines.start()+from).put("end",base+lines.start()+to)
                            .put("startLine",line).put("endLine",line);
                    }
                    if (row) break;
                }
            }
        }
    }

    static boolean strengthened(String quote,String statement) {
        return statement.contains("必须") && !quote.contains("必须") && !quote.contains("须") &&
            !quote.contains("需要") && PERMISSION.matcher(quote).find();
    }

    static boolean mismatch(String quote,String statement) {
        var tokens=SIGNAL.matcher(quote);
        while (tokens.find()) if (!statement.contains(tokens.group())) return true;
        return strengthened(quote,statement)
            || quote.contains("必须") && !quote.contains("可以") && statement.contains("可以");
    }

    static void warn(JsonNode input,List<Finding> notes) {
        for (var f:input.path("fragments")) if (f.has("reviewLines"))
            notes.add(new Finding("WARNING","SOURCE_GAP","/fragments/"+f.path("id").asText(),
                "智能解析时有 "+f.path("reviewLines").size()+" 行待核对，请在资料预览查看原文。知识覆盖只统计已提取项。"));
    }

    static void finish(String raw,ObjectNode parsed,ObjectNode section,Map<String,String> skipped) {
        String source=text(raw,section);
        int base=section.at("/span/start").asInt();
        BitSet matched=new BitSet(), suspect=new BitSet(), ambiguous=new BitSet();
        var scanned=new HashSet<String>();
        for (var fact:section.path("knowledge")) {
            String quote=fact.get("quote").asText();
            int at=source.indexOf(quote);
            if (at<0) continue;
            if (source.indexOf(quote,at+1)>=0) {
                if (!scanned.add(quote)) continue;
                for (int i=at;i>=0;i=source.indexOf(quote,i+1)) ambiguous.set(i,i+quote.length());
                continue;
            }
            matched.set(at,at+quote.length());
            if (mismatch(quote,fact.path("statement").asText())) suspect.set(at,at+quote.length());
        }
        int gaps=0;
        for (var unit:section.path("units")) {
            int from=unit.at("/span/start").asInt()-base, end=unit.at("/span/end").asInt()-base;
            String value=source.substring(from,end);
            var u=(ObjectNode)unit;
            int hit=matched.nextSetBit(from), danger=suspect.nextSetBit(from), repeated=ambiguous.nextSetBit(from);
            if (hit<0 || hit>=end) {
                if (repeated>=0 && repeated<end) u.put("state","AMBIGUOUS").put("reason","摘录在本章重复，无法唯一定位");
                else if (skipped.containsKey(value.strip()) && !SIGNAL.matcher(value).find()) {
                    u.put("state","NO_FACT").put("reason",skipped.get(value.strip()));
                    continue;
                }
            } else {
                boolean missing=false;
                for (int i=from;i<end;i++) if (!matched.get(i) && Character.isLetterOrDigit(source.codePointAt(i))) {
                    missing=true;
                    break;
                }
                if (danger>=0 && danger<end) u.put("state","PARTIAL").put("reason","陈述与摘录中的限定词或数值可能不一致");
                else if (missing) u.put("state","PARTIAL").put("reason","仅部分文字有可定位摘录");
                else { u.put("state","MATCHED"); continue; }
            }
            gaps++;
        }
        if (gaps>0) issue(parsed,section,"SOURCE_GAP",gaps+" 个原文单元需核对，请查看未处理、部分提取或定位歧义");
    }
}
