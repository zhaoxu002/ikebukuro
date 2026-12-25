package demo.sources.parser;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.regex.Pattern;

/** Recover unquoted table text without inferring relationships from row order. */
public final class TableKnowledge {
    private static final Pattern LINE = Pattern.compile("([^\r\n]*)(?:\r\n|[\r\n]|$)");
    private static final Pattern DIVIDER = Pattern.compile(":?-+:?");
    private static final Pattern INDEX = Pattern.compile("(?i)序号|编号|#|no\\.?");
    private static final Pattern SENTENCE = Pattern.compile("[^。！？]+[。！？]*");

    private record Cell(String text, int start) {}

    public static void complete(String text, ObjectNode fragment) {
        if (!text.contains("|")) return;
        var covered = new BitSet(text.length());
        for (var point : fragment.path("knowledge")) {
            String quote = point.required("quote").asText();
            int at = text.indexOf(quote);
            // A shared value (e.g. the same role in multiple rows) cannot identify a row.
            if (at >= 0 && text.indexOf(quote,at+1) < 0) covered.set(at,at+quote.length());
        }
        var lines = LINE.matcher(text);
        String fence = null;
        List<Cell> previous = List.of(), header = List.of();
        while (lines.find()) {
            String line = lines.group(1);
            int start = lines.start();
            var marker = MarkdownParser.FENCE.matcher(line);
            if (marker.lookingAt()) {
                fence = MarkdownParser.nextFence(fence,line,marker);
                previous = header = List.of();
                continue;
            }
            if (fence != null) continue;
            var row = cells(line,start);
            if (row.size() < 2) {
                previous = header = List.of();
            } else if (previous.size()==row.size() && row.stream().allMatch(c -> DIVIDER.matcher(c.text).matches())) {
                header = previous;
                previous = List.of();
            } else if (header.size()==row.size()) {
                supplement(header,row,covered,fragment);
            } else {
                header = List.of();
                previous = row;
            }
        }
    }

    private static List<Cell> cells(String line, int start) {
        if (!line.contains("|") || line.startsWith("    ") || line.startsWith("\t")) return List.of();
        var cells = new ArrayList<Cell>();
        int from = 0;
        for (int i=0; i<=line.length(); i++) {
            if (i<line.length() && line.charAt(i)=='\\') {
                if (i+1<line.length()) i++;
                continue;
            }
            if (i<line.length() && line.charAt(i)!='|') continue;
            String value = line.substring(from,i).stripLeading();
            if (!value.isEmpty() || (from!=0 && i!=line.length()))
                cells.add(new Cell(value.stripTrailing(),start+i-value.length()));
            from = i+1;
        }
        return cells;
    }

    private static void supplement(List<Cell> header, List<Cell> row, BitSet covered, ObjectNode fragment) {
        int key = row.size()>2 && INDEX.matcher(header.getFirst().text).matches() ? 1 : 0;
        String subject = row.get(key).text;
        if (subject.isBlank()) return;
        for (int i=key+1; i<row.size(); i++) {
            String label = header.get(i).text;
            if (label.isBlank()) continue;
            var cell = row.get(i);
            var sentences = SENTENCE.matcher(cell.text);
            while (sentences.find()) {
                // Ignore punctuation differences, but keep the complete sentence if a condition
                // or alternative was left out of all excerpts.
                boolean missing = false;
                for (int j=sentences.start(); j<sentences.end(); j++) {
                    if (!covered.get(cell.start+j) && Character.isLetterOrDigit(cell.text.codePointAt(j))) {
                        missing = true;
                        break;
                    }
                }
                if (!missing) continue;
                String quote = sentences.group().strip();
                if (quote.isBlank() || subject.length()+label.length()+quote.length()+3>1000) continue;
                fragment.withArray("knowledge").addObject().put("origin","TABLE")
                    .put("statement",subject+"（"+label+"）："+quote).put("quote",quote);
            }
        }
    }
}
