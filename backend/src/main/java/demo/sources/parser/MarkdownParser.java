package demo.sources.parser;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Arrays;
import java.util.regex.Pattern;

/** Section boundaries use original UTF-16 offsets, including the original line terminators. */
public final class MarkdownParser {
    private static final Pattern ATX = Pattern.compile(" {0,3}(#{1,6})(?:[ \\t]+|$)");
    private static final Pattern SETEXT = Pattern.compile(" {0,3}(=+|-+)[ \\t]*");
    static final Pattern FENCE = Pattern.compile(" {0,3}(`{3,}+|~{3,}+)");
    // Omit the entire affected section, including any table or code sample in it.
    private static final Pattern SENSITIVE = Pattern.compile(
        "(?i)\\binsert\\b\\s++into\\b|-----BEGIN [A-Z ]*PRIVATE KEY-----"
        + "|(?:password|passwd|pwd|api[_ -]?key|secret|token|authorization|密码|密钥|口令)[`*'\" \\t]*+[:=：|]"
        + "|\\bbearer\\s++\\S|://[^\\s/@]++@|\\bsk-[a-z0-9_-]{16,}");

    private final String source;
    private final ObjectNode parsed = JsonNodeFactory.instance.objectNode();
    private final ArrayNode fragments = parsed.putArray("fragments");
    private final ArrayNode issues = parsed.putArray("issues");
    private final String[] titles = new String[6];
    private int blockedLevel;
    private int sectionStart, sectionLine = 1;
    private int pathChars;

    private MarkdownParser(String text) { source = text; }

    public static ObjectNode parse(String text) {
        return new MarkdownParser(text).scan();
    }

    static String nextFence(String fence, String body, java.util.regex.Matcher marker) {
        String run = marker.group(1);
        String suffix = body.substring(marker.end());
        if (fence == null && (run.charAt(0) == '~' || !suffix.contains("`"))) return run;
        else if (fence != null && run.startsWith(fence) && suffix.isBlank()) return null;
        return fence;
    }

    private ObjectNode scan() {
        int line = 0, previous = -1;
        String fence = null;
        for (int start = 0; start < source.length();) {
            int end = start;
            while (end < source.length() && source.charAt(end) != '\r' && source.charAt(end) != '\n') end++;
            String body = source.substring(start, end);
            int next = end;
            if (next < source.length() && source.charAt(next) == '\r') next++;
            if (next < source.length() && source.charAt(next) == '\n') next++;
            line++;

            var marker = FENCE.matcher(body);
            var heading = ATX.matcher(body);
            var underline = SETEXT.matcher(body);
            if (marker.lookingAt()) {
                fence = nextFence(fence,body,marker);
                previous = -1;
            } else if (fence != null || body.isBlank() || body.startsWith("    ") || body.startsWith("\t")) {
                previous = -1;
            } else if (heading.lookingAt()) {
                String title = body.substring(heading.end()).stripTrailing();
                int last = title.length();
                while (last > 0 && title.charAt(last - 1) == '#') last--;
                if (last == 0 || Character.isWhitespace(title.charAt(last - 1))) title = title.substring(0, last).stripTrailing();
                begin(start, line, heading.group(1).length(), title);
                previous = -1;
            } else if (previous >= 0 && underline.matches()) {
                begin(previous, line - 1, underline.group(1).charAt(0) == '=' ? 1 : 2,
                    source.substring(previous, start).strip());
                previous = -1;
            } else {
                previous = body.contains("|") ? -1 : start;
            }
            // Bound JSON expansion from many headings or repeated deep title paths.
            if (fragments.size() + issues.size() > 20000 || pathChars > 10 * 1024 * 1024) {
                issues.addObject().put("code","SECTION_LIMIT").put("message","章节或标题路径过多，后续内容未解析");
                return parsed;
            }
            start = next;
        }
        emit(source.length(), line);
        return parsed;
    }

    private void begin(int offset, int line, int level, String title) {
        emit(offset, line - 1);
        sectionStart = offset;
        sectionLine = line;
        Arrays.fill(titles, level - 1, titles.length, null);
        if (blockedLevel >= level) blockedLevel = 0;
        if (blockedLevel == 0 && SENSITIVE.matcher(title).find()) blockedLevel = level;
        if (!title.isBlank()) titles[level - 1] = title;
    }

    private void emit(int end, int endLine) {
        String quote = source.substring(sectionStart, end);
        if (quote.isBlank()) return;
        ObjectNode node;
        if (blockedLevel != 0 || SENSITIVE.matcher(quote).find()) {
            node = issues.addObject().put("code","UNSAFE_SECTION").put("message","已排除可能包含凭据或数据写入语句的章节");
        } else {
            node = fragments.addObject().put("kind","SECTION").put("localId","M" + fragments.size());
            var path = node.putArray("titlePath");
            for (String title : titles) {
                if (title != null) {
                    path.add(title);
                    pathChars += title.length();
                }
            }
        }
        node.putObject("span").put("start",sectionStart).put("end",end)
            .put("startLine",sectionLine).put("endLine",endLine);
    }
}
