package demo.sources.parser;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MarkdownParserTest {
    static String quote(String original, JsonNode fragment) {
        JsonNode span = fragment.get("span");
        return original.substring(span.get("start").asInt(),span.get("end").asInt());
    }

    @Test void sectionOffsetsAndPaths() {
        String raw = "引言📚\r\n# 采购 ##\r\n正文\r\n### 订单\r\n交付😀\r\n## 供应商\r合同";
        var parsed = MarkdownParser.parse(raw);
        var sections = parsed.get("fragments");
        assertTrue(parsed.get("issues").isEmpty());
        assertEquals(4, sections.size());
        assertTrue(sections.get(0).get("titlePath").isEmpty());
        assertEquals("引言📚\r\n",quote(raw, sections.get(0)));
        assertEquals("# 采购 ##\r\n正文\r\n",quote(raw, sections.get(1)));
        assertEquals("### 订单\r\n交付😀\r\n",quote(raw, sections.get(2)));
        assertEquals(4,sections.at("/2/span/startLine").intValue());
        assertEquals(5,sections.at("/2/span/endLine").intValue());
        assertEquals(7,sections.at("/3/span/endLine").intValue());
        assertEquals(raw.length(),sections.at("/3/span/end").intValue());
        assertEquals("[\"采购\",\"订单\"]", sections.at("/2/titlePath").toString());
        assertEquals("[\"采购\",\"供应商\"]", sections.at("/3/titlePath").toString());
    }

    @Test void tablesAndFencesStayIntact() {
        String first = "合同\n===\n| 分类 |\n|---|\n| 应付 |\n\n````text\n```\n# 示例\n````\n"
            + "~~~\n## 例子\n~~~\n    # 缩进\n";
        String raw = first + "条款\n---\n正文";
        var sections = MarkdownParser.parse(raw).get("fragments");
        assertEquals(2,sections.size());
        assertEquals(first,quote(raw,sections.get(0)));
        assertEquals("[\"合同\",\"条款\"]", sections.at("/1/titlePath").toString());
        assertNotEquals(sections.at("/0/localId"),sections.at("/1/localId"));
    }

    @Test void sensitiveSectionsNeverLeakThroughTitlePathsOrSpans() {
        String raw = "# password: private\n## 子项\n内容\n# 数据\n```sql\nINSERT INTO x VALUES (1);\n```\n# 可用\n中文";
        var parsed = MarkdownParser.parse(raw);
        assertEquals(3,parsed.get("issues").size());
        assertEquals(1,parsed.get("fragments").size());
        assertFalse(parsed.toString().contains("private"));
        assertEquals("# 可用\n中文",quote(raw,parsed.at("/fragments/0")));
        assertTrue(MarkdownParser.parse("api_key=private").get("fragments").isEmpty());
    }
}
