package demo.sources.parser;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Static PostgreSQL DDL subset. Tokens always refer to the original UTF-16 text.
 * Statements are committed atomically so rejected text cannot leak via TABLE spans.
 */
public final class SqlParser {
    private static final Pattern SECRET = Pattern.compile(
        "(?i)password|passwd|\\bpwd\\b|secret|credential|api[_ -]?key|access[_ -]?key|token|密码|密钥|口令"
        + "|\\binsert\\b\\s++into\\b|-----BEGIN [A-Z ]*PRIVATE KEY-----|\\bbearer\\s++\\S|://[^\\s/@]++@|\\bsk-[a-z0-9_-]{16,}");
    private static final Pattern ID = Pattern.compile("[_a-zA-Z\\x80-\\x{10ffff}][_a-zA-Z0-9$\\x80-\\x{10ffff}]*");
    private static final Set<String> FORBIDDEN = Set.of("insert","update","delete","select","copy","execute","call","merge","drop","truncate","grant","revoke");
    private static final Set<String> CLAUSES = Set.of("constraint","not","null","default","primary","unique","check",
        "references","generated","collate","comment","foreign","exclude");
    private static final Set<String> CONSTRAINTS = Set.of("constraint","primary","unique","check","foreign","references");

    private record Token(String value, int start, int end) {}
    private final String text;
    private final int[] lines;
    private final ObjectNode parsed=JsonNodeFactory.instance.objectNode();
    private final ArrayNode fragments=parsed.putArray("fragments"), issues=parsed.putArray("issues");
    private final List<Token> tokens=new ArrayList<>();
    private final Map<String,Integer> ids=new HashMap<>();
    private int pos, limit;
    private String table;

    private SqlParser(String text) {
        this.text=text;
        lines=new int[text.length()+1];
        int line=1;
        for (int i=0;i<text.length();i++) {
            lines[i]=line;
            char c=text.charAt(i);
            if (c=='\n'||(c=='\r'&&!text.startsWith("\r\n",i))) line++;
        }
        lines[text.length()]=line;
    }

    public static ObjectNode parse(String text) {
        SqlParser parser=new SqlParser(text);
        parser.scan();
        if (parser.fragments.isEmpty() && parser.issues.isEmpty())
            parser.issue(0,text.length(),"NO_DDL","未发现可用的建表语句");
        return parser.parsed;
    }

    private void span(ObjectNode node,int start,int end) {
        node.putObject("span").put("start",start).put("end",end)
            .put("startLine",lines[start]).put("endLine",lines[end-1]);
    }

    private void issue(int start,int end,String code,String message) {
        var node=issues.addObject().put("code",code).put("message",message);
        if (end>start) span(node,start,end);
    }

    private ObjectNode fragment(String kind,int start,int end) {
        String prefix=kind.equals("CONSTRAINT")?"K":kind.substring(0,1);
        var node=fragments.addObject().put("kind",kind).put("localId",prefix+ids.merge(kind,1,Integer::sum));
        if (!kind.equals("RAW_DDL")) node.put("table",table);
        span(node,start,end);
        return node;
    }

    private int quoted(int i,char quote) {
        boolean escape=quote=='\'' && i>0 && (text.charAt(i-1)=='e'||text.charAt(i-1)=='E');
        for (i++;i<text.length();i++) {
            char c=text.charAt(i);
            if (escape && c=='\\') i++;
            else if (c==quote) {
                if (i+1>=text.length()||text.charAt(i+1)!=quote) return i+1;
                i++;
            }
        }
        return -1;
    }

    private int blockComment(int i) {
        int depth=1;
        i+=2;
        while (i<text.length()) {
            if (text.startsWith("/*",i)) { depth++; i+=2; }
            else if (text.startsWith("*/",i)) {
                i+=2;
                if (--depth==0) return i;
            } else i++;
        }
        return -1;
    }

    private void scan() {
        int i=0, n=text.length();
        while (i<n) {
            int start=i;
            char c=text.charAt(i);
            if (Character.isWhitespace(c)) { i++; continue; }
            if (text.startsWith("--",i)) {
                while (i<n && text.charAt(i)!='\r' && text.charAt(i)!='\n') i++;
                continue;
            }
            if (c==';') { statement(++i); continue; }
            if (text.startsWith("/*",i)) {
                i=blockComment(i);
                if (i>=0) continue;
            } else if (c=='\''||c=='"') i=quoted(i,c);
            else if (c=='$') {
                // A dollar-quoted function body may contain apparent DDL and semicolons.
                int j=i+1;
                while (j<n && (Character.isLetterOrDigit(text.charAt(j))||text.charAt(j)=='_')) j++;
                if (j<n && text.charAt(j)=='$') {
                    String tag=text.substring(i,j+1);
                    int end=text.indexOf(tag,j+1);
                    i=end<0?-1:end+tag.length();
                } else i++;
            } else if (Character.isLetterOrDigit(c)||c=='_'||c>=128) {
                i++;
                while (i<n) {
                    c=text.charAt(i);
                    if (!Character.isLetterOrDigit(c)&&c!='_'&&c!='$'&&c<128) break;
                    i++;
                }
            } else i++;
            if (i<0 || tokens.size()>=100000 || fragments.size()+issues.size()>50000) {
                issue(tokens.isEmpty()?start:tokens.getFirst().start,n,"UNREADABLE_SQL","语句未闭合或超出解析限制，已跳过剩余内容");
                return;
            }
            String value=text.substring(start,i);
            if (!value.startsWith("\"")&&!value.startsWith("'")&&!value.startsWith("$")) {
                // PostgreSQL folds ASCII letters only for UTF-8 unquoted identifiers.
                var folded=new StringBuilder(value);
                for (int k=0;k<folded.length();k++) {
                    char letter=folded.charAt(k);
                    if (letter>='A' && letter<='Z') folded.setCharAt(k,Character.toLowerCase(letter));
                }
                value=folded.toString();
            }
            tokens.add(new Token(value,start,i));
        }
        statement(n);
    }

    private void statement(int end) {
        if (tokens.isEmpty()) return;
        int start=tokens.getFirst().start;
        int before=fragments.size();
        pos=0;
        limit=tokens.size();
        try {
            if (SECRET.matcher(text).region(start,end).find()) {
                issue(start,end,"SENSITIVE_SQL","已跳过可能含凭据的语句");
                return;
            }
            if (take("comment")) {
                need("on");
                if (!take("table")) need("column");
                name();
                need("is");
                if (!take("null")) {
                    require(peek().startsWith("'"));
                    pos++;
                }
                require(pos==limit);
                fragment("RAW_DDL",start,end);
                return;
            }
            for (int i=0;i<limit;i++) {
                String word=tokens.get(i).value;
                boolean action=(word.equals("delete")||word.equals("update")) && i>0 && tokens.get(i-1).value.equals("on");
                require((action||!FORBIDDEN.contains(word))&&!word.startsWith("$"));
            }
            if (take("alter")) {
                need("table");
                if (take("if")) need("exists");
                take("only");
                table=name();
                need("add");
                constraint(null,start);
                require(pos==limit);
                return;
            }
            need("create");
            if (!take("temporary")&&!take("temp")) take("unlogged");
            need("table");
            if (take("if")) { need("not"); need("exists"); }
            table=name();
            need("(");
            fragment("TABLE",start,end);
            int depth=0, total=limit, columns=0;
            for (int i=pos;i<total;i++) {
                String word=tokens.get(i).value;
                if (word.equals("(")||word.equals("[")) depth++;
                if (depth==0 && (word.equals(",")||word.equals(")"))) {
                    limit=i;
                    if (CONSTRAINTS.contains(peek())) constraint(null,current().start);
                    else { column(); columns++; }
                    require(pos==limit);
                    limit=total;
                    pos++;
                    if (word.equals(")")) {
                        require(pos==total && columns>0);
                        return;
                    }
                } else if (word.equals(")")||word.equals("]")) require(--depth>=0);
            }
            throw new Unsupported();
        } catch (Unsupported e) {
            while (fragments.size()>before) fragments.remove(fragments.size()-1);
            issue(start,end,"UNSUPPORTED_SQL","已跳过非目标语句或暂不支持的 DDL");
        } finally {
            tokens.clear();
        }
    }

    private static class Unsupported extends RuntimeException {
        Unsupported() { super(null,null,false,false); }
    }
    private static void require(boolean valid) { if (!valid) throw new Unsupported(); }
    private Token current() { require(pos<limit); return tokens.get(pos); }
    private String peek() { return pos<limit?current().value:""; }
    private boolean take(String word) { if (!peek().equals(word)) return false; pos++; return true; }
    private void need(String word) { require(take(word)); }
    private int previousEnd() { return tokens.get(pos-1).end; }
    private String identifier() {
        String id=current().value;
        require(id.startsWith("\"")?id.length()>2&&!id.substring(1,id.length()-1).isBlank():ID.matcher(id).matches());
        require(id.length()<=256);
        pos++;
        return id;
    }
    private String name() {
        StringJoiner joiner=new StringJoiner(".");
        joiner.add(identifier());
        while (take(".")) {
            joiner.add(identifier());
            require(joiner.length()<=768);
        }
        return joiner.toString();
    }

    private List<String> names() {
        need("(");
        var list=new ArrayList<String>();
        do { list.add(identifier()); } while (take(","));
        need(")");
        return list;
    }

    private String expression() {
        need("(");
        int start=current().start, depth=1;
        while (pos<limit) {
            Token t=current();
            pos++;
            if (t.value.equals("(")) depth++;
            if (t.value.equals(")") && --depth==0) {
                require(t.start>start);
                return text.substring(start,t.start).strip();
            }
        }
        throw new Unsupported();
    }

    private void column() {
        int start=current().start;
        String column=identifier();
        int typeStart=current().start;
        require(!CLAUSES.contains(peek()));
        name();
        while (pos<limit && !CLAUSES.contains(peek())) {
            if (peek().equals("(")) expression();
            else if (take("[")) need("]");
            else if (!take("precision")&&!take("varying")&&!take("with")&&!take("without")&&!take("time")&&!take("zone"))
                throw new Unsupported();
        }
        var field=fragment("COLUMN",start,tokens.get(limit-1).end).put("column",column)
            .put("sqlType",text.substring(typeStart,previousEnd()));
        while (pos<limit) {
            if (take("not")) { need("null"); field.put("nullable",false); }
            else if (take("null")) field.put("nullable",true);
            else if (take("default")) {
                int first=pos;
                current();
                do {
                    // DEFAULT now() and other zero-argument functions are valid.
                    // Keep rejecting bare empty expressions and empty CHECKs.
                    if (pos>first && peek().equals("(") && pos+1<limit
                            && tokens.get(pos+1).value.equals(")")
                            && ID.matcher(tokens.get(pos-1).value).matches()) pos+=2;
                    else if (peek().equals("(")) expression();
                    else pos++;
                } while (pos<limit && !CLAUSES.contains(peek()));
            } else if (take("generated")) {
                if (!take("always")) { need("by"); need("default"); }
                need("as"); need("identity");
                if (peek().equals("(")) expression();
            } else if (take("collate")) name();
            else if (take("comment")) {
                String literal=current().value;
                require(literal.startsWith("'"));
                String comment=literal.substring(1,literal.length()-1).replace("''","'");
                if (!comment.isBlank()) field.put("comment",comment);
                pos++;
            } else constraint(column,current().start);
        }
    }

    private void constraint(String column,int start) {
        if (take("constraint")) identifier();
        List<String> columns=column==null?List.of():List.of(column);
        String type, check=null, ref=null;
        List<String> targets=List.of();
        if (take("check")) {
            type="CHECK";
            check=expression();
        } else if (take("primary")||take("unique")) {
            type=tokens.get(pos-1).value.equals("primary")?"PK":"UNIQUE";
            if (type.equals("PK")) need("key");
            if (column==null) columns=names();
        } else {
            type="FK";
            if (column==null) { need("foreign"); need("key"); columns=names(); }
            need("references");
            ref=name();
            targets=names();
            require(columns.size()==targets.size());
            while (take("on")) {
                if (!take("delete")) need("update");
                if (take("no")) need("action");
                else if (take("set")) { if (!take("null")) need("default"); }
                else if (!take("restrict")) need("cascade");
            }
        }
        var f=fragment("CONSTRAINT",start,previousEnd()).put("constraintType",type);
        columns.forEach(f.putArray("columns")::add);
        if (check!=null) f.put("expression",check);
        if (ref!=null) {
            f.put("refTable",ref);
            targets.forEach(f.putArray("refColumns")::add);
        }
    }
}
